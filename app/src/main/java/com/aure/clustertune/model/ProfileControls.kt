package com.aure.clustertune.model

import kotlinx.serialization.Serializable

/** Optional profile settings. Empty fields retain the legacy automatic minimum/default governor. */
@Serializable
data class ProfileControls(
    val minFrequencies: Map<Int, Int> = emptyMap(),
    val cpuGovernors: Map<Int, String> = emptyMap(),
    val gpuGovernor: String? = null,
) {
    val isEmpty: Boolean get() = minFrequencies.isEmpty() && cpuGovernors.isEmpty() && gpuGovernor == null

    /** A temporary system boost may make the effective minimum higher than the requested floor. */
    fun isSatisfiedBy(actual: ProfileControls): Boolean =
        minFrequencies.all { (id, value) -> (actual.minFrequencies[id] ?: 0) >= value } &&
            cpuGovernors.all { (id, value) -> actual.cpuGovernors[id] == value } &&
            (gpuGovernor == null || gpuGovernor == actual.gpuGovernor)

    fun withMinimum(id: Int, value: Int?): ProfileControls = copy(
        minFrequencies = if (value == null) minFrequencies - id else minFrequencies + (id to value),
    )

    fun withGovernor(id: Int, value: String?): ProfileControls = copy(
        cpuGovernors = if (value == null) cpuGovernors - id else cpuGovernors + (id to value),
    )
}
