package com.aure.clustertune.model

import com.aure.clustertune.autotune.AdaptiveTuneRuntimeState

data class TunerState(
    val isLoading: Boolean = true,
    val isPrivilegedHostAvailable: Boolean = false,
    /** Why the latest privileged-host snapshot failed; null while the host is available. */
    val privilegedHostError: String? = null,
    val privilegedExecutionMethodId: String? = null,
    val policies: List<CpuPolicyInfo> = emptyList(),
    val gpuPolicy: GpuPolicyInfo? = null,
    val actualValues: Map<Int, Int> = emptyMap(),
    val currentValues: Map<Int, Int> = emptyMap(),
    val currentControls: ProfileControls = ProfileControls(),
    val actualControls: ProfileControls = ProfileControls(),
    val appliedControls: ProfileControls = ProfileControls(),
    val actualGpuMaxFrequencyHz: Int? = null,
    val currentGpuMaxFrequencyHz: Int? = null,
    val bundledProfiles: List<PerformanceProfile> = emptyList(),
    val userProfiles: List<PerformanceProfile> = emptyList(),
    val displayProfiles: List<PerformanceProfile> = emptyList(),
    val appProfileAssignments: List<AppProfileAssignment> = emptyList(),
    val profileSwitchHistory: List<ProfileSwitchHistoryEntry> = emptyList(),
    val autoTuneRuntime: AdaptiveTuneRuntimeState = AdaptiveTuneRuntimeState(),
    val selectedProfileId: String? = null,
    val selectedDisplayProfileId: String? = null,
    val selectedDisplayProfileName: String? = null,
    val activeDisplayProfileId: String? = null,
    val activeDisplayProfileName: String? = null,
    val lastAppliedDisplayProfileId: String? = null,
    val isManualSelection: Boolean = false,
    val isManualActive: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)
