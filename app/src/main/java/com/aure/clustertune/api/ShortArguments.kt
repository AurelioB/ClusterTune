package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * The short settings syntax accepted wherever the API takes CPU/GPU values:
 *
 *     cpu6.max=4.1GHz gpu.max=600 cpu.gov=schedutil cpu0.min=stock
 *
 * Settings are separated by spaces or commas. Frequencies take an optional GHz, MHz, kHz or Hz
 * unit (MHz when omitted) and snap to a supported step: maximums down and minimums up, so a
 * requested ceiling is never exceeded and a requested floor never undercut. It is translated into
 * the JSON form, so validation and behavior are otherwise identical.
 */

internal enum class ShortField(val key: String) { MAX("max"), MIN("min"), GOVERNOR("gov") }

internal sealed interface ShortTarget {
    /** Every CPU policy; a setting for one policy overrides it. */
    data object AllCpus : ShortTarget
    data class Cpu(val id: Int) : ShortTarget
    data object Gpu : ShortTarget
}

internal sealed interface ShortValue {
    /** `stock` for frequencies, `default` for governors: the JSON null. */
    data object Reset : ShortValue
    data class Frequency(val hz: Long) : ShortValue
    data class Governor(val name: String) : ShortValue
}

internal data class ShortSetting(val target: ShortTarget, val field: ShortField, val value: ShortValue, val requested: String) {
    val name: String get() = settingName(target, this.field)
}

private fun settingName(target: ShortTarget, field: ShortField): String {
    val prefix = when (target) {
        ShortTarget.AllCpus -> "cpu"
        is ShortTarget.Cpu -> "cpu${target.id}"
        ShortTarget.Gpu -> "gpu"
    }
    return "$prefix.${field.key}"
}

/** A frequency moved to a supported step; reported to the caller. */
internal data class ShortAdjustment(val setting: String, val requested: String, val applied: Int, val unit: String)

internal data class ShortPatch(val json: JsonObject, val adjusted: List<ShortAdjustment>)

/** Supported steps for one CPU policy, in kHz, ascending. */
internal data class CpuSteps(val maximums: List<Int>, val minimums: List<Int>)

private const val MAX_SHORT_SETTINGS = 256
private val SETTING = Regex("""(cpu(\d{1,4})?|gpu)\.(max|min|gov|governor)=(.+)""", RegexOption.IGNORE_CASE)
private val FREQUENCY = Regex("""(\d{1,12}(?:\.\d{1,6})?)\s*(ghz|mhz|khz|hz)?""", RegexOption.IGNORE_CASE)
private val GOVERNOR = Regex("[A-Za-z0-9_-]{1,64}")
private val MAX_FREQUENCY_HZ = BigDecimal("100000000000") // 100 GHz: anything above is a typo
private val SEPARATORS = Regex("[\\s,]+")

/** True when [arg] uses the short syntax rather than JSON. */
internal fun isShortSyntax(arg: String?): Boolean = arg != null && !arg.trimStart().startsWith("{")

/** Parses the short syntax; throws [IllegalArgumentException] with a message for the caller. */
internal fun parseShortSettings(text: String): List<ShortSetting> {
    val tokens = text.trim().split(SEPARATORS).filter { it.isNotEmpty() }
    require(tokens.isNotEmpty()) { "At least one setting is required, for example cpu0.max=1800 or gpu.max=600MHz" }
    require(tokens.size <= MAX_SHORT_SETTINGS) { "At most $MAX_SHORT_SETTINGS settings are allowed" }
    val seen = mutableSetOf<String>()
    return tokens.map { token ->
        val match = SETTING.matchEntire(token)
            ?: throw IllegalArgumentException("Unknown setting \"$token\": use cpu.max, cpu0.min, cpu6.gov, gpu.max or gpu.gov followed by =value")
        val (targetText, idText, fieldText, valueText) = match.destructured
        val target = when {
            targetText.equals("gpu", ignoreCase = true) -> ShortTarget.Gpu
            idText.isEmpty() -> ShortTarget.AllCpus
            else -> ShortTarget.Cpu(idText.toInt())
        }
        val field = when (fieldText.lowercase()) {
            "max" -> ShortField.MAX
            "min" -> ShortField.MIN
            else -> ShortField.GOVERNOR
        }
        require(!(target == ShortTarget.Gpu && field == ShortField.MIN)) { "The GPU has no minimum setting" }
        val setting = ShortSetting(target, field, parseShortValue(field, valueText), valueText)
        require(seen.add(setting.name)) { "${setting.name} is set more than once" }
        setting
    }
}

private fun parseShortValue(field: ShortField, text: String): ShortValue {
    if (field == ShortField.GOVERNOR) {
        if (text.equals("default", ignoreCase = true)) return ShortValue.Reset
        require(GOVERNOR.matches(text)) { "Invalid governor \"$text\"" }
        return ShortValue.Governor(text)
    }
    if (text.equals("stock", ignoreCase = true)) return ShortValue.Reset
    val match = FREQUENCY.matchEntire(text)
        ?: throw IllegalArgumentException("Invalid frequency \"$text\": use a number with an optional GHz, MHz, kHz or Hz unit (MHz by default), or stock")
    val (number, unit) = match.destructured
    val multiplier = when (unit.lowercase()) {
        "ghz" -> 1_000_000_000L
        "khz" -> 1_000L
        "hz" -> 1L
        else -> 1_000_000L
    }
    val hz = BigDecimal(number).multiply(BigDecimal(multiplier)).setScale(0, RoundingMode.HALF_UP)
    require(hz.signum() > 0 && hz <= MAX_FREQUENCY_HZ) { "Frequency out of range: $text" }
    return ShortValue.Frequency(hz.toLong())
}

/** The highest step at or below [hz], or the lowest step when all are higher. */
internal fun snapDown(steps: List<Int>, unitHz: Long, hz: Long): Int = steps.lastOrNull { it * unitHz <= hz } ?: steps.first()

/** The lowest step at or above [hz], or the highest step when all are lower. */
internal fun snapUp(steps: List<Int>, unitHz: Long, hz: Long): Int = steps.firstOrNull { it * unitHz >= hz } ?: steps.last()

/**
 * Translates parsed settings into the JSON request form against this device's steps.
 * [allowReset] is false for app assignments, where an omitted setting already keeps the normal one.
 */
internal fun shortSettingsToJson(
    settings: List<ShortSetting>,
    cpuSteps: Map<Int, CpuSteps>,
    gpuSteps: List<Int>?,
    allowReset: Boolean,
): ShortPatch {
    val adjusted = mutableListOf<ShortAdjustment>()
    settings.forEach { setting ->
        if (!allowReset) {
            require(setting.value != ShortValue.Reset) {
                "${setting.name}=${setting.requested}: assignments only set values; leave a setting out to keep the normal one"
            }
        }
        val target = setting.target
        if (target is ShortTarget.Cpu) {
            require(target.id in cpuSteps) { "Unknown CPU policy: ${target.id} (policies: ${cpuSteps.keys.sorted().joinToString()})" }
        }
        if (target == ShortTarget.Gpu && gpuSteps == null) throw ExternalApiFailure(ClusterTuneApi.ErrorCode.UNSUPPORTED, "GPU tuning is unavailable")
    }

    fun resolve(setting: ShortSetting, steps: List<Int>, unitHz: Long, unit: String, down: Boolean): JsonElement =
        when (val value = setting.value) {
            ShortValue.Reset -> JsonNull
            is ShortValue.Governor -> JsonPrimitive(value.name)
            is ShortValue.Frequency -> {
                require(steps.isNotEmpty()) { "${setting.name}: this device reports no frequency steps" }
                val step = if (down) snapDown(steps, unitHz, value.hz) else snapUp(steps, unitHz, value.hz)
                if (step * unitHz != value.hz) adjusted += ShortAdjustment(setting.name, setting.requested, step, unit)
                JsonPrimitive(step)
            }
        }

    val cpu = cpuSteps.keys.sorted().mapNotNull { id ->
        val entry = buildJsonObject {
            ShortField.entries.forEach { field ->
                val setting = settings.firstOrNull { it.target == ShortTarget.Cpu(id) && it.field == field }
                    ?: settings.firstOrNull { it.target == ShortTarget.AllCpus && it.field == field }
                    ?: return@forEach
                // Settings for all CPUs are reported per policy, where the step was chosen.
                val named = if (setting.target == ShortTarget.AllCpus) setting.copy(target = ShortTarget.Cpu(id)) else setting
                val steps = cpuSteps.getValue(id)
                when (field) {
                    ShortField.MAX -> put("max_khz", resolve(named, steps.maximums, 1_000, "kHz", down = true))
                    ShortField.MIN -> put("min_khz", resolve(named, steps.minimums, 1_000, "kHz", down = false))
                    ShortField.GOVERNOR -> put("governor", resolve(named, emptyList(), 1, "", down = true))
                }
            }
        }
        if (entry.isEmpty()) null else JsonObject(mapOf("id" to JsonPrimitive(id)) + entry)
    }
    val gpu = buildJsonObject {
        settings.filter { it.target == ShortTarget.Gpu }.forEach { setting ->
            when (setting.field) {
                ShortField.MAX -> put("max_hz", resolve(setting, gpuSteps.orEmpty(), 1, "Hz", down = true))
                ShortField.GOVERNOR -> put("governor", resolve(setting, emptyList(), 1, "", down = true))
                ShortField.MIN -> Unit
            }
        }
    }
    val json = buildJsonObject {
        if (cpu.isNotEmpty()) put("cpu", JsonArray(cpu))
        if (gpu.isNotEmpty()) put("gpu", gpu)
    }
    return ShortPatch(json, adjusted)
}

internal fun adjustmentsJson(adjusted: List<ShortAdjustment>) = JsonArray(adjusted.map { adjustment ->
    buildJsonObject {
        put("setting", adjustment.setting)
        put("requested", adjustment.requested)
        put(if (adjustment.unit == "kHz") "applied_khz" else "applied_hz", adjustment.applied)
    }
})

internal sealed interface ProfileMatch {
    data class Found(val id: String) : ProfileMatch
    data class Ambiguous(val matches: List<Pair<String, String>>) : ProfileMatch
    data object None : ProfileMatch
}

/**
 * Finds a profile by exact ID, then exact name (ignoring case), then a unique name whose start or
 * any word starts with [query] (`medium` → "Medium Underclock"). [profiles] are (id, name) pairs.
 */
internal fun matchProfile(query: String, profiles: List<Pair<String, String>>): ProfileMatch {
    val wanted = query.trim()
    profiles.firstOrNull { it.first == wanted }?.let { return ProfileMatch.Found(it.first) }
    fun decide(matches: List<Pair<String, String>>): ProfileMatch? = when (matches.size) {
        0 -> null
        1 -> ProfileMatch.Found(matches.single().first)
        else -> ProfileMatch.Ambiguous(matches)
    }
    decide(profiles.filter { it.second.equals(wanted, ignoreCase = true) })?.let { return it }
    if (wanted.isEmpty()) return ProfileMatch.None
    val wordStart = Regex("(^|[\\s_-])" + Regex.escape(wanted.lowercase()))
    return decide(profiles.filter { wordStart.containsMatchIn(it.second.lowercase()) }) ?: ProfileMatch.None
}
