package com.aure.clustertune.api

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.aure.clustertune.AppContainer
import com.aure.clustertune.apps.AppDetectionService
import com.aure.clustertune.apps.AppDetectionState
import com.aure.clustertune.autotune.AdaptiveTuneRuntime
import com.aure.clustertune.data.PerformanceRepository
import com.aure.clustertune.data.StoredNormalSettings
import com.aure.clustertune.model.AppProfileAssignment
import com.aure.clustertune.model.ProfileStateResolver
import com.aure.clustertune.model.TunerState
import com.aure.clustertune.tile.PerformanceTileService
import kotlinx.coroutines.flow.first

internal class PerformanceExternalApiBackend(
    private val container: AppContainer,
    private val context: Context,
    private val callerLabel: String,
) : ExternalApiBackend {

    override val ownPackageName: String get() = context.packageName

    private val manualApply = ExternalApiManualApply(
        applyValues = { state, target, token, precondition ->
            container.repository.applyValues(
                policies = state.policies,
                selectedValues = target.maximums,
                gpuPolicy = state.gpuPolicy,
                selectedGpuMaxFrequencyHz = target.gpuMaximum,
                controls = target.controls,
                isReset = target.isStock,
                appliedDisplayProfileId = target.profileId ?: ProfileStateResolver.MANUAL_PROFILE_ID,
                manualRequestToken = token,
                precondition = precondition,
            )
        },
        readStoredNormal = { container.profileStorage.normalSettings.first() },
        recordSwitch = { profileId, name ->
            container.repository.logProfileSwitch(profileId, name, "External API · $callerLabel")
        },
        afterApply = { PerformanceTileService.refreshActiveTile() },
        onWarning = { message, error -> Log.w(TAG, message, error) },
    )

    override suspend fun readState(): TunerState {
        // A provider can cold-start the app before AppContainer's settings observer runs.
        container.privilegedExecutionResolver.setConfiguredMethodId(
            container.settingsStorage.settings.first().privilegedExecutionMethodId,
        )
        return container.repository.observeState().first().copy(autoTuneRuntime = AdaptiveTuneRuntime.state.value)
    }

    override suspend fun readContext(): ExternalApiContext {
        val detection = AppDetectionState.status.value
        return ExternalApiContext(
            storedNormal = container.profileStorage.normalSettings.first(),
            effective = container.profileStorage.effectiveProfileState.first(),
            autoTuneEnabled = container.settingsStorage.settings.first().autoTuneEnabled,
            appDetectionConnected = detection.available,
            appDetectionError = detection.error,
        )
    }

    override suspend fun apply(state: TunerState, target: ExternalApiTarget, expectedRevision: String?): ExternalApiApplied =
        manualApply.run(state, target, expectedRevision)

    override fun appLabel(packageName: String): String? = try {
        val packageManager = context.packageManager
        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString().ifBlank { packageName }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    override suspend fun saveAssignment(assignment: AppProfileAssignment): Boolean =
        container.repository.saveAppProfileAssignment(assignment)

    override suspend fun deleteAssignment(packageName: String): Boolean =
        container.repository.deleteAppProfileAssignment(packageName)

    override fun requestAppDetection() {
        if (AppDetectionState.status.value.available) return
        // Android 12+ may refuse a foreground-service start while ClusterTune is in the
        // background. The assignment is saved either way and applies once detection runs.
        runCatching { AppDetectionService.start(context) }
            .onFailure { Log.i(TAG, "App detection could not be started from the API", it) }
    }

    private companion object {
        const val TAG = "ClusterTuneApi"
    }
}

/**
 * The manual-apply contract shared with the UI: one manual token, an optional precondition
 * evaluated under the repository's apply lock, and an explicit normal-state persistence result.
 * Work after a successful hardware write is best effort and never reported as a failed apply.
 */
internal class ExternalApiManualApply(
    private val applyValues: suspend (TunerState, ExternalApiTarget, Long, (suspend () -> Boolean)?) -> Result<PerformanceRepository.ApplyOutcome>,
    private val readStoredNormal: suspend () -> StoredNormalSettings,
    private val recordSwitch: suspend (profileId: String, name: String) -> Unit,
    private val afterApply: () -> Unit,
    private val onWarning: (String, Throwable) -> Unit,
    private val allocateToken: () -> Long = PerformanceRepository::allocateManualRequestToken,
    private val isTokenCurrent: (Long) -> Boolean = PerformanceRepository::isManualRequestCurrent,
) {
    suspend fun run(state: TunerState, target: ExternalApiTarget, expectedRevision: String?): ExternalApiApplied {
        val token = allocateToken()
        val precondition: (suspend () -> Boolean)? = expectedRevision?.let { expected ->
            { normalRevision(readStoredNormal()) == expected }
        }
        val outcome = applyValues(state, target, token, precondition).getOrElse { failure ->
            when (failure) {
                is PerformanceRepository.SupersededManualApplyException ->
                    throw ExternalApiFailure("superseded", "A newer manual request superseded this request")
                is PerformanceRepository.ApplyPreconditionFailedException ->
                    conflict(runCatching { normalRevision(readStoredNormal()) }.getOrNull())
                else -> throw ExternalApiFailure("apply_failed", failure.message ?: "The settings could not be applied")
            }
        }
        if (!isTokenCurrent(token)) {
            throw ExternalApiFailure("superseded", "Hardware was updated, but a newer manual request superseded it. Read get_current.")
        }
        if (!outcome.normalStatePersisted) {
            throw ExternalApiFailure("persistence_failed", "Hardware was updated, but the normal profile could not be saved. Read get_current before retrying.")
        }
        val profileId = target.profileId ?: ProfileStateResolver.MANUAL_PROFILE_ID
        runCatching { recordSwitch(profileId, target.profileName) }
            .onFailure { onWarning("Applied settings could not be recorded in History", it) }
        runCatching { afterApply() }
            .onFailure { onWarning("Quick Settings tile could not be refreshed", it) }
        val revision = runCatching { normalRevision(readStoredNormal()) }
            .onFailure { onWarning("Saved settings could not be read after apply", it) }
            .getOrNull()
        return ExternalApiApplied(outcome.actualValues, outcome.actualGpuMaxFrequencyHz, revision)
    }
}
