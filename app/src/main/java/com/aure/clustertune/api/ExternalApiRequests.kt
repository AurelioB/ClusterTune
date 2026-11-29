package com.aure.clustertune.api

import android.content.Context
import com.aure.clustertune.AppContainer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One process-wide serialized executor and dependency graph for every API entry point. */
internal object ExternalApiRequests {
    private val mutex = Mutex()
    @Volatile private var container: AppContainer? = null

    private fun container(context: Context): AppContainer =
        container ?: synchronized(this) { container ?: AppContainer(context.applicationContext).also { container = it } }

    suspend fun execute(context: Context, callerLabel: String, method: String, arg: String?, extras: Map<String, Any?>): ExternalApiResponse =
        mutex.withLock {
            val backend = PerformanceExternalApiBackend(container(context), context.applicationContext, callerLabel)
            ExternalApiService(backend).execute(method, arg, extras)
        }
}

/**
 * Splits `am broadcast` string/int extras into the method, its argument and the API extras.
 * Returns null when the method is missing or a reserved field has the wrong type.
 */
internal fun shellApiRequest(intentExtras: Map<String, Any?>): Triple<String, String?, Map<String, Any?>>? {
    val method = intentExtras[ClusterTuneApiContract.SHELL_EXTRA_METHOD] as? String ?: return null
    val arg = intentExtras[ClusterTuneApiContract.SHELL_EXTRA_ARG]
    if (arg != null && arg !is String) return null
    val extras = intentExtras - ClusterTuneApiContract.SHELL_EXTRA_METHOD - ClusterTuneApiContract.SHELL_EXTRA_ARG
    return Triple(method, arg as String?, extras)
}

/** The same reply as the provider's Bundle, as one JSON object with `data` nested. */
internal fun ExternalApiResponse.toJson(): JsonObject = buildJsonObject {
    put(ClusterTuneApiContract.EXTRA_API_VERSION, ClusterTuneApiContract.VERSION)
    put(ClusterTuneApiContract.RESULT_OK, ok)
    put(ClusterTuneApiContract.RESULT_CODE, code)
    put(ClusterTuneApiContract.RESULT_MESSAGE, message?.take(1000)?.let(::JsonPrimitive) ?: JsonNull)
    put(ClusterTuneApiContract.RESULT_DATA, data)
}
