package com.aure.clustertune.api

/** Public IPC names. The API transports only Android primitives and JSON, never app classes. */
object ClusterTuneApiContract {
    const val VERSION = 1
    const val AUTHORITY = "com.aure.clustertune.api"
    const val URI = "content://$AUTHORITY"
    const val CONTROL_PERMISSION = "com.aure.clustertune.permission.CONTROL_PROFILES"

    const val GET_API_INFO = "get_api_info"
    const val LIST_PROFILES = "list_profiles"
    const val GET_CURRENT = "get_current"
    const val GET_CAPABILITIES = "get_capabilities"
    const val APPLY_PROFILE = "apply_profile"
    const val SET_VALUES = "set_values"

    const val EXTRA_API_VERSION = "api_version"
    const val RESULT_OK = "ok"
    const val RESULT_CODE = "code"
    const val RESULT_MESSAGE = "message"
    /** A JSON object. Kept as a string so callers need no ClusterTune classes or dependencies. */
    const val RESULT_DATA = "data"

    val METHODS = listOf(GET_API_INFO, LIST_PROFILES, GET_CURRENT, GET_CAPABILITIES, APPLY_PROFILE, SET_VALUES)
    internal const val MAX_REQUEST_CHARS = 32_768
    internal const val MAX_RESPONSE_CHARS = 262_144
}

/** Check the Binder identity on every request, including otherwise unsupported provider methods. */
internal fun isExternalApiCallerAllowed(callingUid: Int, ownUid: Int, hasControlPermission: Boolean): Boolean =
    callingUid == ownUid || callingUid == 0 || callingUid == 2000 || hasControlPermission
