package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import kotlinx.coroutines.withTimeoutOrNull

/** Result of checking a caller before running an API method. */
internal sealed interface AccessOutcome {
    data class Granted(val callerLabel: String) : AccessOutcome
    data class Refused(val response: ExternalApiResponse) : AccessOutcome
}

/**
 * Root-manager style gate: trusted and allowed callers run; denied ones are refused; an unknown app
 * triggers one question to the user, and the call that raised it waits for the answer. Other calls
 * from the same app while the question is open return `access_pending` instead of waiting, so an app
 * cannot tie up more than one Binder thread.
 */
internal suspend fun authorizeCaller(
    access: CallerAccess,
    callerLabelForTrusted: String,
    labelFor: (String) -> String,
    showPrompt: (AppAccessRequest) -> Unit,
    recordUse: suspend (AppAccessEntry) -> Unit,
    nowMillis: Long,
    timeoutMillis: Long = AppAccessRequests.TIMEOUT_MILLIS,
): AccessOutcome = when (access) {
    CallerAccess.Trusted -> AccessOutcome.Granted(callerLabelForTrusted)
    is CallerAccess.Allowed -> {
        recordUse(access.entry)
        AccessOutcome.Granted(access.entry.label)
    }
    is CallerAccess.Denied -> denied(access.entry.label)
    CallerAccess.Unidentified -> AccessOutcome.Refused(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.ACCESS_DENIED,
        "ClusterTune could not identify the calling app"))
    is CallerAccess.Unknown -> {
        val started = AppAccessRequests.start(access.packageName, labelFor(access.packageName), nowMillis)
        if (!started.isNew) {
            pending(started.request.label)
        } else {
            showPrompt(started.request)
            when (withTimeoutOrNull(timeoutMillis) { started.result.await() }) {
                AccessDecision.ALLOWED -> AccessOutcome.Granted(started.request.label)
                AccessDecision.DENIED -> denied(started.request.label)
                null -> pending(started.request.label)
            }
        }
    }
}

private fun denied(label: String) = AccessOutcome.Refused(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.ACCESS_DENIED,
    "$label is not allowed to control ClusterTune. This can be changed in ClusterTune's Settings, under App access."))

private fun pending(label: String) = AccessOutcome.Refused(ExternalApiResponse(false, ClusterTuneApi.ErrorCode.ACCESS_PENDING,
    "Waiting for the user to allow $label in ClusterTune. Try again after approving."))
