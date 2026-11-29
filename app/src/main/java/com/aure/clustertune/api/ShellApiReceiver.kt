package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ADB entry point for firmware without Android's `content` command.
 *
 * The manifest requires senders to hold `android.permission.DUMP`, which only the ADB shell,
 * root and the system hold (it is not grantable to ordinary apps without ADB). The reply is the
 * provider's reply as JSON in the ordered-broadcast result data, which `am broadcast` prints.
 */
class ShellApiReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        scope.launch {
            val response = try {
                @Suppress("DEPRECATION")
                val values = intent.extras?.let { bundle -> bundle.keySet().associateWith { bundle.get(it) } }.orEmpty()
                val request = shellApiRequest(values)
                if (request == null) {
                    ExternalApiResponse(false, "invalid_argument",
                        "Pass the method as --es ${ClusterTuneApi.Shell.EXTRA_METHOD} and any argument as --es ${ClusterTuneApi.Shell.EXTRA_ARG}")
                } else {
                    ExternalApiRequests.execute(context, "adb shell", request.first, request.second, request.third)
                }
            } catch (failure: RuntimeException) {
                ExternalApiResponse(false, "operation_failed", failure.message ?: "The operation failed")
            }
            try {
                pending.setResult(if (response.ok) Activity.RESULT_OK else RESULT_API_FAILURE, response.toJson().toString(), null)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val RESULT_API_FAILURE = 1
    }
}
