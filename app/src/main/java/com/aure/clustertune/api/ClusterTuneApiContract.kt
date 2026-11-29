package com.aure.clustertune.api

/** Public IPC names. The API transports only Android primitives and JSON, never app classes. */
object ClusterTuneApiContract {
    const val VERSION = 1
    const val AUTHORITY = "com.aure.clustertune.api"
    const val URI = "content://$AUTHORITY"
    const val CONTROL_PERMISSION = "com.aure.clustertune.permission.CONTROL_PROFILES"

    /** Observer paths under [URI]; notifications carry no data, re-read with a method call. */
    const val PATH_STATE = "state"
    const val PATH_PROFILES = "profiles"
    const val PATH_APP_ASSIGNMENTS = "app_assignments"

    const val GET_API_INFO = "get_api_info"
    const val LIST_PROFILES = "list_profiles"
    const val GET_CURRENT = "get_current"
    const val GET_CAPABILITIES = "get_capabilities"
    const val APPLY_PROFILE = "apply_profile"
    const val SET_VALUES = "set_values"
    const val LIST_APP_ASSIGNMENTS = "list_app_assignments"
    const val SET_APP_ASSIGNMENT = "set_app_assignment"
    const val CLEAR_APP_ASSIGNMENT = "clear_app_assignment"

    const val EXTRA_API_VERSION = "api_version"
    /** Optional String extra for apply_profile/set_values; compared with get_current's normal.revision. */
    const val EXTRA_EXPECTED_REVISION = "expected_revision"

    /** `am broadcast` entry point for firmware without the `content` command; requires DUMP (ADB shell/root). */
    const val SHELL_RECEIVER = "com.aure.clustertune/.api.ShellApiReceiver"
    const val SHELL_EXTRA_METHOD = "method"
    const val SHELL_EXTRA_ARG = "arg"

    const val RESULT_OK = "ok"
    const val RESULT_CODE = "code"
    const val RESULT_MESSAGE = "message"
    /** A JSON object. Kept as a string so callers need no ClusterTune classes or dependencies. */
    const val RESULT_DATA = "data"

    val METHODS = listOf(
        GET_API_INFO, LIST_PROFILES, GET_CURRENT, GET_CAPABILITIES, APPLY_PROFILE, SET_VALUES,
        LIST_APP_ASSIGNMENTS, SET_APP_ASSIGNMENT, CLEAR_APP_ASSIGNMENT,
    )
    internal val NORMAL_MUTATIONS = setOf(APPLY_PROFILE, SET_VALUES)
    internal const val MAX_REQUEST_CHARS = 32_768
    internal const val MAX_RESPONSE_CHARS = 262_144
}

/** Check the Binder identity on every request, including otherwise unsupported provider methods. */
internal fun isExternalApiCallerAllowed(callingUid: Int, ownUid: Int, hasControlPermission: Boolean): Boolean =
    callingUid == ownUid || callingUid == 0 || callingUid == 2000 || hasControlPermission
