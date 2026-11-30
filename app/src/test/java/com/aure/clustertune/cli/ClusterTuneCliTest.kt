package com.aure.clustertune.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class ClusterTuneCliTest {
    private class Recording(private val reply: String) : CliTransport {
        val calls = mutableListOf<Triple<String, String?, String?>>()
        override fun call(method: String, arg: String?, expectedRevision: String?): JsonObject {
            calls += Triple(method, arg, expectedRevision)
            return Json.parseToJsonElement(reply) as JsonObject
        }
    }

    private data class Run(val status: Int, val out: String, val err: String)

    private fun run(vararg args: String, reply: String = """{"ok":true,"code":"ok","data":{}}""", transport: CliTransport = Recording(reply)): Run {
        val out = StringBuilder()
        val err = StringBuilder()
        return Run(runCli(args.toList(), transport, out, err), out.toString(), err.toString())
    }

    @Test fun `commands map to API methods with arguments joined as typed`() {
        val cases = mapOf(
            listOf("profile", "Large", "Underclock") to Triple("apply_profile", "Large Underclock", null),
            listOf("set", "cpu6.max=2.4GHz", "gpu.max=600", "--if-revision", "0123456789abcdef") to
                Triple("set_values", "cpu6.max=2.4GHz gpu.max=600", "0123456789abcdef"),
            listOf("assign", "com.example.game", "medium") to Triple("set_app_assignment", "com.example.game medium", null),
            listOf("unassign", "com.example.game") to Triple("clear_app_assignment", "com.example.game", null),
            listOf("caps") to Triple("get_capabilities", null, null),
            listOf("--json", "current") to Triple("get_current", null, null),
        )
        cases.forEach { (args, expected) ->
            val transport = Recording("""{"ok":true,"code":"ok","data":{}}""")
            assertEquals(args.toString(), 0, run(*args.toTypedArray(), transport = transport).status)
            assertEquals(args.toString(), listOf(expected), transport.calls)
        }
    }

    @Test fun `usage errors never reach ClusterTune and exit 2`() {
        listOf(listOf("profile"), listOf("frobnicate"), listOf("current", "extra"), listOf("unassign", "a", "b"),
            listOf("assign", "com.example.game"), listOf("current", "--if-revision", "abc"), listOf("set", "--bogus", "x"),
            listOf("profile", "x", "--if-revision")).forEach { args ->
            val transport = Recording("{}")
            val result = run(*args.toTypedArray(), transport = transport)
            assertEquals(args.toString(), CliExit.USAGE, result.status)
            assertTrue(args.toString(), transport.calls.isEmpty())
            assertTrue(result.err.startsWith("clustertune: "))
        }
        assertEquals(CliExit.OK, run().status)
        assertTrue(run("help").out.contains("Usage: clustertune"))
    }

    @Test fun `API errors print code and message to stderr with distinct exit codes for access`() {
        val denied = run("current", reply = """{"ok":false,"code":"access_denied","message":"ADB shell is not allowed"}""")
        assertEquals(CliExit.ACCESS, denied.status)
        assertEquals("clustertune: access_denied: ADB shell is not allowed\n", denied.err)
        assertEquals(CliExit.ACCESS, run("current", reply = """{"ok":false,"code":"access_pending","message":"m"}""").status)
        assertEquals(CliExit.API_ERROR, run("profile", "x", reply = """{"ok":false,"code":"profile_not_found","message":"m"}""").status)
        val unreachable = run("current", transport = { _, _, _ -> throw CliUnreachable("ClusterTune did not answer") })
        assertEquals(CliExit.UNREACHABLE, unreachable.status)
    }

    @Test fun `--json prints the raw reply and keeps the exit status`() {
        val reply = """{"ok":false,"code":"unavailable","message":"m","data":{"reason":"no_execution_method"}}"""
        val result = run("--json", "current", reply = reply)
        assertEquals(CliExit.API_ERROR, result.status)
        assertEquals(Json.parseToJsonElement(reply), Json.parseToJsonElement(result.out))
    }

    @Test fun `current shows live ranges in MHz, the saved profile, owner and automation`() {
        val reply = """{"ok":true,"code":"ok","data":{
            "profile":{"id":"m","name":"Medium Underclock"},
            "cpu":[{"id":0,"min_khz":384000,"max_khz":2745600,"governor":"walt"},{"id":6,"min_khz":null,"max_khz":3072000,"governor":null}],
            "gpu":{"max_hz":832000000,"governor":"msm-adreno-tz"},
            "normal":{"revision":"7e5f24cdc5c80ef4","profile":{"id":"m","name":"Medium Underclock"}},
            "effective":{"source":"normal","id":"m","name":"Medium Underclock","packages":[]},
            "auto_tune":{"enabled":true,"active":false},
            "app_detection":{"connected":false,"error":"not running"}}}"""
        assertEquals("""
            Profile        Medium Underclock
            CPU 0          384 MHz – 2745.6 MHz   walt
            CPU 6          ? – 3072 MHz   -
            GPU            max 832 MHz   msm-adreno-tz
            Saved          Medium Underclock · revision 7e5f24cdc5c80ef4
            Applied by     normal: Medium Underclock
            Auto Tune      enabled, not running
            App detection  disconnected: not running

        """.trimIndent(), run("current", reply = reply).out)
    }

    @Test fun `applied settings list readback and every snapped value`() {
        val reply = """{"ok":true,"code":"ok","data":{"applied":true,"profile":null,
            "cpu":[{"id":0,"max_khz":2400000},{"id":6,"max_khz":4089600}],"gpu":{"max_hz":525000000},"revision":"0123456789abcdef",
            "adjusted":[{"setting":"cpu6.max","requested":"4.1GHz","applied_khz":4089600},{"setting":"gpu.max","requested":"600","applied_hz":525000000}]}}"""
        assertEquals("""
            Applied settings
              CPU 0 max 2400 MHz
              CPU 6 max 4089.6 MHz
              GPU max 525 MHz
              cpu6.max=4.1GHz snapped to 4089.6 MHz
              gpu.max=600 snapped to 525 MHz
            Revision 0123456789abcdef

        """.trimIndent(), run("set", "cpu6.max=4.1GHz", "gpu.max=600", reply = reply).out)
    }

    @Test fun `profiles and assignments are tables and custom values use the input syntax`() {
        val profiles = run("profiles", reply = """{"ok":true,"code":"ok","data":{"available":true,"profiles":[
            {"id":"bundled_cq8725s_small","name":"Small Underclock","source":"bundled"},{"id":"virtual_stock","name":"Stock","source":"virtual"}]}}""")
        assertEquals("NAME              ID                     SOURCE\nSmall Underclock  bundled_cq8725s_small  bundled\nStock             virtual_stock          virtual\n", profiles.out)
        val assignments = run("assignments", reply = """{"ok":true,"code":"ok","data":{"auto_tune_enabled":false,"app_detection":{"connected":true},"assignments":[
            {"package":"com.a","label":"A","type":"custom","custom":{"cpu":[{"id":6,"max_khz":2400000,"min_khz":null,"governor":"schedutil"}],"gpu":{"max_hz":607000000,"governor":null}},"active":true},
            {"package":"com.b","label":"B","type":"auto_tune","auto_tune":{"target_fps":60},"active":false}]}}""")
        assertEquals("PACKAGE  APP  SETTINGS\ncom.a    A    cpu6.max=2400 cpu6.gov=schedutil gpu.max=607\ncom.b    B    Auto Tune 60 FPS (inactive: Auto Tune is off)\n", assignments.out)
    }

    @Test fun `am broadcast output yields the reply even when it contains quotes`() {
        val output = """
            Broadcasting: Intent { flg=0x400000 cmp=com.aure.clustertune/.api.ShellApiReceiver (has extras) }
            Broadcast completed: result=1, data="{"ok":false,"code":"access_denied","message":"Say \"yes\""}"
        """.trimIndent()
        assertEquals("""{"ok":false,"code":"access_denied","message":"Say \"yes\""}""", amBroadcastReply(output))
        assertNull(amBroadcastReply("Broadcasting: Intent { }\nBroadcast completed: result=0"))
        assertNull(amBroadcastReply("Error: Activity not started"))
    }

    @Test fun `MHz formatting drops trailing zeros`() {
        assertEquals("1785.6", mhz(1_785_600_000))
        assertEquals("2400", mhz(2_400_000_000))
        assertEquals("0.3", mhz(300_000))
    }

    @Test fun `the launcher finds the current APK each run and starts the CLI as the shell user`() {
        val script = CliLauncher.script("com.aure.clustertune", "/sdcard/Android/data/com.aure.clustertune/files/clustertune")
        assertTrue(script.startsWith("#!/system/bin/sh\n"))
        assertTrue(script.contains("apk=\$(pm path com.aure.clustertune 2>/dev/null | head -n 1)\n"))
        assertTrue(script.contains("apk=\${apk#package:}\n"))
        assertTrue(script.contains("CLUSTERTUNE_PACKAGE=com.aure.clustertune CLASSPATH=\"\$apk\" exec app_process /system/bin com.aure.clustertune.cli.Main \"\$@\"\n"))
        assertEquals("com.aure.clustertune", cliPackage(emptyMap()))
        assertEquals("com.example.fork", cliPackage(mapOf("CLUSTERTUNE_PACKAGE" to "com.example.fork")))
    }
}
