package com.aure.clustertune.plugin

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.aure.clustertune.api.AccessDecision
import com.aure.clustertune.api.ExternalApiRequests
import com.aure.clustertune.api.ExternalApiResponse
import com.aure.clustertune.api.acceptsPluginKey
import com.aure.clustertune.api.contract.ClusterTuneApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs a configured plugin action. The broadcast does not identify its sender, so the action must
 * carry the plugin key of an app that is still allowed; denying or forgetting the app in Settings
 * stops its actions.
 */
class PluginFireReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != LocalePlugin.ACTION_FIRE_SETTING) return
        val action = intent.getBundleExtra(LocalePlugin.EXTRA_BUNDLE)?.let { bundle ->
            @Suppress("DEPRECATION")
            runCatching { bundle.keySet().associateWith { bundle.get(it) } }.getOrNull()
        }?.let(PluginAction::from)
        val pending = goAsync()
        scope.launch {
            try {
                val response = if (action == null) {
                    ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT,
                        "This ClusterTune action is incomplete. Open it in the automation app and save it again.")
                } else {
                    run(context, action)
                }
                signalFinish(context, intent, response)
                if (isOrderedBroadcast) {
                    pending.resultCode = if (response.ok) TaskerExtensions.RESULT_CODE_OK else TaskerExtensions.RESULT_CODE_FAILED
                }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun run(context: Context, action: PluginAction): ExternalApiResponse {
        val store = ExternalApiRequests.container(context).appAccess
        val entry = store.current().firstOrNull { it.packageName == action.host }
        if (!entry.acceptsPluginKey(action.key)) {
            val label = entry?.label ?: action.host
            val message = when (entry?.decision) {
                AccessDecision.DENIED -> "$label is not allowed to control ClusterTune. This can be changed in ClusterTune's Settings, under App access."
                // Forgotten or reset since the action was saved: its key no longer matches.
                else -> "This action was set up before $label's access was reset. Open it in $label and save it again."
            }
            return ExternalApiResponse(false, ClusterTuneApi.ErrorCode.ACCESS_DENIED, message)
        }
        store.recordUse(entry!!)
        return try {
            ExternalApiRequests.execute(context, "Plugin · ${entry.label}", action.method, action.arg, emptyMap())
        } catch (failure: RuntimeException) {
            ExternalApiResponse(false, ClusterTuneApi.ErrorCode.OPERATION_FAILED, failure.message ?: "The action failed")
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * Reports the result through the host's completion intent, as Tasker's TaskerPlugin.signalFinish does.
 * Any app can send a fire broadcast with any completion intent, so ClusterTune refuses to deliver it to
 * itself (its own components are not exported) and strips URI grants it would otherwise give.
 */
internal fun signalFinish(context: Context, fireIntent: Intent, response: ExternalApiResponse): Boolean {
    val uri = fireIntent.getStringExtra(TaskerExtensions.COMPLETION_INTENT) ?: return false
    val completion = runCatching { Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) }.getOrElse {
        Log.w("ClusterTunePlugin", "Unreadable completion intent", it)
        return false
    }
    val servicePackage = completion.getStringExtra(TaskerExtensions.CALL_SERVICE_PACKAGE)
    val service = completion.getStringExtra(TaskerExtensions.CALL_SERVICE)
    val callsService = servicePackage != null && service != null && completion.hasExtra(TaskerExtensions.CALL_SERVICE_FOREGROUND)
    if (callsService) completion.component = ComponentName(servicePackage!!, service!!)
    if (!isSafeCompletionTarget(context.packageName, completion.`package`, completion.component?.packageName, completion.selector != null)) {
        Log.w("ClusterTunePlugin", "Refused a completion intent addressed to ClusterTune")
        return false
    }
    completion.removeFlags(GRANT_FLAGS)
    completion.clipData = null
    completion.putExtra(TaskerExtensions.RESULT_CODE, if (response.ok) TaskerExtensions.RESULT_CODE_OK else TaskerExtensions.RESULT_CODE_FAILED)
    completion.putExtra(TaskerExtensions.VARIABLES, Bundle().apply { PluginVariables.from(response).forEach(::putString) })
    return runCatching {
        when {
            !callsService -> context.sendBroadcast(completion)
            completion.getBooleanExtra(TaskerExtensions.CALL_SERVICE_FOREGROUND, false) -> context.startForegroundService(completion)
            else -> context.startService(completion)
        }
    }.onFailure { Log.w("ClusterTunePlugin", "Could not deliver the plugin result", it) }.isSuccess
}

private const val GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

/** A completion may go to the host or another app, never to ClusterTune; selectors could hide the target. */
internal fun isSafeCompletionTarget(ownPackage: String, targetPackage: String?, componentPackage: String?, hasSelector: Boolean): Boolean =
    !hasSelector && targetPackage != ownPackage && componentPackage != ownPackage
