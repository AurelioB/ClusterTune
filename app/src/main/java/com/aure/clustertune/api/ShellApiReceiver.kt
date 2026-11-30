package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ADB entry point for firmware without Android's `content` command.
 *
 * The manifest requires senders to hold `android.permission.DUMP`, which only the ADB shell,
 * root and the system hold (it is not grantable to ordinary apps without ADB). Android does not say
 * which of them sent a broadcast, so every call here needs the user's ADB access decision, asked on
 * first use like the provider. The reply is the provider's reply as JSON in the ordered-broadcast
 * result data, which `am broadcast` prints.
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
                    when (val access = authorize(context)) {
                        is AccessOutcome.Refused -> access.response
                        is AccessOutcome.Granted ->
                            ExternalApiRequests.execute(context, access.callerLabel, request.first, request.second, request.third)
                    }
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

    private suspend fun authorize(context: Context): AccessOutcome {
        val store = ExternalApiRequests.container(context).appAccess
        return authorizeCaller(
            access = decideAccess(SHELL_UID, Process.myUid(), emptyList(), store.current()),
            callerLabelForTrusted = ADB_LABEL,
            labelFor = { packageName -> accessLabel(context, packageName) },
            showPrompt = { request -> AppAccessPrompt.show(context, request) },
            recordUse = store::recordUse,
            nowMillis = System.currentTimeMillis(),
            timeoutMillis = WAIT_FOR_ANSWER_MILLIS,
        )
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val RESULT_API_FAILURE = 1
        /** `am broadcast` sends background broadcasts, which Android abandons after 60 seconds. */
        const val WAIT_FOR_ANSWER_MILLIS = 45_000L
    }
}
