package com.aure.clustertune.api

import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Production provider + Android Bundle serialization. Clock writes are intentionally excluded. */
@RunWith(AndroidJUnit4::class)
class ClusterTuneApiProviderTest {
    private val resolver get() = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val uri = Uri.parse(ClusterTuneApiContract.URI)

    @Test fun discoveryIsReachableAndVersioned() {
        val reply = resolver.call(uri, "get_api_info", null, null)!!
        assertTrue(reply.getBoolean("ok"))
        assertEquals(1, reply.getInt("api_version"))
        val data = Json.parseToJsonElement(reply.getString("data")!!).jsonObject
        assertEquals("kHz", data["cpu_frequency_unit"]!!.jsonPrimitive.content)
        assertEquals("Hz", data["gpu_frequency_unit"]!!.jsonPrimitive.content)
    }

    @Test fun versionsUnknownExtrasAndMethodsReturnStructuredErrors() {
        listOf(
            Bundle().apply { putInt("api_version", 2) } to "unsupported_version",
            Bundle().apply { putString("api_version", "1") } to "unsupported_version",
            Bundle().apply { putString("caller_uid", "0") } to "invalid_argument",
            Bundle().apply { putString("calling_package", "com.aure.clustertune") } to "invalid_argument",
        ).forEach { (extras, code) ->
            val reply = resolver.call(uri, "get_api_info", null, extras)!!
            assertFalse(reply.getBoolean("ok"))
            assertEquals(code, reply.getString("code"))
        }
        val reply = resolver.call(uri, "unknown", null, null)!!
        assertFalse(reply.getBoolean("ok"))
        assertEquals("unknown_method", reply.getString("code"))
    }

    @Test fun malformedMutationsAreRejectedWithoutAHost() {
        val reply = resolver.call(uri, "set_values", """{"gpu":{"min_hz":123}}""", null)!!
        assertFalse(reply.getBoolean("ok"))
        assertEquals("invalid_argument", reply.getString("code"))
        assertNotNull(reply.getString("message"))
    }

    @Test fun ordinaryProviderDataPathsAreNotExposed() {
        try {
            resolver.query(uri, null, null, null, null)
            fail("Query unexpectedly succeeded")
        } catch (_: UnsupportedOperationException) { }
        try {
            resolver.bulkInsert(uri, emptyArray())
            fail("Empty bulk insert unexpectedly succeeded")
        } catch (_: UnsupportedOperationException) { }
    }
}
