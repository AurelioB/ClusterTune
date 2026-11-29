package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.root.host.HostTelemetryParsers
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.Serializable

/** One automation app the user approved. Only a SHA-256 of its token is stored. */
@Serializable
data class AutomationClient(
    val packageName: String,
    val label: String,
    val tokenSha256: String,
    val registeredAtMillis: Long,
    val lastUsedAtMillis: Long? = null,
)

internal object AutomationTokens {
    private val random = SecureRandom()
    /** 32 random bytes, URL-safe Base64 without padding: 43 characters, easy to paste into automation apps. */
    private val format = Regex("[A-Za-z0-9_-]{43}")

    fun generate(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun hash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

    fun isWellFormed(token: String): Boolean = format.matches(token)

    fun matches(token: String, sha256: String): Boolean =
        MessageDigest.isEqual(hash(token).toByteArray(), sha256.toByteArray())
}

/** Registering a package again replaces its previous token. */
internal fun List<AutomationClient>.withRegistration(client: AutomationClient): List<AutomationClient> =
    (filterNot { it.packageName == client.packageName } + client).sortedBy { it.label.lowercase() }

internal fun List<AutomationClient>.findByToken(token: String): AutomationClient? =
    if (!AutomationTokens.isWellFormed(token)) null else firstOrNull { AutomationTokens.matches(token, it.tokenSha256) }

internal fun List<AutomationClient>.withoutPackage(packageName: String): List<AutomationClient> =
    filterNot { it.packageName == packageName }

internal fun List<AutomationClient>.withLastUse(packageName: String, nowMillis: Long): List<AutomationClient> =
    map { if (it.packageName == packageName) it.copy(lastUsedAtMillis = nowMillis) else it }

/** A registration waiting for the user's decision. Process-local: a request is lost if ClusterTune is killed. */
internal data class AutomationAuthorizationRequest(
    val id: String,
    val packageName: String,
    val label: String,
    val createdAtMillis: Long,
)

internal object AutomationAuthorizationRequests {
    const val TIMEOUT_MILLIS = 2 * 60_000L
    private const val MAX_PENDING = 8
    private val pending = LinkedHashMap<String, AutomationAuthorizationRequest>()

    /** Returns the existing request for the package while it is still pending, so repeated broadcasts do not stack dialogs. */
    @Synchronized
    fun create(packageName: String, label: String, nowMillis: Long, newId: () -> String = { AutomationTokens.generate().take(16) }): AutomationAuthorizationRequest {
        prune(nowMillis)
        pending.values.firstOrNull { it.packageName == packageName }?.let { return it }
        while (pending.size >= MAX_PENDING) pending.remove(pending.keys.first())
        return AutomationAuthorizationRequest(newId(), packageName, label, nowMillis).also { pending[it.id] = it }
    }

    @Synchronized
    fun get(id: String, nowMillis: Long): AutomationAuthorizationRequest? {
        prune(nowMillis)
        return pending[id]
    }

    @Synchronized
    fun remove(id: String): AutomationAuthorizationRequest? = pending.remove(id)

    @Synchronized
    internal fun clear() = pending.clear()

    private fun prune(nowMillis: Long) {
        pending.values.removeAll { nowMillis - it.createdAtMillis >= TIMEOUT_MILLIS }
    }
}

/** A validated `ACTION_CALL` request. Automation apps may add their own extras; unknown ones are ignored. */
internal data class AutomationCall(
    val token: String,
    val method: String,
    val arg: String?,
    val apiExtras: Map<String, Any?>,
    val requestId: String?,
)

internal fun automationCall(extras: Map<String, Any?>): AutomationCall? {
    val token = extras[ClusterTuneApi.Automation.EXTRA_TOKEN] as? String ?: return null
    val method = extras[ClusterTuneApi.Automation.EXTRA_METHOD] as? String ?: return null
    val arg = extras[ClusterTuneApi.Automation.EXTRA_ARG]
    if (arg != null && arg !is String) return null
    val revision = extras[ClusterTuneApi.Automation.EXTRA_EXPECTED_REVISION]
    if (revision != null && revision !is String) return null
    val requestId = extras[ClusterTuneApi.Automation.EXTRA_REQUEST_ID]?.toString()?.take(128)
    val apiExtras = if (revision != null) mapOf(ClusterTuneApi.Extra.EXPECTED_REVISION to revision) else emptyMap()
    return AutomationCall(token.trim(), method, arg as String?, apiExtras, requestId)
}

/** The registering package named in `ACTION_REGISTER`, if syntactically valid and not ClusterTune itself. */
internal fun automationRegistrationPackage(extras: Map<String, Any?>, ownPackage: String): String? {
    val packageName = (extras[ClusterTuneApi.Automation.EXTRA_PACKAGE] as? String)?.trim() ?: return null
    return packageName.takeIf { HostTelemetryParsers.isValidPackageName(it) && it != ownPackage }
}
