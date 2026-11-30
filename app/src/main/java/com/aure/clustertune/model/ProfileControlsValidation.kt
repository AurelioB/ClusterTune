package com.aure.clustertune.model

/** Validate the entire optional configuration before writing any domain. */
fun validateProfileControls(
    controls: ProfileControls,
    policies: List<CpuPolicyInfo>,
    maximums: Map<Int, Int>,
    gpuPolicy: GpuPolicyInfo?,
) {
    val byId = policies.associateBy { it.id }
    controls.minFrequencies.forEach { (id, minimum) ->
        val policy = requireNotNull(byId[id]) { "CPU policy $id is unavailable" }
        require(minimum > 0 && minimum in (policy.supportedFrequencies + policy.minimumCandidates) && minimum <= (maximums[id] ?: policy.currentMaxFreq)) {
            "Unsupported minimum or minimum exceeds maximum for CPU $id"
        }
    }
    controls.cpuGovernors.forEach { (id, governor) ->
        val policy = requireNotNull(byId[id]) { "CPU policy $id is unavailable" }
        require(policy.governorPath != null && governor in policy.availableGovernors) { "Unsupported governor for CPU $id: $governor" }
    }
    controls.gpuGovernor?.let { governor ->
        require(gpuPolicy?.let { it.governorPath != null && governor in it.availableGovernors } == true) { "Unsupported GPU governor: $governor" }
    }
}
