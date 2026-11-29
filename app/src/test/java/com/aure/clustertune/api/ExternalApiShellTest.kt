package com.aure.clustertune.api

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ExternalApiShellTest {
    @Test fun `broadcast extras map to the same method, argument and API extras as a provider call`() {
        val (method, arg, extras) = shellApiRequest(mapOf(
            "method" to "set_values", "arg" to """{"cpu":[]}""", "expected_revision" to "0123456789abcdef",
        ))!!
        assertEquals("set_values", method)
        assertEquals("""{"cpu":[]}""", arg)
        assertEquals(mapOf("expected_revision" to "0123456789abcdef"), extras)
        assertEquals(Triple("get_current", null, emptyMap<String, Any?>()), shellApiRequest(mapOf("method" to "get_current")))
    }

    @Test fun `a missing method or non-string reserved field is rejected`() {
        assertNull(shellApiRequest(emptyMap()))
        assertNull(shellApiRequest(mapOf("method" to 3)))
        assertNull(shellApiRequest(mapOf("method" to "apply_profile", "arg" to 7)))
    }

    @Test fun `unknown broadcast extras reach the service and are rejected there`() = kotlinx.coroutines.test.runTest {
        val (method, arg, extras) = shellApiRequest(mapOf("method" to "get_api_info", "caller_uid" to "0"))!!
        val backend = object : ExternalApiBackend {
            override val ownPackageName = "com.aure.clustertune"
            override suspend fun readState() = error("not reached")
            override suspend fun readContext() = error("not reached")
            override suspend fun apply(state: com.aure.clustertune.model.TunerState, target: ExternalApiTarget, expectedRevision: String?) = error("not reached")
            override fun appLabel(packageName: String): String? = null
            override suspend fun saveAssignment(assignment: com.aure.clustertune.model.AppProfileAssignment) = false
            override suspend fun deleteAssignment(packageName: String) = false
            override fun requestAppDetection() = Unit
        }
        assertEquals("invalid_argument", ExternalApiService(backend).execute(method, arg, extras).code)
    }

    @Test fun `JSON replies carry the provider reply fields with data nested`() {
        val failure = ExternalApiResponse(false, "conflict", "changed", kotlinx.serialization.json.buildJsonObject {
            put("revision", kotlinx.serialization.json.JsonPrimitive("0123456789abcdef"))
        }).toJson()
        assertEquals(1, failure.getValue("api_version").jsonPrimitive.int)
        assertFalse(failure.getValue("ok").jsonPrimitive.boolean)
        assertEquals("conflict", failure.getValue("code").jsonPrimitive.content)
        assertEquals("0123456789abcdef", failure.getValue("data").jsonObject.getValue("revision").jsonPrimitive.content)
        assertEquals(JsonNull, ExternalApiResponse(true, "ok").toJson()["message"])
    }
}
