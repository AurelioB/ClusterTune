package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi.Automation
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AutomationAccessTest {
    @After fun clearRequests() = AutomationAuthorizationRequests.clear()

    @Test fun `tokens are random, paste-friendly and only their hash is compared`() {
        val tokens = (1..50).map { AutomationTokens.generate() }
        assertEquals(50, tokens.toSet().size)
        tokens.forEach { assertTrue(it, AutomationTokens.isWellFormed(it)) }
        val token = tokens.first()
        val hash = AutomationTokens.hash(token)
        assertTrue(Regex("[0-9a-f]{64}").matches(hash))
        assertFalse(hash.contains(token))
        assertTrue(AutomationTokens.matches(token, hash))
        assertFalse(AutomationTokens.matches(tokens[1], hash))
        listOf("", "short", token + "x", token.dropLast(1) + "!", " $token").forEach {
            assertFalse(it, AutomationTokens.isWellFormed(it))
        }
    }

    private fun client(pkg: String, label: String, token: String, lastUsed: Long? = null) =
        AutomationClient(pkg, label, AutomationTokens.hash(token), registeredAtMillis = 1, lastUsedAtMillis = lastUsed)

    @Test fun `registering again replaces the old token and clients stay sorted by label`() {
        val oldToken = AutomationTokens.generate()
        val newToken = AutomationTokens.generate()
        val macroToken = AutomationTokens.generate()
        val clients = emptyList<AutomationClient>()
            .withRegistration(client("net.dinglisch.android.taskerm", "Tasker", oldToken))
            .withRegistration(client("com.arlosoft.macrodroid", "MacroDroid", macroToken))
            .withRegistration(client("net.dinglisch.android.taskerm", "Tasker", newToken))
        assertEquals(listOf("MacroDroid", "Tasker"), clients.map { it.label })
        assertNull("replaced token must stop working", clients.findByToken(oldToken))
        assertEquals("net.dinglisch.android.taskerm", clients.findByToken(newToken)?.packageName)
        assertEquals("com.arlosoft.macrodroid", clients.findByToken(macroToken)?.packageName)
        assertNull(clients.findByToken("not a token"))
    }

    @Test fun `revoking removes only that app and last use is recorded per app`() {
        val tasker = AutomationTokens.generate()
        val macro = AutomationTokens.generate()
        val clients = listOf(client("a.tasker", "Tasker", tasker), client("a.macro", "MacroDroid", macro))
        val used = clients.withLastUse("a.macro", 42)
        assertEquals(listOf(null, 42L), used.map { it.lastUsedAtMillis })
        val revoked = used.withoutPackage("a.tasker")
        assertNull(revoked.findByToken(tasker))
        assertNotNull(revoked.findByToken(macro))
    }

    @Test fun `pending requests are deduplicated per package and expire`() {
        var next = 0
        val ids = { "id${next++}" }
        val first = AutomationAuthorizationRequests.create("a.tasker", "Tasker", nowMillis = 0, newId = ids)
        val repeat = AutomationAuthorizationRequests.create("a.tasker", "Tasker", nowMillis = 1_000, newId = ids)
        assertSame(first, repeat)
        val other = AutomationAuthorizationRequests.create("a.macro", "MacroDroid", nowMillis = 1_000, newId = ids)
        assertNotEquals(first.id, other.id)
        assertEquals(first, AutomationAuthorizationRequests.get(first.id, nowMillis = 60_000))
        assertNull(AutomationAuthorizationRequests.get(first.id, nowMillis = AutomationAuthorizationRequests.TIMEOUT_MILLIS))
        val renewed = AutomationAuthorizationRequests.create("a.tasker", "Tasker", nowMillis = AutomationAuthorizationRequests.TIMEOUT_MILLIS, newId = ids)
        assertNotEquals("an expired request is replaced, not reused", first.id, renewed.id)
        assertEquals(renewed, AutomationAuthorizationRequests.remove(renewed.id))
        assertNull(AutomationAuthorizationRequests.remove(renewed.id))
    }

    @Test fun `pending requests are capped so a flood cannot grow memory`() {
        repeat(20) { index -> AutomationAuthorizationRequests.create("app.number$index", "App $index", nowMillis = 0, newId = { "id$index" }) }
        assertNull(AutomationAuthorizationRequests.get("id0", nowMillis = 1))
        assertNotNull(AutomationAuthorizationRequests.get("id19", nowMillis = 1))
        assertEquals(8, (0 until 20).count { AutomationAuthorizationRequests.get("id$it", nowMillis = 1) != null })
    }

    @Test fun `call extras map to the provider method, argument and revision`() {
        val token = AutomationTokens.generate()
        val call = automationCall(mapOf(
            Automation.EXTRA_TOKEN to " $token ",
            Automation.EXTRA_METHOD to "set_values",
            Automation.EXTRA_ARG to """{"cpu":[]}""",
            Automation.EXTRA_EXPECTED_REVISION to "0123456789abcdef",
            Automation.EXTRA_REQUEST_ID to 7,
            "%tasker_variable" to "ignored",
        ))!!
        assertEquals(token, call.token)
        assertEquals("set_values", call.method)
        assertEquals("""{"cpu":[]}""", call.arg)
        assertEquals(mapOf("expected_revision" to "0123456789abcdef"), call.apiExtras)
        assertEquals("7", call.requestId)
        assertEquals(emptyMap<String, Any?>(),
            automationCall(mapOf(Automation.EXTRA_TOKEN to token, Automation.EXTRA_METHOD to "get_current"))!!.apiExtras)
        assertEquals(128, automationCall(mapOf(Automation.EXTRA_TOKEN to token, Automation.EXTRA_METHOD to "get_current",
            Automation.EXTRA_REQUEST_ID to "x".repeat(500)))!!.requestId!!.length)
    }

    @Test fun `calls without a token or method, or with wrongly typed fields, are rejected`() {
        val token = AutomationTokens.generate()
        listOf(
            mapOf(Automation.EXTRA_METHOD to "get_current"),
            mapOf(Automation.EXTRA_TOKEN to token),
            mapOf(Automation.EXTRA_TOKEN to token, Automation.EXTRA_METHOD to 3),
            mapOf(Automation.EXTRA_TOKEN to token, Automation.EXTRA_METHOD to "set_values", Automation.EXTRA_ARG to 5),
            mapOf(Automation.EXTRA_TOKEN to token, Automation.EXTRA_METHOD to "set_values", Automation.EXTRA_EXPECTED_REVISION to 5),
        ).forEach { assertNull(it.toString(), automationCall(it)) }
    }

    @Test fun `registration names a real package that is not ClusterTune`() {
        val own = "com.aure.clustertune"
        assertEquals("net.dinglisch.android.taskerm",
            automationRegistrationPackage(mapOf(Automation.EXTRA_PACKAGE to " net.dinglisch.android.taskerm "), own))
        listOf<Map<String, Any?>>(emptyMap(), mapOf(Automation.EXTRA_PACKAGE to own), mapOf(Automation.EXTRA_PACKAGE to "not a package"),
            mapOf(Automation.EXTRA_PACKAGE to 12)).forEach { assertNull(it.toString(), automationRegistrationPackage(it, own)) }
    }
}
