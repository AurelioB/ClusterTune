package com.aure.clustertune.api

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.api.contract.ClusterTuneApi.Automation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The production automation receiver. The registered client is this app itself, so result broadcasts can be observed. */
@RunWith(AndroidJUnit4::class)
class AutomationReceiverTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = AutomationClientStore(context)
    private val thread = HandlerThread("automation-test").apply { start() }

    @After fun cleanUp() {
        runBlocking { store.revoke(context.packageName) }
        thread.quitSafely()
    }

    private fun send(action: String, extras: Map<String, String>): Pair<Int, JsonObject> {
        val done = CountDownLatch(1)
        var code = 0
        var data: String? = null
        val intent = Intent(action).setClassName(context, Automation.RECEIVER_CLASS)
        extras.forEach { (key, value) -> intent.putExtra(key, value) }
        context.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                code = resultCode
                data = resultData
                done.countDown()
            }
        }, Handler(thread.looper), 0, null, null)
        assertTrue("No result from the receiver", done.await(10, TimeUnit.SECONDS))
        return code to Json.parseToJsonElement(data!!).jsonObject
    }

    private fun JsonObject.code() = getValue("code").jsonPrimitive.content

    @Test fun unknownOrMissingTokensAreRejectedWithoutRunningTheCall() {
        val (code, reply) = send(Automation.ACTION_CALL, mapOf(
            Automation.EXTRA_TOKEN to AutomationTokens.generate(),
            Automation.EXTRA_METHOD to ClusterTuneApi.Method.GET_API_INFO,
        ))
        assertNotEquals(Activity.RESULT_OK, code)
        assertEquals(ClusterTuneApi.ErrorCode.UNAUTHORIZED, reply.code())
        assertEquals(ClusterTuneApi.ErrorCode.INVALID_ARGUMENT,
            send(Automation.ACTION_CALL, mapOf(Automation.EXTRA_METHOD to ClusterTuneApi.Method.GET_API_INFO)).second.code())
    }

    @Test fun registeredTokenRunsTheCallAndOnlyItsPackageGetsTheResult() {
        val token = runBlocking { store.register(context.packageName, "Instrumentation") }
        val result = CountDownLatch(1)
        var received: Intent? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                received = intent
                result.countDown()
            }
        }
        context.registerReceiver(receiver, IntentFilter(Automation.ACTION_RESULT), null, Handler(thread.looper), Context.RECEIVER_NOT_EXPORTED)
        try {
            val (code, reply) = send(Automation.ACTION_CALL, mapOf(
                Automation.EXTRA_TOKEN to token,
                Automation.EXTRA_METHOD to ClusterTuneApi.Method.GET_API_INFO,
                Automation.EXTRA_REQUEST_ID to "request-1",
            ))
            assertEquals(Activity.RESULT_OK, code)
            assertEquals(ClusterTuneApi.ErrorCode.OK, reply.code())
            assertTrue("No result broadcast", result.await(10, TimeUnit.SECONDS))
            val intent = received!!
            assertEquals(context.packageName, intent.`package`)
            assertEquals("request-1", intent.getStringExtra(Automation.EXTRA_REQUEST_ID))
            assertEquals(ClusterTuneApi.Method.GET_API_INFO, intent.getStringExtra(Automation.EXTRA_METHOD))
            assertTrue(intent.getBooleanExtra(Automation.EXTRA_OK, false))
            val data = Json.parseToJsonElement(intent.getStringExtra(Automation.EXTRA_DATA)!!).jsonObject
            assertEquals("kHz", data.getValue("cpu_frequency_unit").jsonPrimitive.content)
            assertNotNull("last use is recorded", runBlocking { store.authenticate(token) }?.lastUsedAtMillis)
        } finally {
            context.unregisterReceiver(receiver)
        }
        runBlocking { store.revoke(context.packageName) }
        assertEquals("revoked tokens stop working", ClusterTuneApi.ErrorCode.UNAUTHORIZED, send(Automation.ACTION_CALL, mapOf(
            Automation.EXTRA_TOKEN to token, Automation.EXTRA_METHOD to ClusterTuneApi.Method.GET_API_INFO,
        )).second.code())
    }

    @Test fun registrationRequiresAnInstalledPackageOtherThanClusterTune() {
        listOf(
            emptyMap(),
            mapOf(Automation.EXTRA_PACKAGE to context.packageName),
            mapOf(Automation.EXTRA_PACKAGE to "com.example.not.installed"),
        ).forEach { extras ->
            assertEquals(extras.toString(), ClusterTuneApi.ErrorCode.INVALID_ARGUMENT, send(Automation.ACTION_REGISTER, extras).second.code())
        }
    }
}
