package com.aure.clustertune.plugin

import com.aure.clustertune.api.ExternalApiResponse
import com.aure.clustertune.api.contract.ClusterTuneApi.Method

/** Locale plugin protocol, implemented by Tasker, MacroDroid, Automate and other automation hosts. */
internal object LocalePlugin {
    const val ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
    const val ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
    const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
}

/** Tasker's protocol extensions, as defined by its published TaskerPlugin.java helper. */
internal object TaskerExtensions {
    /** Bundle entry: space-separated keys whose %variables Tasker replaces before each fire. */
    const val VARIABLE_REPLACE_KEYS = "net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS"
    /** Edit result extra: how long Tasker waits for the action to finish, in ms. */
    const val REQUESTED_TIMEOUT = "net.dinglisch.android.tasker.extras.REQUESTED_TIMEOUT"
    /** Edit result extra: String[] of "%name\nLabel\nDescription" for variables the action sets. */
    const val RELEVANT_VARIABLES = "net.dinglisch.android.tasker.RELEVANT_VARIABLES"
    /** Fire extra: an intent URI to send back when finished, with a result code and variables. */
    const val COMPLETION_INTENT = "net.dinglisch.android.tasker.extras.COMPLETION_INTENT"
    const val RESULT_CODE = "net.dinglisch.android.tasker.extras.RESULT_CODE"
    const val VARIABLES = "net.dinglisch.android.tasker.extras.VARIABLES"
    const val CALL_SERVICE_PACKAGE = "net.dinglisch.android.tasker.EXTRA_CALL_SERVICE_PACKAGE"
    const val CALL_SERVICE = "net.dinglisch.android.tasker.EXTRA_CALL_SERVICE"
    const val CALL_SERVICE_FOREGROUND = "net.dinglisch.android.tasker.EXTRA_CALL_SERVICE_FOREGROUND"
    const val RESULT_CODE_OK = -1
    /** Activity.RESULT_FIRST_USER + 1. */
    const val RESULT_CODE_FAILED = 2
    const val VARIABLE_ERROR_MESSAGE = "%errmsg"
    const val TIMEOUT_MILLIS = 15_000
}

/** One configured plugin action, stored by the automation app in its own settings. */
internal data class PluginAction(
    val method: String,
    val arg: String?,
    /** The automation app that configured it, as identified by Android when it opened the editor. */
    val host: String,
    /** The host's plugin key; proves the action was configured by an allowed host. */
    val key: String,
) {
    fun toBundleValues(): Map<String, String> = buildMap {
        put(KEY_VERSION, VERSION)
        put(KEY_METHOD, method)
        arg?.let { put(KEY_ARG, it) }
        put(KEY_HOST, host)
        put(KEY_KEY, key)
        // Tasker replaces variables such as %profile in the argument each time the action runs.
        put(TaskerExtensions.VARIABLE_REPLACE_KEYS, KEY_ARG)
    }

    companion object {
        private const val PREFIX = "com.aure.clustertune.plugin."
        const val KEY_VERSION = PREFIX + "VERSION"
        const val KEY_METHOD = PREFIX + "METHOD"
        const val KEY_ARG = PREFIX + "ARG"
        const val KEY_HOST = PREFIX + "HOST"
        const val KEY_KEY = PREFIX + "KEY"
        const val VERSION = "1"

        /** API methods offered as plugin actions, in the editor's order. */
        val METHODS = listOf(Method.APPLY_PROFILE, Method.SET_VALUES, Method.SET_APP_ASSIGNMENT, Method.CLEAR_APP_ASSIGNMENT, Method.GET_CURRENT)
        private val METHODS_WITHOUT_ARG = setOf(Method.GET_CURRENT)

        fun from(values: Map<String, Any?>): PluginAction? {
            if (values[KEY_VERSION] != VERSION) return null
            val method = (values[KEY_METHOD] as? String)?.takeIf { it in METHODS } ?: return null
            val host = values[KEY_HOST] as? String ?: return null
            val key = values[KEY_KEY] as? String ?: return null
            val arg = values[KEY_ARG] as? String
            if (method !in METHODS_WITHOUT_ARG && arg.isNullOrBlank()) return null
            return PluginAction(method, arg.takeUnless { method in METHODS_WITHOUT_ARG }, host, key)
        }

        fun needsArgument(method: String) = method !in METHODS_WITHOUT_ARG
    }
}

/** Variables returned to the automation app; Tasker requires lowercase (local) names. */
internal object PluginVariables {
    const val OK = "%ct_ok"
    const val CODE = "%ct_code"
    const val MESSAGE = "%ct_message"
    const val DATA = "%ct_data"

    fun from(response: ExternalApiResponse): Map<String, String> = buildMap {
        put(OK, response.ok.toString())
        put(CODE, response.code)
        put(MESSAGE, response.message.orEmpty())
        put(DATA, response.data.toString())
        if (!response.ok) put(TaskerExtensions.VARIABLE_ERROR_MESSAGE, response.message ?: response.code)
    }

    /** Tasker's relevant-variable entries: "%name\nLabel\nDescription". */
    val RELEVANT = arrayOf(
        "$OK\nSucceeded\ntrue if ClusterTune ran the action",
        "$CODE\nResult code\nok, or an error code such as access_denied or invalid_argument",
        "$MESSAGE\nMessage\nExplanation when the action failed",
        "$DATA\nData\nThe API reply data as JSON, e.g. current settings for Read current settings",
    )
}
