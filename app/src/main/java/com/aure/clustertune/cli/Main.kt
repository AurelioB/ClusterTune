package com.aure.clustertune.cli

import com.aure.clustertune.api.contract.ClusterTuneApi
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.system.exitProcess

/**
 * The `clustertune` command line. ADB starts it with `app_process` from ClusterTune's APK (see
 * [CliLauncher]), so it runs as the shell user and always matches the installed app.
 */
object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        val out = StringBuilder()
        val err = StringBuilder()
        val status = runCli(args.toList(), AmBroadcastTransport(cliPackage(System.getenv())), out, err) {
            System.`in`.bufferedReader().readText()
        }
        print(out)
        System.err.print(err)
        System.out.flush()
        System.err.flush()
        exitProcess(status)
    }
}

/**
 * Calls ClusterTune's ADB entry point through `am broadcast`, which every Android build has (unlike
 * `content`). The receiver replies with the API reply as JSON in the broadcast result data.
 */
internal class AmBroadcastTransport(private val packageName: String) : CliTransport {
    override fun call(method: String, arg: String?, expectedRevision: String?): JsonObject {
        val command = buildList {
            addAll(listOf("/system/bin/am", "broadcast", "-n", "$packageName/com.aure.clustertune.api.ShellApiReceiver"))
            addAll(listOf("--es", ClusterTuneApi.Shell.EXTRA_METHOD, method))
            arg?.let { addAll(listOf("--es", ClusterTuneApi.Shell.EXTRA_ARG, it)) }
            expectedRevision?.let { addAll(listOf("--es", ClusterTuneApi.Extra.IF_REVISION, it)) }
        }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        // The receiver waits up to 45 s for the user to allow ADB; leave room for that.
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroy()
            throw CliUnreachable("ClusterTune did not answer in time")
        }
        val reply = amBroadcastReply(output)
            ?: throw CliUnreachable("ClusterTune did not answer. Is it installed and has it been opened once?\n${output.trim()}")
        return try {
            Json.parseToJsonElement(reply) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: throw CliUnreachable("Unreadable reply from ClusterTune: $reply")
    }
}

/** The result data from `am broadcast` output: `Broadcast completed: result=-1, data="{…}"`. */
internal fun amBroadcastReply(output: String): String? {
    val line = output.lineSequence().firstOrNull { it.startsWith("Broadcast completed:") } ?: return null
    val start = line.indexOf("data=\"").takeIf { it >= 0 }?.plus(6) ?: return null
    val end = line.lastIndexOf('"').takeIf { it >= start } ?: return null
    return line.substring(start, end)
}
