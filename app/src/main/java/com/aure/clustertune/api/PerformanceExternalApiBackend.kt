package com.aure.clustertune.api

import com.aure.clustertune.AppContainer
import com.aure.clustertune.autotune.AdaptiveTuneRuntime
import com.aure.clustertune.data.PerformanceRepository
import com.aure.clustertune.model.ProfileStateResolver
import com.aure.clustertune.model.TunerState
import com.aure.clustertune.tile.PerformanceTileService
import kotlinx.coroutines.flow.first

internal class PerformanceExternalApiBackend(
    private val container: AppContainer,
    private val callerLabel: String,
) : ExternalApiBackend {
    override suspend fun readState(): TunerState {
        // A provider can cold-start the app before AppContainer's settings observer runs.
        container.privilegedExecutionResolver.setConfiguredMethodId(
            container.settingsStorage.settings.first().privilegedExecutionMethodId,
        )
        return container.repository.observeState().first().copy(autoTuneRuntime = AdaptiveTuneRuntime.state.value)
    }

    override suspend fun apply(state: TunerState, target: ExternalApiTarget): ExternalApiApplied {
        val token = PerformanceRepository.allocateManualRequestToken()
        val profileId = target.profileId ?: ProfileStateResolver.MANUAL_PROFILE_ID
        val result = container.repository.applyValues(
            policies = state.policies,
            selectedValues = target.maximums,
            gpuPolicy = state.gpuPolicy,
            selectedGpuMaxFrequencyHz = target.gpuMaximum,
            controls = target.controls,
            isReset = target.isStock,
            appliedDisplayProfileId = profileId,
            manualRequestToken = token,
        )
        val outcome = result.getOrElse { failure ->
            if (failure is PerformanceRepository.SupersededManualApplyException) {
                throw ExternalApiFailure("superseded", "A newer manual request superseded this request")
            }
            throw ExternalApiFailure("apply_failed", failure.message ?: "The profile could not be applied")
        }
        if (!PerformanceRepository.isManualRequestCurrent(token)) {
            throw ExternalApiFailure("superseded", "A newer manual request superseded this request")
        }
        // The repository preserves a useful hardware outcome if persistence fails. IPC callers
        // also need to know that those settings would not survive a restore or process restart.
        val storage = container.profileStorage
        if (storage.lastValues.first() != target.maximums || storage.lastControls.first() != target.controls ||
            storage.lastGpuValue.first() != outcome.actualGpuMaxFrequencyHz ||
            storage.lastAppliedDisplayProfileId.first() != profileId) {
            throw ExternalApiFailure("persistence_failed", "Hardware was updated, but the normal profile could not be saved. Read get_current before retrying.")
        }
        container.repository.logProfileSwitch(profileId, target.profileName, "External API · $callerLabel")
        PerformanceTileService.refreshActiveTile()
        return ExternalApiApplied(outcome.actualValues, outcome.actualGpuMaxFrequencyHz)
    }
}
