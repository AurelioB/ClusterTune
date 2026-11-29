package com.aure.clustertune.plugin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aure.clustertune.api.AccessDecision
import com.aure.clustertune.api.AppAccessStore
import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.api.contract.ClusterTuneApi.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The production plugin receiver, with this app standing in as the host so its completion intent can be observed. */
@RunWith(AndroidJUnit4::class)
class PluginFireReceiverTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = AppAccessStore(context)
    private val host get() = context.packageName
    private val thread = HandlerThread("plugin-test").apply { start() }

    @After fun cleanUp() {
        runBlocking { store.remove(host) }
        thread.quitSafely()
    }

    private fun allowedKey(): String = runBlocking {
        store.decide(host, "Instrumentation host", AccessDecision.ALLOWED)
        store.pluginKey(host)!!
    }

    /**
     * Fires like a Locale host and returns the completion intent's result code and variables, or null
     * if none arrived. The completion is implicit because ClusterTune refuses completions addressed to itself.
     */
    private fun fire(values: Map<String, String>, addressedToClusterTune: Boolean = false, waitSeconds: Long = 15): Pair<Int, Bundle>? {
        val action = "${context.packageName}.TEST_PLUGIN_DONE"
        val done = CountDownLatch(1)
        var code = Int.MIN_VALUE
        var variables: Bundle? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                code = intent.getIntExtra(TaskerExtensions.RESULT_CODE, Int.MIN_VALUE)
                variables = intent.getBundleExtra(TaskerExtensions.VARIABLES)
                done.countDown()
            }
        }
        // Stands in for another app's receiver; Android delivers implicit broadcasts only to exported receivers.
        context.registerReceiver(receiver, IntentFilter(action), null, Handler(thread.looper), Context.RECEIVER_EXPORTED)
        try {
            val completion = Intent(action).apply { if (addressedToClusterTune) setPackage(context.packageName) }
            context.sendBroadcast(Intent(LocalePlugin.ACTION_FIRE_SETTING)
                .setClass(context, PluginFireReceiver::class.java)
                .putExtra(LocalePlugin.EXTRA_BUNDLE, Bundle().apply { values.forEach(::putString) })
                .putExtra(TaskerExtensions.COMPLETION_INTENT, completion.toUri(Intent.URI_INTENT_SCHEME)))
            if (!done.await(waitSeconds, TimeUnit.SECONDS)) return null
        } finally {
            context.unregisterReceiver(receiver)
        }
        return code to variables!!
    }

    @Test fun completionIntentsAddressedToClusterTuneAreNotDelivered() {
        val values = PluginAction(Method.GET_CURRENT, null, host, allowedKey()).toBundleValues()
        assertNull(fire(values, addressedToClusterTune = true, waitSeconds = 5))
    }

    @Test fun anAllowedHostsActionRunsAndReturnsTaskerVariables() {
        val (code, variables) = fire(PluginAction(Method.GET_CURRENT, null, host, allowedKey()).toBundleValues())!!
        val apiCode = variables.getString(PluginVariables.CODE)
        // The emulator has no privileged host, so get_current is reached but reports unavailable.
        assertTrue(apiCode, apiCode in setOf(ClusterTuneApi.ErrorCode.OK, ClusterTuneApi.ErrorCode.UNAVAILABLE))
        assertEquals(if (apiCode == "ok") TaskerExtensions.RESULT_CODE_OK else TaskerExtensions.RESULT_CODE_FAILED, code)
        assertNotNull(variables.getString(PluginVariables.DATA))
        assertNotNull("last use is recorded", runBlocking { store.current().single { it.packageName == host }.lastUsedAtMillis })
    }

    @Test fun wrongKeysDeniedHostsAndForgottenHostsAreRefused() {
        val key = allowedKey()
        val forged = fire(PluginAction(Method.GET_CURRENT, null, host, "forged").toBundleValues())!!
        assertEquals(TaskerExtensions.RESULT_CODE_FAILED, forged.first)
        assertEquals(ClusterTuneApi.ErrorCode.ACCESS_DENIED, forged.second.getString(PluginVariables.CODE))
        assertNotNull(forged.second.getString(TaskerExtensions.VARIABLE_ERROR_MESSAGE))

        runBlocking { store.decide(host, "Instrumentation host", AccessDecision.DENIED) }
        assertEquals(ClusterTuneApi.ErrorCode.ACCESS_DENIED,
            fire(PluginAction(Method.GET_CURRENT, null, host, key).toBundleValues())!!.second.getString(PluginVariables.CODE))

        runBlocking { store.remove(host) }
        assertEquals("a forgotten host's old actions stop working", ClusterTuneApi.ErrorCode.ACCESS_DENIED,
            fire(PluginAction(Method.GET_CURRENT, null, host, key).toBundleValues())!!.second.getString(PluginVariables.CODE))
    }

    @Test fun incompleteSettingsAreReportedInsteadOfIgnored() {
        val (code, variables) = fire(mapOf(PluginAction.KEY_VERSION to PluginAction.VERSION, PluginAction.KEY_METHOD to Method.APPLY_PROFILE))!!
        assertEquals(TaskerExtensions.RESULT_CODE_FAILED, code)
        assertEquals(ClusterTuneApi.ErrorCode.INVALID_ARGUMENT, variables.getString(PluginVariables.CODE))
    }
}
