package com.aure.clustertune.api

import com.aure.clustertune.model.CpuPolicyInfo
import com.aure.clustertune.model.GpuPolicyInfo
import com.aure.clustertune.model.PerformanceProfile
import com.aure.clustertune.model.ProfileControls
import com.aure.clustertune.model.ProfileStateResolver
import com.aure.clustertune.model.TunerState
import com.aure.clustertune.model.validateProfileControls
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal interface ExternalApiBackend {
    suspend fun readState(): TunerState
    suspend fun apply(state: TunerState, target: ExternalApiTarget): ExternalApiApplied
}

internal data class ExternalApiTarget(
    val maximums: Map<Int, Int>,
    val gpuMaximum: Int?,
    val controls: ProfileControls,
    val profileId: String?,
    val profileName: String,
) {
    val isStock: Boolean get() = profileId == ProfileStateResolver.STOCK_PROFILE_ID
}

internal data class ExternalApiApplied(val maximums: Map<Int, Int>, val gpuMaximum: Int?)

internal data class ExternalApiResponse(
    val ok: Boolean,
    val code: String,
    val message: String? = null,
    val data: JsonObject = JsonObject(emptyMap()),
)

/** Parsing and complete target validation are separate from the only mutating backend method. */
internal class ExternalApiService(private val backend: ExternalApiBackend) {
    suspend fun execute(method: String, arg: String?): ExternalApiResponse = try {
        if (method !in ClusterTuneApiContract.METHODS) fail("unknown_method", "Unknown method: $method")
        if ((arg?.length ?: 0) > ClusterTuneApiContract.MAX_REQUEST_CHARS) {
            fail("invalid_argument", "Request is too large")
        }
        val patch = when (method) {
            ClusterTuneApiContract.SET_VALUES -> parsePatch(arg)
            ClusterTuneApiContract.APPLY_PROFILE -> {
                requireArgument(!arg.isNullOrBlank() && arg.length <= 256, "A profile ID is required")
                null
            }
            else -> {
                requireArgument(arg == null, "This method takes no argument")
                null
            }
        }
        val data = when (method) {
            ClusterTuneApiContract.GET_API_INFO -> apiInfo()
            ClusterTuneApiContract.LIST_PROFILES -> backend.readState().let { state ->
                buildJsonObject {
                    put("available", state.isPrivilegedHostAvailable && state.policies.isNotEmpty())
                    put("profiles", JsonArray(state.displayProfiles.map(::profileJson)))
                }
            }
            ClusterTuneApiContract.GET_CAPABILITIES -> capabilitiesJson(backend.readState())
            ClusterTuneApiContract.GET_CURRENT -> backend.readState().let { state ->
                requireAvailable(state)
                currentJson(state)
            }
            else -> {
                val state = backend.readState()
                requireAvailable(state)
                val target = if (patch != null) resolvePatch(state, patch) else resolveProfile(state, arg!!)
                validateTarget(state, target)
                val applied = backend.apply(state, target)
                buildJsonObject {
                    put("applied", true)
                    put("profile", target.profileId?.let { profileIdentity(it, target.profileName) } ?: JsonNull)
                    put("cpu", JsonArray(applied.maximums.toSortedMap().map { (id, value) ->
                        buildJsonObject { put("id", id); put("max_khz", value) }
                    }))
                    put("gpu", applied.gpuMaximum?.let { buildJsonObject { put("max_hz", it) } } ?: JsonNull)
                }
            }
        }
        if (data.toString().length > ClusterTuneApiContract.MAX_RESPONSE_CHARS) {
            fail("response_too_large", "Response exceeds the API size limit")
        }
        ExternalApiResponse(ok = true, code = "ok", data = data)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: ExternalApiFailure) {
        ExternalApiResponse(false, failure.code, failure.message)
    } catch (failure: IllegalArgumentException) {
        ExternalApiResponse(false, "invalid_argument", failure.message ?: "Invalid argument")
    } catch (failure: Exception) {
        ExternalApiResponse(false, "operation_failed", failure.message ?: "The operation failed")
    }

    private fun resolveProfile(state: TunerState, id: String): ExternalApiTarget {
        val profile = state.displayProfiles.firstOrNull { it.id == id }
            ?: fail("profile_not_found", "No profile has ID $id")
        return ExternalApiTarget(profile.maxFrequencies, profile.gpuMaxFrequencyHz, profile.controls, profile.id, profile.name)
    }

    private fun resolvePatch(state: TunerState, patch: JsonObject): ExternalApiTarget {
        val maximums = state.actualValues.toMutableMap()
        var controls = state.appliedControls
        var gpuMaximum = state.actualGpuMaxFrequencyHz
        val policies = state.policies.associateBy { it.id }
        (patch["cpu"] as? JsonArray).orEmpty().forEach { entry ->
            val cpu = entry as JsonObject
            val id = positiveOrZeroInt(cpu.getValue("id"), "CPU id")
            val policy = policies[id] ?: fail("invalid_argument", "Unknown CPU policy: $id")
            if ("max_khz" in cpu) maximums[id] = cpu["max_khz"].stockOrInt("max_khz", policy.observedMaxFreq)
            if ("min_khz" in cpu) {
                val minimum = cpu["min_khz"].nullablePositiveInt("min_khz")
                controls = controls.withMinimum(id, minimum)
            }
            if ("governor" in cpu) controls = controls.withGovernor(id, cpu["governor"].nullableGovernor())
        }
        (patch["gpu"] as? JsonObject)?.let { gpu ->
            val policy = state.gpuPolicy ?: fail("unsupported", "GPU tuning is unavailable")
            if ("max_hz" in gpu) gpuMaximum = gpu["max_hz"].stockOrInt("max_hz", policy.observedMaxFrequencyHz)
            if ("governor" in gpu) controls = controls.copy(gpuGovernor = gpu["governor"].nullableGovernor())
        }
        return ExternalApiTarget(maximums, gpuMaximum, controls, null, "Manual")
    }

    private fun validateTarget(state: TunerState, target: ExternalApiTarget) {
        requireArgument(target.maximums.keys == state.policies.map { it.id }.toSet(), "CPU values must cover exactly the available policies")
        state.policies.forEach { policy ->
            requireArgument(target.maximums[policy.id] in validMaximums(policy), "Unsupported maximum for CPU ${policy.id}")
            target.controls.minFrequencies[policy.id]?.let { minimum ->
                requireArgument(minimum in validMinimums(policy), "Unsupported minimum for CPU ${policy.id}")
            }
        }
        target.gpuMaximum?.let { value ->
            val gpu = state.gpuPolicy ?: fail("unsupported", "GPU tuning is unavailable")
            requireArgument(value in validGpuMaximums(gpu), "Unsupported GPU maximum")
        }
        validateProfileControls(target.controls, state.policies, target.maximums, state.gpuPolicy)
    }

    private fun parsePatch(arg: String?): JsonObject {
        requireArgument(!arg.isNullOrBlank(), "A JSON settings object is required")
        val root = try { Json.parseToJsonElement(arg!!) as? JsonObject } catch (_: IllegalArgumentException) { null }
        requireArgument(root != null, "A valid JSON object is required")
        val patch = root!!
        rejectUnknownKeys(patch, setOf("cpu", "gpu"))
        requireArgument(patch.isNotEmpty(), "At least one CPU or GPU setting is required")
        patch["cpu"]?.let { value ->
            val cpus = value as? JsonArray ?: fail("invalid_argument", "cpu must be an array")
            requireArgument(cpus.isNotEmpty() && cpus.size <= 64, "cpu must contain between 1 and 64 policies")
            val seen = mutableSetOf<Int>()
            cpus.forEach { entry ->
                val cpu = entry as? JsonObject ?: fail("invalid_argument", "Each CPU entry must be an object")
                rejectUnknownKeys(cpu, setOf("id", "min_khz", "max_khz", "governor"))
                val id = cpu["id"]?.let { positiveOrZeroInt(it, "CPU id") }
                    ?: fail("invalid_argument", "Each CPU entry needs an id")
                requireArgument(seen.add(id), "Duplicate CPU policy: $id")
                requireArgument(cpu.size > 1, "CPU $id has no settings")
                if ("min_khz" in cpu) cpu["min_khz"].nullablePositiveInt("min_khz")
                if ("max_khz" in cpu) cpu["max_khz"].nullablePositiveInt("max_khz")
                if ("governor" in cpu) cpu["governor"].nullableGovernor()
            }
        }
        patch["gpu"]?.let { value ->
            val gpu = value as? JsonObject ?: fail("invalid_argument", "gpu must be an object")
            rejectUnknownKeys(gpu, setOf("max_hz", "governor"))
            requireArgument(gpu.isNotEmpty(), "gpu has no settings")
            if ("max_hz" in gpu) gpu["max_hz"].nullablePositiveInt("max_hz")
            if ("governor" in gpu) gpu["governor"].nullableGovernor()
        }
        return patch
    }
}

internal class ExternalApiFailure(val code: String, override val message: String) : Exception(message)
private fun fail(code: String, message: String): Nothing = throw ExternalApiFailure(code, message)
private fun requireArgument(condition: Boolean, message: String) { if (!condition) fail("invalid_argument", message) }
private fun requireAvailable(state: TunerState) {
    if (!state.isPrivilegedHostAvailable || state.policies.isEmpty()) {
        fail("unavailable", "Privileged CPU tuning is unavailable. Set up ClusterTune on a supported device first.")
    }
}
private fun rejectUnknownKeys(value: JsonObject, allowed: Set<String>) {
    requireArgument(value.keys.all { it in allowed }, "Unknown settings: ${(value.keys - allowed).joinToString()}")
}
private fun positiveOrZeroInt(value: JsonElement, name: String): Int {
    val primitive = value as? JsonPrimitive
    val number = primitive?.takeUnless { it.isString }?.intOrNull
    requireArgument(number != null && number >= 0, "$name must be a non-negative integer")
    return number!!
}
private fun JsonElement?.nullablePositiveInt(name: String): Int? {
    if (this == JsonNull) return null
    val value = this?.let { positiveOrZeroInt(it, name) }
    requireArgument(value != null && value > 0, "$name must be a positive integer or null for Stock")
    return value
}
private fun JsonElement?.stockOrInt(name: String, stock: Int): Int = nullablePositiveInt(name) ?: stock
private fun JsonElement?.nullableGovernor(): String? {
    if (this == JsonNull) return null
    val value = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    requireArgument(value != null && value.matches(Regex("[A-Za-z0-9_-]{1,64}")), "governor must be a name or null for Default")
    return value
}

private fun validMaximums(cpu: CpuPolicyInfo): List<Int> =
    (cpu.supportedFrequencies.filter { it > 0 && it <= cpu.selectableMaxFreq } + cpu.observedMaxFreq).filter { it > 0 }.distinct().sorted()
private fun validMinimums(cpu: CpuPolicyInfo): List<Int> =
    (cpu.supportedFrequencies + cpu.minimumCandidates).filter { it > 0 && it <= cpu.selectableMaxFreq }.distinct().sorted()
private fun stockMinimum(cpu: CpuPolicyInfo): Int? = validMinimums(cpu).firstOrNull()
private fun validGpuMaximums(gpu: GpuPolicyInfo): List<Int> =
    (gpu.supportedFrequenciesHz.filter { it > 0 && it <= gpu.selectableMaxFrequencyHz } + gpu.observedMaxFrequencyHz).filter { it > 0 }.distinct().sorted()
private fun ints(values: List<Int>) = JsonArray(values.map(::JsonPrimitive))
private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
private fun profileIdentity(id: String, name: String) = buildJsonObject { put("id", id); put("name", name) }

private fun apiInfo() = buildJsonObject {
    put("api_version", ClusterTuneApiContract.VERSION)
    put("methods", strings(ClusterTuneApiContract.METHODS))
    put("permission", ClusterTuneApiContract.CONTROL_PERMISSION)
    put("cpu_frequency_unit", "kHz")
    put("gpu_frequency_unit", "Hz")
}

private fun profileJson(profile: PerformanceProfile) = buildJsonObject {
    put("id", profile.id)
    put("name", profile.name)
    put("source", profile.source.name.lowercase())
    put("cpu", JsonArray(profile.maxFrequencies.toSortedMap().map { (id, maximum) ->
        buildJsonObject {
            put("id", id)
            put("min_khz", profile.controls.minFrequencies[id]?.let(::JsonPrimitive) ?: JsonNull)
            put("max_khz", maximum)
            put("governor", profile.controls.cpuGovernors[id]?.let(::JsonPrimitive) ?: JsonNull)
        }
    }))
    put("gpu", buildJsonObject {
        put("max_hz", profile.gpuMaxFrequencyHz?.let(::JsonPrimitive) ?: JsonNull)
        put("governor", profile.controls.gpuGovernor?.let(::JsonPrimitive) ?: JsonNull)
    })
}

private fun capabilitiesJson(state: TunerState) = buildJsonObject {
    put("available", state.isPrivilegedHostAvailable && state.policies.isNotEmpty())
    put("cpu", JsonArray(state.policies.map { cpu -> buildJsonObject {
        put("id", cpu.id)
        put("cores", ints(cpu.cpuIds))
        put("min_khz", ints(validMinimums(cpu)))
        put("max_khz", ints(validMaximums(cpu)))
        put("stock_min_khz", stockMinimum(cpu)?.let(::JsonPrimitive) ?: JsonNull)
        put("stock_max_khz", cpu.observedMaxFreq)
        put("governors", strings(cpu.availableGovernors.takeIf { cpu.governorPath != null }.orEmpty()))
    } }))
    put("gpu", state.gpuPolicy?.let { gpu -> buildJsonObject {
        put("max_hz", ints(validGpuMaximums(gpu)))
        put("stock_max_hz", gpu.observedMaxFrequencyHz)
        put("governors", strings(gpu.availableGovernors.takeIf { gpu.governorPath != null }.orEmpty()))
    } } ?: JsonNull)
}

private fun currentJson(state: TunerState) = buildJsonObject {
    val profileId = state.activeDisplayProfileId?.takeUnless {
        it == ProfileStateResolver.MANUAL_PROFILE_ID || state.autoTuneRuntime.active
    }
    put("profile", profileId?.let { profileIdentity(it, state.activeDisplayProfileName ?: it) } ?: JsonNull)
    put("cpu", JsonArray(state.policies.map { cpu -> buildJsonObject {
        put("id", cpu.id)
        put("min_khz", state.actualControls.minFrequencies[cpu.id]?.let(::JsonPrimitive) ?: JsonNull)
        put("max_khz", state.actualValues[cpu.id]?.let(::JsonPrimitive) ?: JsonNull)
        put("governor", state.actualControls.cpuGovernors[cpu.id]?.let(::JsonPrimitive) ?: JsonNull)
        put("requested_min_khz", state.appliedControls.minFrequencies[cpu.id]?.let(::JsonPrimitive) ?: JsonNull)
        put("requested_governor", state.appliedControls.cpuGovernors[cpu.id]?.let(::JsonPrimitive) ?: JsonNull)
    } }))
    put("gpu", state.gpuPolicy?.let { buildJsonObject {
        put("max_hz", state.actualGpuMaxFrequencyHz?.let(::JsonPrimitive) ?: JsonNull)
        put("governor", state.actualControls.gpuGovernor?.let(::JsonPrimitive) ?: JsonNull)
        put("requested_governor", state.appliedControls.gpuGovernor?.let(::JsonPrimitive) ?: JsonNull)
    } } ?: JsonNull)
    put("auto_tune", buildJsonObject {
        put("active", state.autoTuneRuntime.active)
        put("target_fps", state.autoTuneRuntime.targetFps?.let(::JsonPrimitive) ?: JsonNull)
    })
}
