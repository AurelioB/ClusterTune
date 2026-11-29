package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Production provider + Android Bundle serialization. Clock writes are intentionally excluded. */
@RunWith(AndroidJUnit4::class)
class ClusterTuneApiProviderTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    private val uri = Uri.parse(ClusterTuneApi.URI)

    private fun call(method: String, arg: String? = null, extras: Bundle? = null) = resolver.call(uri, method, arg, extras)!!
    private fun Bundle.data(): JsonObject = Json.parseToJsonElement(getString("data")!!).jsonObject

    @Test fun discoveryIsReachableAndVersioned() {
        val reply = call("get_api_info", extras = Bundle().apply { putInt("api_version", 1) })
        assertTrue(reply.getBoolean("ok"))
        assertEquals(1, reply.getInt("api_version"))
        val data = reply.data()
        assertEquals("kHz", data["cpu_frequency_unit"]!!.jsonPrimitive.content)
        assertEquals("Hz", data["gpu_frequency_unit"]!!.jsonPrimitive.content)
        assertTrue(data["methods"]!!.jsonArray.any { it.jsonPrimitive.content == "set_app_assignment" })
    }

    @Test fun versionsUnknownExtrasAndMethodsReturnStructuredErrors() {
        listOf(
            Bundle().apply { putInt("api_version", 2) } to "unsupported_version",
            Bundle().apply { putString("api_version", "1") } to "unsupported_version",
            Bundle().apply { putString("caller_uid", "0") } to "invalid_argument",
            Bundle().apply { putString("calling_package", "com.aure.clustertune") } to "invalid_argument",
            Bundle().apply { putString("expected_revision", "0123456789abcdef") } to "invalid_argument",
        ).forEach { (extras, code) ->
            val reply = call("get_api_info", extras = extras)
            assertFalse(reply.getBoolean("ok"))
            assertEquals(code, reply.getString("code"))
        }
        val reply = call("unknown")
        assertFalse(reply.getBoolean("ok"))
        assertEquals("unknown_method", reply.getString("code"))
    }

    @Test fun malformedMutationsAreRejectedWithoutAHost() {
        val reply = call("set_values", """{"gpu":{"min_hz":123}}""")
        assertFalse(reply.getBoolean("ok"))
        assertEquals("invalid_argument", reply.getString("code"))
        assertNotNull(reply.getString("message"))
        assertEquals("invalid_argument", call("set_app_assignment", """{"package":"bad package","profile_id":"x"}""").getString("code"))
    }

    @Test fun unavailableTuningExplainsWhy() {
        val reply = call("get_current")
        assumeTrue("Privileged tuning is available on this device", reply.getString("code") == "unavailable")
        val reason = reply.data()["reason"]!!.jsonPrimitive.content
        assertTrue(reason, reason in setOf("no_execution_method", "host_unavailable", "no_cpu_policies"))
    }

    @Test fun ordinaryProviderDataPathsAreNotExposed() {
        val attempts = listOf<Pair<String, () -> Unit>>(
            "query" to { resolver.query(uri, null, null, null, null) },
            "insert" to { resolver.insert(uri, ContentValues()) },
            "bulkInsert" to { resolver.bulkInsert(uri, emptyArray()) },
            "update" to { resolver.update(uri, ContentValues(), null, null) },
            "delete" to { resolver.delete(uri, null, null) },
            "applyBatch" to { resolver.applyBatch(ClusterTuneApi.AUTHORITY, arrayListOf(ContentProviderOperation.newDelete(uri).build())) },
            "openFile" to { resolver.openFileDescriptor(uri, "r") },
        )
        attempts.forEach { (name, attempt) ->
            try {
                attempt()
                fail("$name unexpectedly succeeded")
            } catch (_: UnsupportedOperationException) { }
        }
    }

    @Test fun assignmentChangesNotifyObserversAndRoundTrip() {
        val target = "com.android.settings"
        val listed = call("list_app_assignments")
        assumeTrue(listed.getBoolean("ok"))
        assumeTrue("Do not overwrite a real assignment", listed.data()["assignments"]!!.jsonArray
            .none { it.jsonObject["package"]!!.jsonPrimitive.content == target })
        val profile = call("list_profiles").data()["profiles"]!!.jsonArray.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content
        assumeTrue("No profile to assign", profile != null)

        val thread = HandlerThread("api-observer").apply { start() }
        val changed = CountDownLatch(1)
        val observer = object : ContentObserver(Handler(thread.looper)) {
            override fun onChange(selfChange: Boolean, changedUri: Uri?) {
                if (changedUri?.lastPathSegment == ClusterTuneApi.PATH_APP_ASSIGNMENTS) changed.countDown()
            }
        }
        resolver.registerContentObserver(uri, true, observer)
        try {
            val saved = call("set_app_assignment", """{"package":"$target","profile_id":"$profile"}""")
            assumeTrue("Settings is not visible to ClusterTune: ${saved.getString("message")}", saved.getString("code") != "invalid_argument")
            assertTrue(saved.getString("message"), saved.getBoolean("ok"))
            assertEquals(profile, saved.data()["assignment"]!!.jsonObject["profile"]!!.jsonObject["id"]!!.jsonPrimitive.content)
            assertTrue("No change notification", changed.await(5, TimeUnit.SECONDS))
            assertTrue(call("list_app_assignments").data()["assignments"]!!.jsonArray
                .any { it.jsonObject["package"]!!.jsonPrimitive.content == target })
        } finally {
            val cleared = call("clear_app_assignment", target)
            resolver.unregisterContentObserver(observer)
            thread.quitSafely()
            assertTrue(cleared.getBoolean("ok"))
        }
        assertFalse(call("clear_app_assignment", target).data()["removed"]!!.jsonPrimitive.content.toBoolean())
    }
}
