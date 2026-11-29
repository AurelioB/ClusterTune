package com.aure.clustertune.plugin

import com.aure.clustertune.api.ExternalApiResponse
import com.aure.clustertune.api.contract.ClusterTuneApi.Method
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

class PluginProtocolTest {
    @Test fun `saved actions round-trip and ask Tasker to replace variables in the argument`() {
        val action = PluginAction(Method.APPLY_PROFILE, "%profile", "net.dinglisch.android.taskerm", "key")
        val values = action.toBundleValues()
        assertEquals(PluginAction.KEY_ARG, values[TaskerExtensions.VARIABLE_REPLACE_KEYS])
        assertEquals(action, PluginAction.from(values))
        // What Tasker passes back after replacing %profile.
        assertEquals("bundled_cq7790s_small", PluginAction.from(values + (PluginAction.KEY_ARG to "bundled_cq7790s_small"))!!.arg)
    }

    @Test fun `reading current settings needs no argument and ignores a stale one`() {
        val action = PluginAction(Method.GET_CURRENT, null, "a.host", "key")
        assertFalse(action.toBundleValues().containsKey(PluginAction.KEY_ARG))
        assertNull(PluginAction.from(action.toBundleValues() + (PluginAction.KEY_ARG to "leftover"))!!.arg)
    }

    @Test fun `incomplete, foreign or unsupported settings are rejected`() {
        val valid = PluginAction(Method.SET_VALUES, """{"cpu":[]}""", "a.host", "key").toBundleValues()
        listOf(
            valid - PluginAction.KEY_HOST,
            valid - PluginAction.KEY_KEY,
            valid - PluginAction.KEY_ARG,
            valid + (PluginAction.KEY_ARG to "  "),
            valid + (PluginAction.KEY_VERSION to "2"),
            valid + (PluginAction.KEY_METHOD to Method.LIST_PROFILES),
            valid + (PluginAction.KEY_METHOD to "reboot"),
            mapOf("com.other.plugin.KEY" to "x"),
        ).forEach { assertNull(it.toString(), PluginAction.from(it)) }
    }

    @Test fun `results become lowercase local variables, with errmsg on failure`() {
        val ok = PluginVariables.from(ExternalApiResponse(true, "ok", data = buildJsonObject { put("applied", JsonPrimitive(true)) }))
        assertEquals(mapOf("%ct_ok" to "true", "%ct_code" to "ok", "%ct_message" to "", "%ct_data" to """{"applied":true}"""), ok)
        val failed = PluginVariables.from(ExternalApiResponse(false, "access_denied", "Tasker is not allowed"))
        assertEquals("false", failed["%ct_ok"])
        assertEquals("Tasker is not allowed", failed[TaskerExtensions.VARIABLE_ERROR_MESSAGE])
        (ok.keys + failed.keys).forEach { assertEquals(it, it.lowercase(), it) }
    }

    @Test fun `declared variables use Tasker's name, label, description format`() {
        assertEquals(listOf("%ct_ok", "%ct_code", "%ct_message", "%ct_data"), PluginVariables.RELEVANT.map { it.substringBefore('\n') })
        PluginVariables.RELEVANT.forEach { assertEquals(it, 3, it.split('\n').size) }
    }

    @Test fun `completion intents may target the host or be implicit, never ClusterTune`() {
        val own = "com.aure.clustertune"
        assertTrue(isSafeCompletionTarget(own, "net.dinglisch.android.taskerm", null, false))
        assertTrue(isSafeCompletionTarget(own, null, "net.dinglisch.android.taskerm", false))
        assertTrue(isSafeCompletionTarget(own, null, null, false))
        assertFalse(isSafeCompletionTarget(own, own, null, false))
        assertFalse(isSafeCompletionTarget(own, "net.dinglisch.android.taskerm", own, false))
        assertFalse("a selector could redirect the intent", isSafeCompletionTarget(own, null, null, true))
    }
}
