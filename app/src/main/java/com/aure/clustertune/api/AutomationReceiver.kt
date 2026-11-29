package com.aure.clustertune.api

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.api.contract.ClusterTuneApi.Automation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Entry point for automation apps (Tasker, MacroDroid), which cannot hold the provider permission.
 *
 * Android does not identify a broadcast's sender, so authorization is an explicit handshake:
 * `ACTION_REGISTER` names a package and asks the user; the resulting token is delivered only to that
 * package (and shown once to the user). `ACTION_CALL` must carry a registered token, and its result is
 * sent only to the package the token was issued to. A spoofed registration therefore never yields a
 * token to the spoofing app.
 */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val extras = intent.extrasMap() ?: return reply(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT, "Invalid extras"))
        when (intent.action) {
            Automation.ACTION_REGISTER -> register(context, extras)
            Automation.ACTION_CALL -> call(context, extras)
        }
    }

    private fun register(context: Context, extras: Map<String, Any?>) {
        val packageName = automationRegistrationPackage(extras, context.packageName)
            ?: return reply(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT,
                "Set ${Automation.EXTRA_PACKAGE} to the automation app's own package name"))
        val label = appLabel(context, packageName)
            ?: return reply(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT,
                "$packageName is not installed or not visible to ClusterTune"))
        val request = AutomationAuthorizationRequests.create(packageName, label, System.currentTimeMillis())
        AutomationAuthorizationPrompt.show(context, request)
        reply(ExternalApiResponse(true, ClusterTuneApi.ErrorCode.OK, "Waiting for the user's decision"))
    }

    private fun call(context: Context, extras: Map<String, Any?>) {
        val request = automationCall(extras)
            ?: return reply(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT,
                "Set ${Automation.EXTRA_TOKEN} and ${Automation.EXTRA_METHOD}"))
        val pending = goAsync()
        scope.launch {
            try {
                val store = AutomationClientStore(context)
                val client = store.authenticate(request.token)
                if (client == null) {
                    Log.w(TAG, "Rejected an automation call with an unknown token")
                    pending.setResult(RESULT_API_FAILURE, ExternalApiResponse(false, ClusterTuneApi.ErrorCode.UNAUTHORIZED,
                        "Unknown or revoked token. Register again with ${Automation.ACTION_REGISTER}.").toJson().toString(), null)
                    return@launch
                }
                val response = try {
                    ExternalApiRequests.execute(context, "Automation · ${client.label}", request.method, request.arg, request.apiExtras)
                } catch (failure: RuntimeException) {
                    ExternalApiResponse(false, ClusterTuneApi.ErrorCode.OPERATION_FAILED, failure.message ?: "The operation failed")
                }
                pending.setResult(if (response.ok) Activity.RESULT_OK else RESULT_API_FAILURE, response.toJson().toString(), null)
                context.sendBroadcast(resultIntent(client.packageName, request, response))
            } finally {
                pending.finish()
            }
        }
    }

    private fun reply(response: ExternalApiResponse) {
        // Only ordered broadcasts carry a result; automation apps normally ignore it.
        if (isOrderedBroadcast) setResult(if (response.ok) Activity.RESULT_OK else RESULT_API_FAILURE, response.toJson().toString(), null)
    }

    private companion object {
        const val TAG = "ClusterTuneAutomation"
        const val RESULT_API_FAILURE = 1
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** The result of an automation call, as flat extras that automation apps can read into variables. */
internal fun resultIntent(packageName: String, call: AutomationCall, response: ExternalApiResponse): Intent =
    Intent(Automation.ACTION_RESULT).setPackage(packageName).apply {
        call.requestId?.let { putExtra(Automation.EXTRA_REQUEST_ID, it) }
        putExtra(Automation.EXTRA_METHOD, call.method)
        putExtra(Automation.EXTRA_OK, response.ok)
        putExtra(Automation.EXTRA_CODE, response.code)
        response.message?.let { putExtra(Automation.EXTRA_MESSAGE, it.take(1000)) }
        putExtra(Automation.EXTRA_DATA, response.data.toString())
    }

internal fun appLabel(context: Context, packageName: String): String? = try {
    val packageManager = context.packageManager
    packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString().ifBlank { packageName }
} catch (_: PackageManager.NameNotFoundException) {
    null
}

@Suppress("DEPRECATION")
private fun Intent.extrasMap(): Map<String, Any?>? = try {
    extras?.let { bundle -> bundle.keySet().associateWith { bundle.get(it) } }.orEmpty()
} catch (_: RuntimeException) {
    null
}
