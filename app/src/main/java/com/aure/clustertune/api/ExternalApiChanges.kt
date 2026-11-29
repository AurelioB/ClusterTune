package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import com.aure.clustertune.autotune.AdaptiveTuneRuntime
import com.aure.clustertune.data.ProfileStorage
import com.aure.clustertune.data.SettingsStorage
import com.aure.clustertune.data.retryTransientReads
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Publishes data-free `ContentResolver.notifyChange` signals for API observers.
 *
 * Installed once per process. Its collectors are suspended on existing in-memory/DataStore
 * flows and wake only when those values change; there is no timer or hardware polling.
 * Auto Tune ceiling steps are deliberately not signalled, only session start/stop/target.
 */
internal object ExternalApiChanges {
    val STATE_URI: Uri = "${ClusterTuneApi.URI}/${ClusterTuneApi.PATH_STATE}".toUri()
    val PROFILES_URI: Uri = "${ClusterTuneApi.URI}/${ClusterTuneApi.PATH_PROFILES}".toUri()
    val ASSIGNMENTS_URI: Uri = "${ClusterTuneApi.URI}/${ClusterTuneApi.PATH_APP_ASSIGNMENTS}".toUri()

    private val installed = AtomicBoolean(false)
    @Volatile private var resolver: ContentResolver? = null

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val app = context.applicationContext
        resolver = app.contentResolver
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            Log.w(TAG, "API change observer stopped", error)
        })
        val profiles = ProfileStorage(app)
        val settings = SettingsStorage(app)
        scope.launch {
            AdaptiveTuneRuntime.state.map { Triple(it.active, it.targetFps, it.packageName) }
                .changes().collect { notify(STATE_URI) }
        }
        scope.launch {
            profiles.normalSettings.retrying().changes().collect { notify(STATE_URI) }
        }
        scope.launch {
            combine(profiles.profiles, profiles.displayOrder) { stored, order -> stored to order }
                .retrying().changes().collect { notify(PROFILES_URI) }
        }
        scope.launch {
            combine(profiles.appProfileAssignments, settings.settings.map { it.autoTuneEnabled }) { assignments, enabled ->
                assignments to enabled
            }.retrying().changes().collect { notify(ASSIGNMENTS_URI) }
        }
    }

    /** Signals that live or saved settings changed. Safe to call before [install] (no-op). */
    fun notifyState() = notify(STATE_URI)

    private fun notify(uri: Uri) {
        val target = resolver ?: return
        runCatching { target.notifyChange(uri, null) }
            .onFailure { Log.w(TAG, "Could not publish API change for $uri", it) }
    }

    private fun <T> Flow<T>.changes(): Flow<T> = distinctUntilChanged().drop(1)
    private fun <T> Flow<T>.retrying(): Flow<T> = retryTransientReads { Log.w(TAG, "Retrying API change source", it) }

    private const val TAG = "ExternalApiChanges"
}
