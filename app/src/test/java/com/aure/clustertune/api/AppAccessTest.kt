package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AppAccessTest {
    private val own = 10_100
    private fun entry(pkg: String, decision: AccessDecision, key: String? = null) =
        AppAccessEntry(pkg, pkg.substringAfterLast('.'), decision, decidedAtMillis = 1, pluginKey = key)

    @After fun clear() = AppAccessRequests.clear()

    @Test fun `only ClusterTune and root are trusted without asking`() {
        listOf(own, ROOT_UID).forEach { uid ->
            assertEquals("UID $uid", CallerAccess.Trusted, decideAccess(uid, own, emptyList(), emptyList()))
        }
    }

    @Test fun `ADB is asked about once, as one identity, whatever packages Android reports`() {
        assertEquals(CallerAccess.Unknown(ADB_PACKAGE), decideAccess(SHELL_UID, own, emptyList(), emptyList()))
        assertEquals(CallerAccess.Unknown(ADB_PACKAGE), decideAccess(SHELL_UID, own, listOf("a.other"), emptyList()))
        val allowed = entry(ADB_PACKAGE, AccessDecision.ALLOWED)
        assertEquals(CallerAccess.Allowed(allowed), decideAccess(SHELL_UID, own, emptyList(), listOf(allowed)))
        val denied = entry(ADB_PACKAGE, AccessDecision.DENIED)
        assertEquals(CallerAccess.Denied(denied), decideAccess(SHELL_UID, own, emptyList(), listOf(denied)))
        assertEquals("allowing ADB does not allow an app", CallerAccess.Unknown("a.new"),
            decideAccess(10_400, own, listOf("a.new"), listOf(allowed)))
    }

    @Test fun `other apps are allowed, denied or asked about by their package`() {
        val entries = listOf(entry("a.tasker", AccessDecision.ALLOWED), entry("a.spam", AccessDecision.DENIED))
        assertEquals(CallerAccess.Allowed(entries[0]), decideAccess(10_200, own, listOf("a.tasker"), entries))
        assertEquals(CallerAccess.Denied(entries[1]), decideAccess(10_201, own, listOf("a.spam"), entries))
        assertEquals(CallerAccess.Unknown("a.new"), decideAccess(10_202, own, listOf("a.new"), entries))
        assertEquals(CallerAccess.Unidentified, decideAccess(10_203, own, emptyList(), entries))
        // The system UID and other app UIDs get no implicit trust.
        assertEquals(CallerAccess.Unknown("android"), decideAccess(1000, own, listOf("android"), entries))
    }

    @Test fun `apps sharing a UID are allowed if any is allowed and asked about by a stable package`() {
        val entries = listOf(entry("b.shared", AccessDecision.DENIED), entry("c.shared", AccessDecision.ALLOWED))
        assertEquals(CallerAccess.Allowed(entries[1]), decideAccess(10_300, own, listOf("b.shared", "c.shared"), entries))
        assertEquals(CallerAccess.Unknown("a.first"), decideAccess(10_300, own, listOf("z.last", "a.first"), emptyList()))
    }

    @Test fun `switching a decision keeps last use and the plugin key, removing forgets both`() {
        val start = emptyList<AppAccessEntry>()
            .withDecision("a.tasker", "Tasker", AccessDecision.ALLOWED, nowMillis = 1)
            .withPluginKey("a.tasker", "key")
            .withLastUse("a.tasker", 5)
            .withDecision("a.macro", "MacroDroid", AccessDecision.DENIED, nowMillis = 2)
        assertEquals(listOf("MacroDroid", "Tasker"), start.map { it.label })
        val denied = start.withDecision("a.tasker", "Tasker", AccessDecision.DENIED, nowMillis = 9)
        val tasker = denied.single { it.packageName == "a.tasker" }
        assertEquals(AccessDecision.DENIED, tasker.decision)
        assertEquals(5L, tasker.lastUsedAtMillis)
        assertEquals("key", tasker.pluginKey)
        assertNull(denied.without("a.tasker").firstOrNull { it.packageName == "a.tasker" })
    }

    @Test fun `plugin keys work only for allowed apps with the exact key`() {
        assertTrue(entry("a.tasker", AccessDecision.ALLOWED, "secret").acceptsPluginKey("secret"))
        assertFalse(entry("a.tasker", AccessDecision.ALLOWED, "secret").acceptsPluginKey("Secret"))
        assertFalse(entry("a.tasker", AccessDecision.ALLOWED, "secret").acceptsPluginKey(null))
        assertFalse("denying an app stops its actions", entry("a.tasker", AccessDecision.DENIED, "secret").acceptsPluginKey("secret"))
        assertFalse(entry("a.tasker", AccessDecision.ALLOWED, null).acceptsPluginKey("secret"))
        assertFalse((null as AppAccessEntry?).acceptsPluginKey("secret"))
        assertEquals(43, PluginKeys.generate().length)
        assertNotEquals(PluginKeys.generate(), PluginKeys.generate())
    }

    @Test fun `one open request per app, finished requests wake the waiter, and requests expire`() = runTest {
        var next = 0
        val ids = { "id${next++}" }
        val first = AppAccessRequests.start("a.tasker", "Tasker", nowMillis = 0, newId = ids)
        val again = AppAccessRequests.start("a.tasker", "Tasker", nowMillis = 1, newId = ids)
        assertTrue(first.isNew)
        assertFalse(again.isNew)
        assertEquals(first.request, again.request)
        assertEquals(first.request, AppAccessRequests.finish(first.request.id, AccessDecision.ALLOWED))
        assertEquals(AccessDecision.ALLOWED, first.result.await())
        assertNull("finishing twice is a no-op", AppAccessRequests.finish(first.request.id, AccessDecision.DENIED))

        val expiring = AppAccessRequests.start("a.macro", "MacroDroid", nowMillis = 0, newId = ids)
        assertNull(AppAccessRequests.get(expiring.request.id, nowMillis = AppAccessRequests.TIMEOUT_MILLIS))
        assertNull("expiry wakes the waiter with no decision", expiring.result.await())
    }

    @Test fun `open requests are capped and evicted requests wake their waiters`() {
        val started = (0 until 12).map { AppAccessRequests.start("app.n$it", "App $it", nowMillis = 0, newId = { "id$it" }) }
        assertTrue(started.first().result.isCompleted)
        assertEquals(8, started.count { AppAccessRequests.get(it.request.id, nowMillis = 1) != null })
    }

    private suspend fun authorize(access: CallerAccess, prompts: MutableList<AppAccessRequest> = mutableListOf(), timeout: Long = 60_000) =
        authorizeCaller(access, "adb shell", labelFor = { "Label of $it" }, showPrompt = { prompts += it },
            recordUse = {}, nowMillis = 0, timeoutMillis = timeout)

    @Test fun `trusted, allowed and denied callers are answered without a prompt`() = runTest {
        val prompts = mutableListOf<AppAccessRequest>()
        assertEquals(AccessOutcome.Granted("adb shell"), authorize(CallerAccess.Trusted, prompts))
        assertEquals(AccessOutcome.Granted("tasker"), authorize(CallerAccess.Allowed(entry("a.tasker", AccessDecision.ALLOWED)), prompts))
        val denied = authorize(CallerAccess.Denied(entry("a.spam", AccessDecision.DENIED)), prompts) as AccessOutcome.Refused
        assertEquals(ClusterTuneApi.ErrorCode.ACCESS_DENIED, denied.response.code)
        assertEquals(ClusterTuneApi.ErrorCode.ACCESS_DENIED,
            (authorize(CallerAccess.Unidentified, prompts) as AccessOutcome.Refused).response.code)
        assertTrue(prompts.isEmpty())
    }

    @Test fun `an unknown app's first call prompts once and waits for the answer`() = runTest {
        val prompts = mutableListOf<AppAccessRequest>()
        val first = async { authorize(CallerAccess.Unknown("a.new"), prompts) }
        while (prompts.isEmpty()) yield()
        val concurrent = authorize(CallerAccess.Unknown("a.new"), prompts) as AccessOutcome.Refused
        assertEquals("a second call does not wait or prompt again", ClusterTuneApi.ErrorCode.ACCESS_PENDING, concurrent.response.code)
        assertEquals(1, prompts.size)
        assertEquals("Label of a.new", prompts.single().label)
        AppAccessRequests.finish(prompts.single().id, AccessDecision.ALLOWED)
        assertEquals(AccessOutcome.Granted("Label of a.new"), first.await())
    }

    @Test fun `a denied or unanswered prompt refuses the waiting call`() = runTest {
        val prompts = mutableListOf<AppAccessRequest>()
        val denied = async { authorize(CallerAccess.Unknown("a.no"), prompts) }
        while (prompts.isEmpty()) yield()
        AppAccessRequests.finish(prompts.single().id, AccessDecision.DENIED)
        assertEquals(ClusterTuneApi.ErrorCode.ACCESS_DENIED, (denied.await() as AccessOutcome.Refused).response.code)

        val unanswered = authorize(CallerAccess.Unknown("a.slow"), timeout = 10) as AccessOutcome.Refused
        assertEquals(ClusterTuneApi.ErrorCode.ACCESS_PENDING, unanswered.response.code)
    }
}
