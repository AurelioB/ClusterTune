package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi.Method

/** App-internal limits and groupings. Public names live in the api-contract module's ClusterTuneApi. */
internal object ClusterTuneApiContract {
    val METHODS = listOf(
        Method.GET_API_INFO, Method.LIST_PROFILES, Method.GET_CURRENT, Method.GET_CAPABILITIES,
        Method.APPLY_PROFILE, Method.SET_VALUES,
        Method.LIST_APP_ASSIGNMENTS, Method.SET_APP_ASSIGNMENT, Method.CLEAR_APP_ASSIGNMENT,
    )
    val NORMAL_MUTATIONS = setOf(Method.APPLY_PROFILE, Method.SET_VALUES)
    const val MAX_REQUEST_CHARS = 32_768
    const val MAX_RESPONSE_CHARS = 262_144
}

/** Check the Binder identity on every request, including otherwise unsupported provider methods. */
internal fun isExternalApiCallerAllowed(callingUid: Int, ownUid: Int, hasControlPermission: Boolean): Boolean =
    callingUid == ownUid || callingUid == 0 || callingUid == 2000 || hasControlPermission
