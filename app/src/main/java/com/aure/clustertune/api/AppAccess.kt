package com.aure.clustertune.api

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.Serializable

/** The user's remembered answer for one app, like a root manager's superuser list. */
@Serializable
enum class AccessDecision { ALLOWED, DENIED }

@Serializable
data class AppAccessEntry(
    val packageName: String,
    val label: String,
    val decision: AccessDecision,
    val decidedAtMillis: Long,
    val lastUsedAtMillis: Long? = null,
    /**
     * Secret placed in this app's plugin action settings. Plugin actions arrive as broadcasts, which
     * Android does not attribute to a sender, so the key proves the action was configured by this app.
     */
    val pluginKey: String? = null,
)

/** Who is calling, as far as ClusterTune is concerned. */
internal sealed interface CallerAccess {
    /** ClusterTune itself or root, which could change the clocks directly anyway. */
    data object Trusted : CallerAccess
    data class Allowed(val entry: AppAccessEntry) : CallerAccess
    data class Denied(val entry: AppAccessEntry) : CallerAccess
    /** Never answered: ask the user about [packageName]. */
    data class Unknown(val packageName: String) : CallerAccess
    /** Android reported no package for the UID. */
    data object Unidentified : CallerAccess
}

internal const val ROOT_UID = 0
internal const val SHELL_UID = 2000

/**
 * ADB is asked about like an app: commands over USB or wireless debugging are not a given on a
 * user's device, and ClusterTune's API is far easier to automate than raw sysfs writes. Android
 * reports this package for the shell UID; it identifies ADB's entry in App access.
 */
internal const val ADB_PACKAGE = "com.android.shell"
internal const val ADB_LABEL = "ADB shell"

/**
 * Decides from the Binder caller's UID and the packages Android reports for it. Apps sharing a UID
 * are allowed if any of them is allowed, denied if any is denied, and otherwise asked about by the
 * first package name, so the decision is stable. The shell UID always maps to [ADB_PACKAGE].
 */
internal fun decideAccess(callingUid: Int, ownUid: Int, packages: List<String>, entries: List<AppAccessEntry>): CallerAccess {
    if (callingUid == ownUid || callingUid == ROOT_UID) return CallerAccess.Trusted
    val identities = if (callingUid == SHELL_UID) listOf(ADB_PACKAGE) else packages
    if (identities.isEmpty()) return CallerAccess.Unidentified
    val known = entries.filter { it.packageName in identities }
    known.firstOrNull { it.decision == AccessDecision.ALLOWED }?.let { return CallerAccess.Allowed(it) }
    known.firstOrNull { it.decision == AccessDecision.DENIED }?.let { return CallerAccess.Denied(it) }
    return CallerAccess.Unknown(identities.sorted().first())
}

/** Records a decision, keeping last use and the plugin key when an app is switched back to allowed. */
internal fun List<AppAccessEntry>.withDecision(packageName: String, label: String, decision: AccessDecision, nowMillis: Long): List<AppAccessEntry> {
    val existing = firstOrNull { it.packageName == packageName }
    val entry = existing?.copy(label = label, decision = decision, decidedAtMillis = nowMillis)
        ?: AppAccessEntry(packageName, label, decision, nowMillis)
    return (filterNot { it.packageName == packageName } + entry).sortedBy { it.label.lowercase() }
}

/** Forgetting an app also discards its plugin key, so its existing plugin actions stop working. */
internal fun List<AppAccessEntry>.without(packageName: String): List<AppAccessEntry> = filterNot { it.packageName == packageName }

internal fun List<AppAccessEntry>.withLastUse(packageName: String, nowMillis: Long): List<AppAccessEntry> =
    map { if (it.packageName == packageName) it.copy(lastUsedAtMillis = nowMillis) else it }

internal fun List<AppAccessEntry>.withPluginKey(packageName: String, key: String): List<AppAccessEntry> =
    map { if (it.packageName == packageName) it.copy(pluginKey = key) else it }

/** True only for an allowed app whose stored plugin key matches, compared in constant time. */
internal fun AppAccessEntry?.acceptsPluginKey(key: String?): Boolean {
    val stored = this?.pluginKey ?: return false
    if (decision != AccessDecision.ALLOWED || key == null) return false
    return MessageDigest.isEqual(stored.toByteArray(), key.toByteArray())
}

internal object PluginKeys {
    private val random = SecureRandom()
    fun generate(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
}

/** An access question waiting for the user. Process-local: a request is lost if ClusterTune is killed. */
internal data class AppAccessRequest(
    val id: String,
    val packageName: String,
    val label: String,
    val createdAtMillis: Long,
)

/**
 * Pending access questions, one per app. The provider call that raised a question waits on its
 * result, like a root manager holding an `su` request open while its dialog is shown.
 */
internal object AppAccessRequests {
    const val TIMEOUT_MILLIS = 60_000L
    private const val MAX_PENDING = 8

    private class Pending(val request: AppAccessRequest, val result: CompletableDeferred<AccessDecision?>)
    private val pending = LinkedHashMap<String, Pending>()

    data class Started(val request: AppAccessRequest, val isNew: Boolean, val result: CompletableDeferred<AccessDecision?>)

    /** Returns the open request for the package, or opens one. Only the opener should wait on [Started.result]. */
    @Synchronized
    fun start(packageName: String, label: String, nowMillis: Long, newId: () -> String = { PluginKeys.generate().take(16) }): Started {
        prune(nowMillis)
        pending.values.firstOrNull { it.request.packageName == packageName }?.let { return Started(it.request, false, it.result) }
        while (pending.size >= MAX_PENDING) {
            pending.remove(pending.keys.first())?.result?.complete(null)
        }
        val created = Pending(AppAccessRequest(newId(), packageName, label, nowMillis), CompletableDeferred())
        pending[created.request.id] = created
        return Started(created.request, true, created.result)
    }

    @Synchronized
    fun get(id: String, nowMillis: Long): AppAccessRequest? {
        prune(nowMillis)
        return pending[id]?.request
    }

    /** Ends the request and wakes the waiting call. Returns null if it already ended. */
    @Synchronized
    fun finish(id: String, decision: AccessDecision?): AppAccessRequest? {
        val ended = pending.remove(id) ?: return null
        ended.result.complete(decision)
        return ended.request
    }

    @Synchronized
    internal fun clear() {
        pending.values.forEach { it.result.complete(null) }
        pending.clear()
    }

    private fun prune(nowMillis: Long) {
        val expired = pending.values.filter { nowMillis - it.request.createdAtMillis >= TIMEOUT_MILLIS }
        expired.forEach { pending.remove(it.request.id); it.result.complete(null) }
    }
}
