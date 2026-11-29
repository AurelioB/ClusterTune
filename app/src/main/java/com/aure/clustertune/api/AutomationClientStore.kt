package com.aure.clustertune.api

import android.content.Context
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

private val Context.automationDataStore by preferencesDataStore(name = "clustertune_automation")

/** Approved automation apps. Kept apart from profiles so revoking access never touches tuning data. */
class AutomationClientStore(context: Context) {
    private val dataStore = context.applicationContext.automationDataStore
    private val clientsKey = stringPreferencesKey("clients")
    private val serializer = ListSerializer(AutomationClient.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    val clients: Flow<List<AutomationClient>> = dataStore.data.map(::decode).distinctUntilChanged()

    /** Stores a new token for the package (replacing any previous one) and returns it; it is not recoverable later. */
    suspend fun register(packageName: String, label: String, nowMillis: Long = System.currentTimeMillis()): String {
        val token = AutomationTokens.generate()
        val client = AutomationClient(packageName, label, AutomationTokens.hash(token), nowMillis)
        dataStore.edit { it[clientsKey] = encode(decode(it).withRegistration(client)) }
        return token
    }

    /** The client owning the token, or null. Last use is recorded at most once a minute. */
    suspend fun authenticate(token: String, nowMillis: Long = System.currentTimeMillis()): AutomationClient? {
        val client = clients.first().findByToken(token) ?: return null
        if (client.lastUsedAtMillis == null || nowMillis - client.lastUsedAtMillis >= LAST_USE_RESOLUTION_MILLIS) {
            dataStore.edit { it[clientsKey] = encode(decode(it).withLastUse(client.packageName, nowMillis)) }
        }
        return client
    }

    suspend fun revoke(packageName: String): Boolean {
        var removed = false
        dataStore.edit { preferences ->
            val existing = decode(preferences)
            val updated = existing.withoutPackage(packageName)
            removed = updated.size != existing.size
            preferences[clientsKey] = encode(updated)
        }
        return removed
    }

    private fun decode(preferences: Preferences): List<AutomationClient> =
        preferences[clientsKey]?.let { raw -> runCatching { json.decodeFromString(serializer, raw) }.getOrNull() }.orEmpty()

    private fun encode(clients: List<AutomationClient>): String = json.encodeToString(serializer, clients)

    private companion object {
        const val LAST_USE_RESOLUTION_MILLIS = 60_000L
    }
}
