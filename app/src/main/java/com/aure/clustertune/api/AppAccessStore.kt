package com.aure.clustertune.api

import android.content.Context
import android.content.pm.PackageManager
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.appAccessDataStore by preferencesDataStore(name = "clustertune_app_access")

/** Remembered access decisions. Kept apart from profiles so changing access never touches tuning data. */
class AppAccessStore(context: Context) {
    private val dataStore = context.applicationContext.appAccessDataStore
    private val entriesKey = stringPreferencesKey("entries")
    private val serializer = ListSerializer(AppAccessEntry.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    val entries: Flow<List<AppAccessEntry>> = dataStore.data.map(::decode).distinctUntilChanged()

    suspend fun current(): List<AppAccessEntry> = entries.first()

    suspend fun decide(packageName: String, label: String, decision: AccessDecision, nowMillis: Long = System.currentTimeMillis()) =
        update { it.withDecision(packageName, label, decision, nowMillis) }

    /** Forgets the app; it is asked again on its next request. */
    suspend fun remove(packageName: String) = update { it.without(packageName) }

    /** Records use at most once a minute, so frequent automation does not rewrite storage on every call. */
    suspend fun recordUse(entry: AppAccessEntry, nowMillis: Long = System.currentTimeMillis()) {
        val last = entry.lastUsedAtMillis
        if (last == null || nowMillis - last >= LAST_USE_RESOLUTION_MILLIS) update { it.withLastUse(entry.packageName, nowMillis) }
    }

    /** The allowed app's plugin key, created on first use. Null unless the app is allowed. */
    suspend fun pluginKey(packageName: String): String? {
        var key: String? = null
        update { entries ->
            val entry = entries.firstOrNull { it.packageName == packageName && it.decision == AccessDecision.ALLOWED }
                ?: return@update entries
            key = entry.pluginKey ?: PluginKeys.generate()
            if (entry.pluginKey == null) entries.withPluginKey(packageName, key!!) else entries
        }
        return key
    }

    private suspend fun update(transform: (List<AppAccessEntry>) -> List<AppAccessEntry>) {
        dataStore.edit { it[entriesKey] = json.encodeToString(serializer, transform(decode(it))) }
    }

    private fun decode(preferences: Preferences): List<AppAccessEntry> =
        preferences[entriesKey]?.let { raw -> runCatching { json.decodeFromString(serializer, raw) }.getOrNull() }.orEmpty()

    private companion object {
        const val LAST_USE_RESOLUTION_MILLIS = 60_000L
    }
}

/** The app's user-visible name, or null when it is not installed or not visible to ClusterTune. */
internal fun appLabel(context: Context, packageName: String): String? = try {
    val packageManager = context.packageManager
    packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString().ifBlank { packageName }
} catch (_: PackageManager.NameNotFoundException) {
    null
}

/** The name shown in access questions, App access and History; ADB has a fixed name. */
internal fun accessLabel(context: Context, packageName: String): String =
    if (packageName == ADB_PACKAGE) ADB_LABEL else appLabel(context, packageName) ?: packageName
