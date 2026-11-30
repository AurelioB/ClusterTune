package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi.Extra
import com.aure.clustertune.api.contract.ClusterTuneApi.Method
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A whole request in one JSON object, accepted through the `request` method. */
internal data class RequestObject(val method: String, val arg: String?, val extras: Map<String, Any?>)

private val REQUEST_FIELDS = setOf("method", "arg", Extra.IF_REVISION, Extra.API_VERSION)
private val OBJECT_ARG_METHODS = setOf(Method.TUNING_SET, Method.APP_SET)

/**
 * Parses `{"method": "...", "arg": "..." | {...}, "if_revision": "...", "api_version": 1}`. `arg`
 * may be a JSON object for `tuning.set` and `app.set`. Extras belong inside the object; only
 * `api_version` may also be passed the usual way. Throws [IllegalArgumentException] with a message.
 */
internal fun parseRequestObject(json: String?, outerExtras: Map<String, Any?>): RequestObject {
    require(outerExtras.keys.all { it == Extra.API_VERSION }) { "Put if_revision inside the request object" }
    require(!json.isNullOrBlank()) { "request needs a JSON object, for example {\"method\": \"profile.apply\", \"arg\": \"medium\"}" }
    require(json.length <= ClusterTuneApiContract.MAX_REQUEST_CHARS) { "Request is too large" }
    val root = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: throw IllegalArgumentException("request must be a JSON object")
    val unknown = root.keys - REQUEST_FIELDS
    require(unknown.isEmpty()) { "Unknown request fields: ${unknown.joinToString()}. Fields: ${REQUEST_FIELDS.joinToString()}" }
    val method = (root["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw IllegalArgumentException("request needs a \"method\" string")
    require(method != Method.REQUEST) { "A request cannot contain another request" }
    val arg = when (val value = root["arg"]) {
        null, JsonNull -> null
        is JsonPrimitive -> value.takeIf { it.isString }?.content ?: throw IllegalArgumentException("arg must be a string or a JSON object")
        is JsonObject -> {
            require(ClusterTuneApiContract.canonicalMethod(method) in OBJECT_ARG_METHODS) { "A JSON object arg is only accepted by tuning.set and app.set" }
            value.toString()
        }
        else -> throw IllegalArgumentException("arg must be a string or a JSON object")
    }
    val extras = buildMap {
        outerExtras[Extra.API_VERSION]?.let { put(Extra.API_VERSION, it) }
        // A non-integer version is passed on as is, so it fails exactly like the extra would.
        root[Extra.API_VERSION]?.let { value -> put(Extra.API_VERSION, (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: value.toString()) }
        root[Extra.IF_REVISION]?.let { value ->
            put(Extra.IF_REVISION, (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("if_revision must be a string"))
        }
    }
    return RequestObject(method, arg, extras)
}
