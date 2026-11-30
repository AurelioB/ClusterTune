package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi.Method
import com.aure.clustertune.api.contract.ClusterTuneApi.Resource

/** App-internal limits and groupings. Public names live in the api-contract module's ClusterTuneApi. */
internal object ClusterTuneApiContract {
    val METHODS = listOf(
        Method.API_INFO, Method.STATE_GET, Method.TUNING_GET, Method.TUNING_SET,
        Method.PROFILE_LIST, Method.PROFILE_APPLY,
        Method.APP_LIST, Method.APP_SET, Method.APP_CLEAR, Method.DEVICE_GET,
    )

    /** A bare resource name stands for that resource's read method, in the API and the command line. */
    val SHORTCUTS = linkedMapOf(
        Resource.STATE to Method.STATE_GET,
        Resource.TUNING to Method.TUNING_GET,
        Resource.PROFILE to Method.PROFILE_LIST,
        Resource.APP to Method.APP_LIST,
        Resource.DEVICE to Method.DEVICE_GET,
        Resource.API to Method.API_INFO,
    )

    /** Methods that change the saved tuning; they accept `if_revision`. */
    val TUNING_MUTATIONS = setOf(Method.PROFILE_APPLY, Method.TUNING_SET)
    const val MAX_REQUEST_CHARS = 32_768
    const val MAX_RESPONSE_CHARS = 262_144

    /** The method a name stands for (itself or a shortcut), or null if unknown. */
    fun canonicalMethod(name: String): String? = SHORTCUTS[name] ?: name.takeIf { it in METHODS }
}
