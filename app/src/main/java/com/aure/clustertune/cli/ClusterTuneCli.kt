package com.aure.clustertune.cli

import com.aure.clustertune.api.ClusterTuneApiContract
import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.api.contract.ClusterTuneApi.ErrorCode
import com.aure.clustertune.api.contract.ClusterTuneApi.Method
import java.math.BigDecimal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Sends one API request and returns the complete JSON reply (`ok`, `code`, `message`, `data`). */
internal fun interface CliTransport {
    /** Throws [CliUnreachable] when ClusterTune did not answer. */
    fun call(method: String, arg: String?, expectedRevision: String?): JsonObject
}

internal class CliUnreachable(message: String) : Exception(message)

internal object CliExit {
    const val OK = 0
    const val API_ERROR = 1
    const val USAGE = 2
    const val ACCESS = 3
    const val UNREACHABLE = 4
}

internal sealed interface CliCommand {
    data object Help : CliCommand
    /** [display] is the method whose reply format applies; it differs from [method] for request objects. */
    data class Call(
        val method: String,
        val arg: String? = null,
        val expectedRevision: String? = null,
        val json: Boolean = false,
        val display: String = method,
    ) : CliCommand
}

internal class CliUsageError(message: String) : Exception(message)

internal val CLI_USAGE = """
    Usage: clustertune RESOURCE VERB [ARGS] [--json]     (or RESOURCE alone for its read verb)
           clustertune --request JSON|- [--json]         (a whole request object; - reads it from stdin)

      state                              What is applied now and why (state get)
      tuning                             Saved settings and their revision (tuning get)
      tuning set SETTING...              Change part of the saved settings and apply them
      profile                            List profiles (profile list)
      profile apply NAME                 Apply a profile by name (medium, large u, stock) or ID
      app                                List per-app assignments (app list)
      app set PACKAGE PROFILE            Apply a profile while PACKAGE is visible
      app set PACKAGE SETTING...         Apply custom values while PACKAGE is visible
      app set PACKAGE autotune=FPS       Let Auto Tune hold FPS while PACKAGE is visible
      app clear PACKAGE                  Remove an assignment
      device                             CPU policies, frequency steps, governors, GPU (device get)
      api                                API version, methods and shortcuts (api info)

    Commands are the API's method names with a space: profile apply = profile.apply (also accepted).

    Settings: cpu.max, cpuN.max, cpuN.min, cpuN.gov, gpu.max, gpu.gov, for example
      clustertune tuning set cpu6.max=2.4GHz gpu.max=600 cpu.gov=schedutil cpu0.min=stock
    Frequencies are MHz unless given as GHz, kHz or Hz, and snap to the nearest supported step
    (maximums down, minimums up). stock resets a frequency, default resets a governor.

    Options:
      --json             Print the raw JSON reply; errors are printed as JSON too
      --if-revision REV  Only apply if the saved settings still have revision REV (profile apply, tuning set)
      --request JSON     Send {"method": ..., "arg": ..., "if_revision": ...} instead of a command; - reads stdin

    Exit status: 0 ok, 1 API error, 2 usage error, 3 access denied or waiting for approval,
    4 ClusterTune did not answer. The first command asks on the device to allow ADB shell.
""".trimIndent()

private val READ_METHODS = setOf(Method.API_INFO, Method.STATE_GET, Method.TUNING_GET, Method.PROFILE_LIST, Method.APP_LIST, Method.DEVICE_GET)

/** Parses command-line arguments; [readStdin] supplies `--request -`. Throws [CliUsageError]. */
internal fun parseCliArgs(args: List<String>, readStdin: () -> String = { "" }): CliCommand {
    var json = false
    var revision: String? = null
    var request: String? = null
    val words = mutableListOf<String>()
    var index = 0
    while (index < args.size) {
        val arg = args[index]
        when {
            arg == "--json" -> json = true
            arg == "--if-revision" -> revision = args.getOrNull(++index) ?: throw CliUsageError("--if-revision needs a revision")
            arg.startsWith("--if-revision=") -> revision = arg.substringAfter('=')
            arg == "--request" -> request = args.getOrNull(++index) ?: throw CliUsageError("--request needs a JSON object, or - to read it from stdin")
            arg.startsWith("--request=") -> request = arg.substringAfter('=')
            arg == "-h" || arg == "--help" -> return CliCommand.Help
            arg.startsWith("--") -> throw CliUsageError("Unknown option $arg")
            else -> words += arg
        }
        index++
    }
    if (request != null) {
        if (words.isNotEmpty() || revision != null) {
            throw CliUsageError("--request replaces the command and --if-revision; put if_revision inside the request object")
        }
        val body = (if (request == "-") readStdin() else request).trim()
        if (body.isEmpty()) throw CliUsageError("--request needs a JSON object")
        return CliCommand.Call(Method.REQUEST, body, json = json, display = requestedMethod(body) ?: Method.REQUEST)
    }
    val first = words.firstOrNull() ?: return CliCommand.Help
    if (first == "help") return CliCommand.Help
    // `resource verb`, `resource.verb`, or a bare resource for its read method.
    val (method, rest) = when {
        words.size >= 2 && "$first.${words[1]}" in ClusterTuneApiContract.METHODS -> "$first.${words[1]}" to words.drop(2)
        '.' in first -> (ClusterTuneApiContract.canonicalMethod(first) ?: throw CliUsageError("Unknown command $first")) to words.drop(1)
        first in ClusterTuneApiContract.SHORTCUTS -> {
            if (words.size > 1) {
                val verbs = ClusterTuneApiContract.METHODS.filter { it.startsWith("$first.") }.joinToString { it.replace('.', ' ') }
                throw CliUsageError("Unknown command \"$first ${words[1]}\". $first commands: $verbs")
            }
            ClusterTuneApiContract.SHORTCUTS.getValue(first) to emptyList()
        }
        else -> throw CliUsageError("Unknown command $first")
    }
    val name = method.replace('.', ' ')
    val arg = when {
        method in READ_METHODS -> {
            if (rest.isNotEmpty()) throw CliUsageError("$name takes no arguments")
            null
        }
        method == Method.APP_CLEAR -> rest.singleOrNull() ?: throw CliUsageError("$name needs one package name")
        method == Method.APP_SET -> {
            if (rest.size < 2) throw CliUsageError("$name needs a package and a profile, settings or autotune=FPS")
            rest.joinToString(" ")
        }
        rest.isEmpty() -> throw CliUsageError(if (method == Method.PROFILE_APPLY) "$name needs a profile name or ID" else "$name needs settings, for example cpu6.max=2.4GHz")
        else -> rest.joinToString(" ")
    }
    if (revision != null && method !in ClusterTuneApiContract.TUNING_MUTATIONS) {
        throw CliUsageError("--if-revision applies only to profile apply and tuning set")
    }
    return CliCommand.Call(method, arg, revision, json)
}

/** The canonical method named in a request object, for formatting its reply; null if unreadable (ClusterTune reports why). */
private fun requestedMethod(body: String): String? = runCatching {
    val name = ((Json.parseToJsonElement(body) as? JsonObject)?.get("method") as? JsonPrimitive)?.contentOrNull
    name?.let(ClusterTuneApiContract::canonicalMethod)
}.getOrNull()

/** Runs one command; returns the exit status. With `--json`, stdout is always one JSON object. */
internal fun runCli(
    args: List<String>,
    transport: CliTransport,
    out: Appendable,
    err: Appendable,
    readStdin: () -> String = { "" },
): Int {
    // Known before parsing, so even a usage error is reported as JSON.
    val json = "--json" in args
    val command = try {
        parseCliArgs(args, readStdin)
    } catch (usage: CliUsageError) {
        if (json) out.appendLine(cliError(CLI_USAGE_ERROR, usage.message).toString())
        else err.appendLine("clustertune: ${usage.message}").appendLine("Run clustertune help for usage.")
        return CliExit.USAGE
    }
    if (command == CliCommand.Help) {
        out.appendLine(CLI_USAGE)
        return CliExit.OK
    }
    command as CliCommand.Call
    val reply = try {
        transport.call(command.method, command.arg, command.expectedRevision)
    } catch (unreachable: CliUnreachable) {
        if (json) out.appendLine(cliError(CLI_UNREACHABLE, unreachable.message).toString())
        else err.appendLine("clustertune: ${unreachable.message}")
        return CliExit.UNREACHABLE
    }
    if (command.json) {
        out.appendLine(reply.toString())
        return exitFor(reply)
    }
    val data = reply["data"] as? JsonObject ?: JsonObject(emptyMap())
    if (reply.bool("ok") != true) {
        val code = reply.str("code") ?: "operation_failed"
        err.appendLine("clustertune: $code: ${reply.str("message") ?: "the request failed"}")
        return exitFor(reply)
    }
    out.append(formatReply(command.display, data))
    return CliExit.OK
}

private fun exitFor(reply: JsonObject): Int = when {
    reply.bool("ok") == true -> CliExit.OK
    reply.str("code") in setOf(ErrorCode.ACCESS_DENIED, ErrorCode.ACCESS_PENDING) -> CliExit.ACCESS
    else -> CliExit.API_ERROR
}

/** CLI-only codes, for failures before ClusterTune answered; printed only with `--json`. */
internal const val CLI_USAGE_ERROR = "usage_error"
internal const val CLI_UNREACHABLE = "unreachable"

/** The same shape as an API reply, so `--json` output can always be parsed the same way. */
private fun cliError(code: String, message: String?) = buildJsonObject {
    put(ClusterTuneApi.Result.API_VERSION, ClusterTuneApi.VERSION)
    put(ClusterTuneApi.Result.OK, false)
    put(ClusterTuneApi.Result.CODE, code)
    put(ClusterTuneApi.Result.MESSAGE, message)
    put(ClusterTuneApi.Result.DATA, JsonObject(emptyMap()))
}

internal fun formatReply(method: String, data: JsonObject): String = when (method) {
    Method.PROFILE_LIST -> formatProfiles(data)
    Method.STATE_GET -> formatState(data)
    Method.TUNING_GET -> formatTuning(data)
    Method.DEVICE_GET -> formatCapabilities(data)
    Method.APP_LIST -> formatAssignments(data)
    Method.PROFILE_APPLY, Method.TUNING_SET -> formatApplied(data)
    Method.APP_SET -> formatAssigned(data)
    Method.APP_CLEAR ->
        if (data.bool("removed") == true) "Assignment removed\n" else "There was no assignment for this package\n"
    Method.API_INFO -> buildString {
        appendLine("ClusterTune API ${data["api_version"]}")
        appendLine("Methods: ${data.strings("methods").joinToString()}")
        appendLine("Shortcuts: ${data.obj("shortcuts")?.entries?.joinToString { (resource, method) -> "$resource = ${(method as? JsonPrimitive)?.contentOrNull}" }}")
    }
    else -> data.toString() + "\n"
}

private fun formatProfiles(data: JsonObject): String = buildString {
    unavailableNote(data)?.let { appendLine(it) }
    val rows = data.objects("profiles").map { listOf(it.str("name").orEmpty(), it.str("id").orEmpty(), it.str("source").orEmpty()) }
    append(table(listOf("NAME", "ID", "SOURCE"), rows))
}

private fun formatState(data: JsonObject): String {
    val rows = mutableListOf<List<String>>()
    rows += listOf("Profile", data.obj("profile")?.str("name") ?: "custom values")
    data.objects("cpu").forEach { cpu ->
        val range = "${cpu.int("min_khz").khz()} – ${cpu.int("max_khz").khz()}"
        rows += listOf("CPU ${cpu.int("id")}", "$range   ${cpu.str("governor") ?: "-"}")
    }
    data.obj("gpu")?.let { gpu -> rows += listOf("GPU", "max ${gpu.int("max_hz").hz()}   ${gpu.str("governor") ?: "-"}") }
    data.obj("effective")?.let { effective ->
        rows += listOf("Applied by", "${effective.str("source")}: ${effective.str("name")}")
    }
    data.obj("auto_tune")?.let { autoTune ->
        rows += listOf("Auto Tune", when {
            autoTune.bool("active") == true -> "active, target ${autoTune.int("target_fps")} FPS for ${autoTune.str("package")}"
            autoTune.bool("enabled") == true -> "enabled, not running"
            else -> "off"
        })
    }
    data.obj("app_detection")?.let { detection ->
        rows += listOf("App detection", if (detection.bool("connected") == true) "connected" else "disconnected: ${detection.str("error") ?: "unknown"}")
    }
    return table(null, rows)
}

/** The saved settings; unset values read as they do in the short syntax (stock, default). */
private fun formatTuning(data: JsonObject): String {
    val rows = mutableListOf<List<String>>()
    rows += listOf("Profile", data.obj("profile")?.str("name") ?: "custom values")
    data.objects("cpu").forEach { cpu ->
        val min = cpu.int("min_khz")?.khz() ?: "stock"
        val max = cpu.int("max_khz")?.khz() ?: "stock"
        rows += listOf("CPU ${cpu.int("id")}", "min $min · max $max · gov ${cpu.str("governor") ?: "default"}")
    }
    data.obj("gpu")?.let { gpu ->
        rows += listOf("GPU", "max ${gpu.int("max_hz")?.hz() ?: "stock"} · gov ${gpu.str("governor") ?: "default"}")
    }
    rows += listOf("Revision", data.str("revision").orEmpty())
    return table(null, rows)
}

private fun formatCapabilities(data: JsonObject): String = buildString {
    unavailableNote(data)?.let { appendLine(it) }
    data.objects("cpu").forEach { cpu ->
        val cores = cpu.ints("cores")
        appendLine("CPU ${cpu.int("id")} (cores ${cores.joinToString()})")
        appendLine("  max steps (MHz)  ${cpu.ints("max_khz").joinToString(" ") { mhz(it.toLong() * 1_000) }}")
        appendLine("  min steps (MHz)  ${cpu.ints("min_khz").joinToString(" ") { mhz(it.toLong() * 1_000) }}")
        appendLine("  governors        ${cpu.strings("governors").joinToString().ifEmpty { "-" }}")
    }
    data.obj("gpu")?.let { gpu ->
        appendLine("GPU")
        appendLine("  max steps (MHz)  ${gpu.ints("max_hz").joinToString(" ") { mhz(it.toLong()) }}")
        appendLine("  governors        ${gpu.strings("governors").joinToString().ifEmpty { "-" }}")
    } ?: appendLine("GPU: not tunable")
}

private fun formatAssignments(data: JsonObject): String = buildString {
    val assignments = data.objects("assignments")
    if (assignments.isEmpty()) appendLine("No app assignments")
    else append(table(listOf("PACKAGE", "APP", "SETTINGS"), assignments.map { listOf(it.str("package").orEmpty(), it.str("label").orEmpty(), assignmentSummary(it)) }))
    if (data.obj("app_detection")?.bool("connected") == false) {
        appendLine("App detection is disconnected; assignments act once it reconnects.")
    }
}

private fun assignmentSummary(assignment: JsonObject): String {
    val summary = when (assignment.str("type")) {
        "auto_tune" -> "Auto Tune ${assignment.obj("auto_tune")?.int("target_fps")} FPS"
        "custom" -> settingsSummary(assignment.obj("custom"))
        else -> assignment.obj("profile")?.str("name") ?: "profile"
    }
    return if (assignment.bool("active") == false) "$summary (inactive: Auto Tune is off)" else summary
}

/** `cpu6.max=2400 gpu.max=607` style, matching the short input syntax. */
private fun settingsSummary(custom: JsonObject?): String {
    val parts = mutableListOf<String>()
    custom?.objects("cpu")?.forEach { cpu ->
        val id = cpu.int("id")
        cpu.int("max_khz")?.let { parts += "cpu$id.max=${mhz(it.toLong() * 1_000)}" }
        cpu.int("min_khz")?.let { parts += "cpu$id.min=${mhz(it.toLong() * 1_000)}" }
        cpu.str("governor")?.let { parts += "cpu$id.gov=$it" }
    }
    custom?.obj("gpu")?.let { gpu ->
        gpu.int("max_hz")?.let { parts += "gpu.max=${mhz(it.toLong())}" }
        gpu.str("governor")?.let { parts += "gpu.gov=$it" }
    }
    return parts.joinToString(" ").ifEmpty { "custom" }
}

private fun formatApplied(data: JsonObject): String = buildString {
    appendLine("Applied ${data.obj("profile")?.str("name") ?: "settings"}")
    data.objects("cpu").forEach { appendLine("  CPU ${it.int("id")} max ${it.int("max_khz").khz()}") }
    data.obj("gpu")?.let { appendLine("  GPU max ${it.int("max_hz").hz()}") }
    appendAdjusted(data)
    data.str("revision")?.let { appendLine("Revision $it") }
}

private fun formatAssigned(data: JsonObject): String = buildString {
    val assignment = data.obj("assignment") ?: JsonObject(emptyMap())
    appendLine("Assigned ${assignment.str("label")} (${assignment.str("package")}): ${assignmentSummary(assignment)}")
    appendAdjusted(data)
    if (data.obj("app_detection")?.bool("connected") == false) {
        appendLine("App detection is disconnected; the assignment acts once ClusterTune is opened or the device restarts.")
    }
}

private fun StringBuilder.appendAdjusted(data: JsonObject) {
    data.objects("adjusted").forEach { adjustment ->
        val applied = adjustment.int("applied_khz")?.khz() ?: adjustment.int("applied_hz").hz()
        appendLine("  ${adjustment.str("setting")}=${adjustment.str("requested")} snapped to $applied")
    }
}

private fun unavailableNote(data: JsonObject): String? =
    if (data.bool("available") == false) "ClusterTune cannot tune right now (${data.str("unavailable_reason")}); values may be incomplete." else null

/** Aligned columns; [header] may be null for key/value tables. */
internal fun table(header: List<String>?, rows: List<List<String>>): String {
    val all = listOfNotNull(header) + rows
    if (all.isEmpty()) return ""
    val widths = all.first().indices.map { column -> all.maxOf { it.getOrNull(column)?.length ?: 0 } }
    return all.joinToString("") { row ->
        row.mapIndexed { column, cell -> if (column == row.lastIndex) cell else cell.padEnd(widths[column] + 2) }.joinToString("").trimEnd() + "\n"
    }
}

/** MHz without trailing zeros: 1785600000 Hz → "1785.6". */
internal fun mhz(hz: Long): String = BigDecimal(hz).movePointLeft(6).stripTrailingZeros().toPlainString()

private fun Int?.khz(): String = this?.let { "${mhz(it.toLong() * 1_000)} MHz" } ?: "?"
private fun Int?.hz(): String = this?.let { "${mhz(it.toLong())} MHz" } ?: "?"

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun JsonObject.ints(key: String): List<Int> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull?.toInt() }
private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

/** The package the CLI talks to, defaulting to ClusterTune's. */
internal fun cliPackage(env: Map<String, String>): String = env["CLUSTERTUNE_PACKAGE"]?.takeIf { it.isNotBlank() } ?: ClusterTuneApi.PACKAGE
