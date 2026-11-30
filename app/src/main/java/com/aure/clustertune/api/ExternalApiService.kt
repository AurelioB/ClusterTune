package com.aure.clustertune.api

import com.aure.clustertune.api.contract.ClusterTuneApi
import com.aure.clustertune.data.ResolvedPerformanceTarget
import com.aure.clustertune.data.StoredNormalSettings
import com.aure.clustertune.data.resolveLegacyStockBaseline
import com.aure.clustertune.data.resolvePersistedTarget
import com.aure.clustertune.model.AppProfileAssignment
import com.aure.clustertune.model.CpuPolicyInfo
import com.aure.clustertune.model.EffectiveProfileState
import com.aure.clustertune.model.GpuPolicyInfo
import com.aure.clustertune.model.PerformanceProfile
import com.aure.clustertune.model.ProfileControls
import com.aure.clustertune.model.ProfileStateResolver
import com.aure.clustertune.model.TunerState
import com.aure.clustertune.model.validateProfileControls
import com.aure.clustertune.root.host.HostTelemetryParsers
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Non-hardware app state needed by status, revision and assignment methods. */
internal data class ExternalApiContext(
    val storedNormal: StoredNormalSettings,
    val effective: EffectiveProfileState?,
    val autoTuneEnabled: Boolean,
    val appDetectionConnected: Boolean,
    val appDetectionError: String?,
)

internal interface ExternalApiBackend {
    val ownPackageName: String
    suspend fun readState(): TunerState
    suspend fun readContext(): ExternalApiContext
    /** The only hardware-mutating call. [expectedRevision] is checked under the process apply lock. */
    suspend fun apply(state: TunerState, target: ExternalApiTarget, expectedRevision: String?): ExternalApiApplied
    /** The user-visible label, or null when the package is not installed or not visible to ClusterTune. */
    fun appLabel(packageName: String): String?
    suspend fun saveAssignment(assignment: AppProfileAssignment): Boolean
    suspend fun deleteAssignment(packageName: String): Boolean
    /** Best effort: Android can refuse a background foreground-service start. */
    fun requestAppDetection()
}

internal data class ExternalApiTarget(
    val maximums: Map<Int, Int>,
    val gpuMaximum: Int?,
    val controls: ProfileControls,
    val profileId: String?,
    val profileName: String,
    /** Fields supplied by the caller; these must match advertised capability lists exactly. */
    val requestedMaximums: Set<Int> = emptySet(),
    val requestedMinimums: Set<Int> = emptySet(),
    val requestedGpuMaximum: Boolean = false,
) {
    val isStock: Boolean get() = profileId == ProfileStateResolver.STOCK_PROFILE_ID
}

internal data class ExternalApiApplied(val maximums: Map<Int, Int>, val gpuMaximum: Int?, val revision: String?)

internal data class ExternalApiResponse(
    val ok: Boolean,
    val code: String,
    val message: String? = null,
    val data: JsonObject = JsonObject(emptyMap()),
)

/** Parsing and complete target validation are separate from the backend's mutating methods. */
internal class ExternalApiService(private val backend: ExternalApiBackend) {
    /** Runs a method, or the [ClusterTuneApi.Method.REQUEST] wrapper whose argument is a whole request object. */
    suspend fun execute(name: String, arg: String?, extras: Map<String, Any?> = emptyMap()): ExternalApiResponse {
        if (name != ClusterTuneApi.Method.REQUEST) return executeMethod(name, arg, extras)
        val request = try {
            parseRequestObject(arg, extras)
        } catch (invalid: IllegalArgumentException) {
            return ExternalApiResponse(false, ClusterTuneApi.ErrorCode.INVALID_ARGUMENT, invalid.message ?: "Invalid request")
        }
        return executeMethod(request.method, request.arg, request.extras)
    }

    private suspend fun executeMethod(name: String, arg: String?, extras: Map<String, Any?>): ExternalApiResponse = try {
        val method = ClusterTuneApiContract.canonicalMethod(name)
        val ifRevision = parseExtras(method ?: name, extras)
        if (method == null) {
            fail(ClusterTuneApi.ErrorCode.UNKNOWN_METHOD, "Unknown method: $name. Methods: ${ClusterTuneApiContract.METHODS.joinToString()}, " +
                "or a resource alone (${ClusterTuneApiContract.SHORTCUTS.keys.joinToString()}) for its read method")
        }
        if ((arg?.length ?: 0) > ClusterTuneApiContract.MAX_REQUEST_CHARS) {
            fail("invalid_argument", "Request is too large")
        }
        val data = when (method) {
            ClusterTuneApi.Method.API_INFO -> {
                requireNoArgument(arg)
                apiInfo()
            }
            ClusterTuneApi.Method.PROFILE_LIST -> {
                requireNoArgument(arg)
                val state = backend.readState()
                buildJsonObject {
                    putAvailability(state)
                    put("profiles", JsonArray(state.displayProfiles.map(::profileJson)))
                }
            }
            ClusterTuneApi.Method.DEVICE_GET -> {
                requireNoArgument(arg)
                capabilitiesJson(backend.readState())
            }
            ClusterTuneApi.Method.STATE_GET -> {
                requireNoArgument(arg)
                val state = backend.readState()
                requireAvailable(state)
                stateJson(state, backend.readContext())
            }
            ClusterTuneApi.Method.TUNING_GET -> {
                requireNoArgument(arg)
                val state = backend.readState()
                requireAvailable(state)
                tuningJson(state, backend.readContext())
            }
            ClusterTuneApi.Method.PROFILE_APPLY -> {
                val query = requireIdentifier(arg, "A profile ID or name is required")
                val state = backend.readState()
                requireAvailable(state)
                applyTarget(state, resolveProfile(state, query), ifRevision)
            }
            ClusterTuneApi.Method.TUNING_SET -> {
                val shortSettings = if (isShortSyntax(arg)) parseShortSettings(arg!!) else null
                val jsonPatch = if (shortSettings == null) parsePatch(arg) else null
                val state = backend.readState()
                requireAvailable(state)
                val patch = shortSettings?.let { shortSettingsToJson(it, cpuSteps(state, forAssignment = false), gpuSteps(state), allowReset = true) }
                    ?: ShortPatch(jsonPatch!!, emptyList())
                val stored = backend.readContext().storedNormal
                val baseRevision = normalRevision(stored)
                if (ifRevision != null && ifRevision != baseRevision) conflict(baseRevision)
                val target = resolvePatch(state, resolveNormalSettings(state, stored), patch.json)
                // A partial update is relative to the saved settings it was built from, so it is
                // always conditional on them, even when the caller supplied no revision.
                applyTarget(state, target, ifRevision ?: baseRevision, patch.adjusted)
            }
            ClusterTuneApi.Method.APP_LIST -> {
                requireNoArgument(arg)
                assignmentsJson(backend.readState(), backend.readContext())
            }
            ClusterTuneApi.Method.APP_SET -> setAssignment(parseAssignment(arg))
            ClusterTuneApi.Method.APP_CLEAR -> {
                val packageName = requirePackageName(requireIdentifier(arg, "A package name is required"))
                buildJsonObject { put("removed", backend.deleteAssignment(packageName)) }
            }
            else -> fail(ClusterTuneApi.ErrorCode.UNKNOWN_METHOD, "Unknown method: $name")
        }
        // Mutations have already happened at this point; never turn their success into a failure.
        if (method !in MUTATIONS && data.toString().length > ClusterTuneApiContract.MAX_RESPONSE_CHARS) {
            fail("response_too_large", "Response exceeds the API size limit")
        }
        ExternalApiResponse(ok = true, code = "ok", data = data)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: ExternalApiFailure) {
        ExternalApiResponse(false, failure.code, failure.message, failure.data)
    } catch (failure: IllegalArgumentException) {
        ExternalApiResponse(false, "invalid_argument", failure.message ?: "Invalid argument")
    } catch (failure: Exception) {
        ExternalApiResponse(false, "operation_failed", failure.message ?: "The operation failed")
    }

    private suspend fun applyTarget(
        state: TunerState,
        target: ExternalApiTarget,
        expectedRevision: String?,
        adjusted: List<ShortAdjustment> = emptyList(),
    ): JsonObject {
        validateTarget(state, target)
        val applied = backend.apply(state, target, expectedRevision)
        return buildJsonObject {
            put("applied", true)
            put("profile", target.profileId?.let { profileIdentity(it, target.profileName) } ?: JsonNull)
            put("cpu", JsonArray(applied.maximums.toSortedMap().map { (id, value) ->
                buildJsonObject { put("id", id); put("max_khz", value) }
            }))
            put("gpu", applied.gpuMaximum?.let { buildJsonObject { put("max_hz", it) } } ?: JsonNull)
            put("revision", applied.revision?.let(::JsonPrimitive) ?: JsonNull)
            if (adjusted.isNotEmpty()) put("adjusted", adjustmentsJson(adjusted))
        }
    }

    private fun resolveProfile(state: TunerState, query: String): ExternalApiTarget {
        val profile = findProfile(state, query)
        return ExternalApiTarget(profile.maxFrequencies, profile.gpuMaxFrequencyHz, profile.controls, profile.id, profile.name)
    }

    /** A profile by ID, name or unique start of a word in its name. */
    private fun findProfile(state: TunerState, query: String): PerformanceProfile {
        val profiles = state.displayProfiles
        return when (val match = matchProfile(query, profiles.map { it.id to it.name })) {
            is ProfileMatch.Found -> profiles.first { it.id == match.id }
            is ProfileMatch.Ambiguous -> throw ExternalApiFailure(
                ClusterTuneApi.ErrorCode.AMBIGUOUS_PROFILE,
                "\"$query\" matches several profiles: ${match.matches.joinToString { it.second }}. Use more of the name or the ID.",
                buildJsonObject { put("matches", JsonArray(match.matches.map { (id, name) -> profileIdentity(id, name) })) },
            )
            ProfileMatch.None -> fail(ClusterTuneApi.ErrorCode.PROFILE_NOT_FOUND,
                "No profile matches \"$query\". Profiles: ${profiles.joinToString { it.name }}")
        }
    }

    private fun resolvePatch(state: TunerState, normal: ResolvedPerformanceTarget, patch: JsonObject): ExternalApiTarget {
        val maximums = normal.values.toMutableMap()
        var controls = normal.controls
        var gpuMaximum = normal.gpuValue.takeIf { state.gpuPolicy != null }
        val requestedMaximums = mutableSetOf<Int>()
        val requestedMinimums = mutableSetOf<Int>()
        var requestedGpu = false
        val policies = state.policies.associateBy { it.id }
        (patch["cpu"] as? JsonArray).orEmpty().forEach { entry ->
            val cpu = entry as JsonObject
            val id = positiveOrZeroInt(cpu.getValue("id"), "CPU id")
            val policy = policies[id] ?: fail("invalid_argument", "Unknown CPU policy: $id")
            if ("max_khz" in cpu) {
                maximums[id] = cpu["max_khz"].stockOrInt("max_khz", policy.observedMaxFreq)
                requestedMaximums += id
            }
            if ("min_khz" in cpu) {
                val minimum = cpu["min_khz"].nullablePositiveInt("min_khz")
                controls = controls.withMinimum(id, minimum)
                if (minimum != null) requestedMinimums += id
            }
            if ("governor" in cpu) controls = controls.withGovernor(id, cpu["governor"].nullableGovernor())
        }
        (patch["gpu"] as? JsonObject)?.let { gpu ->
            val policy = state.gpuPolicy ?: fail("unsupported", "GPU tuning is unavailable")
            if ("max_hz" in gpu) {
                gpuMaximum = gpu["max_hz"].stockOrInt("max_hz", policy.observedMaxFrequencyHz)
                requestedGpu = true
            }
            if ("governor" in gpu) controls = controls.copy(gpuGovernor = gpu["governor"].nullableGovernor())
        }
        return ExternalApiTarget(maximums, gpuMaximum, controls, null, "Manual", requestedMaximums, requestedMinimums, requestedGpu)
    }

    /**
     * Caller-supplied values must be advertised choices. Values inherited from a saved profile or
     * the saved normal settings only need to satisfy the repository's own rules; if they no longer
     * do, the failure is `unsupported` because the caller did not ask for them.
     */
    private fun validateTarget(state: TunerState, target: ExternalApiTarget) {
        val missing = state.policies.map { it.id }.filterNot { it in target.maximums }
        if (missing.isNotEmpty()) fail("unsupported", "No saved maximum for CPU ${missing.joinToString()}; include it in the request")
        state.policies.forEach { policy ->
            val value = target.maximums.getValue(policy.id)
            if (policy.id in target.requestedMaximums) {
                requireArgument(value in validMaximums(policy), "Unsupported maximum for CPU ${policy.id}")
            } else if (value !in policy.supportedFrequencies && value != policy.observedMaxFreq) {
                fail("unsupported", "Saved maximum $value kHz for CPU ${policy.id} is no longer supported; include it in the request")
            }
            if (policy.id in target.requestedMinimums) {
                requireArgument(target.controls.minFrequencies[policy.id] in validMinimums(policy), "Unsupported minimum for CPU ${policy.id}")
            }
        }
        target.gpuMaximum?.let { value ->
            val gpu = state.gpuPolicy ?: fail("unsupported", "GPU tuning is unavailable")
            if (target.requestedGpuMaximum) {
                requireArgument(value in validGpuMaximums(gpu), "Unsupported GPU maximum")
            } else if (value !in gpu.supportedFrequenciesHz && value != gpu.observedMaxFrequencyHz) {
                fail("unsupported", "Saved GPU maximum $value Hz is no longer supported; include it in the request")
            }
        }
        try {
            validateProfileControls(target.controls, state.policies, target.maximums, state.gpuPolicy)
        } catch (invalid: IllegalArgumentException) {
            fail(if (target.profileId != null) "unsupported" else "invalid_argument", invalid.message ?: "Unsupported settings")
        }
    }

    private suspend fun setAssignment(request: AssignmentRequest): JsonObject {
        requireArgument(request.packageName != backend.ownPackageName, "ClusterTune cannot be assigned to itself")
        val label = backend.appLabel(request.packageName)
            ?: fail("invalid_argument", "${request.packageName} is not installed or not visible to ClusterTune")
        val state = backend.readState()
        val context = backend.readContext()
        var adjusted = emptyList<ShortAdjustment>()
        val assignment = when {
            request.profileQuery != null ->
                AppProfileAssignment(request.packageName, label, profileId = findProfile(state, request.profileQuery).id)
            request.autoTuneTargetFps != null -> {
                if (!context.autoTuneEnabled) fail("unsupported", "Auto Tune is disabled in ClusterTune Settings")
                AppProfileAssignment(request.packageName, label, autoTuneTargetFps = request.autoTuneTargetFps)
            }
            request.shortCustom != null -> {
                requireAvailable(state)
                val patch = shortSettingsToJson(request.shortCustom, cpuSteps(state, forAssignment = true), gpuSteps(state), allowReset = false)
                adjusted = patch.adjusted
                customAssignment(state, request.packageName, label, patch.json)
            }
            else -> customAssignment(state, request.packageName, label, request.custom!!)
        }
        if (!backend.saveAssignment(assignment)) fail("operation_failed", "ClusterTune did not store the assignment")
        backend.requestAppDetection()
        return buildJsonObject {
            put("assignment", assignmentJson(assignment, state, context.autoTuneEnabled))
            put("app_detection", appDetectionJson(context))
            if (adjusted.isNotEmpty()) put("adjusted", adjustmentsJson(adjusted))
        }
    }

    private fun customAssignment(state: TunerState, packageName: String, label: String, custom: JsonObject): AppProfileAssignment {
        requireAvailable(state)
        val policies = state.policies.associateBy { it.id }
        val maximums = mutableMapOf<Int, Int>()
        var controls = ProfileControls()
        (custom["cpu"] as? JsonArray).orEmpty().forEach { entry ->
            val cpu = entry as JsonObject
            val id = positiveOrZeroInt(cpu.getValue("id"), "CPU id")
            val policy = policies[id] ?: fail("invalid_argument", "Unknown CPU policy: $id")
            cpu["max_khz"].nullablePositiveInt("max_khz")?.let { value ->
                requireArgument(value in validMaximums(policy) && value in policy.supportedFrequencies,
                    "Unsupported custom maximum for CPU $id")
                maximums[id] = value
            }
            cpu["min_khz"].nullablePositiveInt("min_khz")?.let { value ->
                requireArgument(value in validMinimums(policy), "Unsupported minimum for CPU $id")
                controls = controls.withMinimum(id, value)
            }
            cpu["governor"].nullableGovernor()?.let { controls = controls.withGovernor(id, it) }
        }
        var gpuMaximum: Int? = null
        (custom["gpu"] as? JsonObject)?.let { gpu ->
            val policy = state.gpuPolicy ?: fail("unsupported", "GPU tuning is unavailable")
            gpuMaximum = gpu["max_hz"].nullablePositiveInt("max_hz")?.also { value ->
                requireArgument(value in validGpuMaximums(policy), "Unsupported GPU maximum")
            }
            controls = controls.copy(gpuGovernor = gpu["governor"].nullableGovernor())
        }
        requireArgument(maximums.isNotEmpty() || gpuMaximum != null || !controls.isEmpty, "A custom assignment needs at least one non-null setting")
        validateProfileControls(controls, state.policies, maximums, state.gpuPolicy)
        return AppProfileAssignment(packageName, label, customMaxFrequencies = maximums,
            customGpuMaxFrequencyHz = gpuMaximum, customControls = controls)
    }

    private fun parseExtras(method: String, extras: Map<String, Any?>): String? {
        rejectUnknownKeys(extras.keys, EXTRA_KEYS, "Unsupported extras")
        if (ClusterTuneApi.Extra.API_VERSION in extras) {
            val version = extras[ClusterTuneApi.Extra.API_VERSION]
            if (version !is Int || version != ClusterTuneApi.VERSION) {
                fail("unsupported_version", "Supported API version: ${ClusterTuneApi.VERSION}")
            }
        }
        if (ClusterTuneApi.Extra.IF_REVISION !in extras) return null
        requireArgument(method in ClusterTuneApiContract.TUNING_MUTATIONS, "if_revision applies only to profile.apply and tuning.set")
        val revision = extras[ClusterTuneApi.Extra.IF_REVISION]
        requireArgument(revision is String && REVISION_PATTERN.matches(revision), "if_revision must be a revision from tuning.get")
        return revision as String
    }

    private fun parsePatch(arg: String?): JsonObject {
        val patch = parseObject(arg, "Settings are required: a JSON object or the short form, for example cpu0.max=1800 gpu.max=600MHz")
        rejectUnknownKeys(patch.keys, setOf("cpu", "gpu"), "Unknown settings")
        requireArgument(patch.isNotEmpty(), "At least one CPU or GPU setting is required")
        patch["cpu"]?.let { value -> parseCpuEntries(value) }
        patch["gpu"]?.let { value -> parseGpuEntry(value) }
        return patch
    }

    /**
     * Short form: `PACKAGE PROFILE`, `PACKAGE SETTINGS...` or `PACKAGE autotune=FPS`. A profile
     * name may contain spaces; anything with `=` is a setting.
     */
    private fun parseShortAssignment(arg: String): AssignmentRequest {
        val tokens = arg.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val packageName = requirePackageName(tokens.firstOrNull() ?: fail("invalid_argument", "A package name is required"))
        val rest = tokens.drop(1)
        requireArgument(rest.isNotEmpty(), "After the package, give a profile, settings such as cpu6.max=1800, or autotune=FPS")
        rest.singleOrNull()?.let(AUTO_TUNE::matchEntire)?.let { match ->
            val fps = match.groupValues[1].toIntOrNull()
            requireArgument(fps != null && fps in 1..MAX_TARGET_FPS, "autotune must be between 1 and $MAX_TARGET_FPS")
            return AssignmentRequest(packageName, null, null, fps)
        }
        if (rest.none { '=' in it }) return AssignmentRequest(packageName, rest.joinToString(" "), null, null)
        return AssignmentRequest(packageName, null, null, null, shortCustom = parseShortSettings(rest.joinToString(" ")))
    }

    private fun parseAssignment(arg: String?): AssignmentRequest {
        if (isShortSyntax(arg)) return parseShortAssignment(arg!!)
        val root = parseObject(arg, "An assignment is required: PACKAGE PROFILE, PACKAGE SETTINGS..., PACKAGE autotune=FPS or a JSON object")
        rejectUnknownKeys(root.keys, setOf("package", "profile_id", "custom", "auto_tune"), "Unknown assignment fields")
        val packageName = (root["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: fail("invalid_argument", "package must be a package name")
        requirePackageName(packageName)
        val targets = listOf("profile_id", "custom", "auto_tune").filter { root[it] != null && root[it] != JsonNull }
        requireArgument(targets.size == 1, "Exactly one of profile_id, custom or auto_tune is required")
        val profileQuery = root["profile_id"]?.takeUnless { it == JsonNull }?.let { value ->
            val id = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            requireIdentifier(id, "profile_id must be a profile ID or name")
        }
        val custom = root["custom"]?.takeUnless { it == JsonNull }?.let { value ->
            val custom = value as? JsonObject ?: fail("invalid_argument", "custom must be an object")
            rejectUnknownKeys(custom.keys, setOf("cpu", "gpu"), "Unknown custom settings")
            requireArgument(custom.isNotEmpty(), "custom needs cpu or gpu settings")
            custom["cpu"]?.let { parseCpuEntries(it) }
            custom["gpu"]?.let { parseGpuEntry(it) }
            custom
        }
        val autoTuneFps = root["auto_tune"]?.takeUnless { it == JsonNull }?.let { value ->
            val autoTune = value as? JsonObject ?: fail("invalid_argument", "auto_tune must be an object")
            rejectUnknownKeys(autoTune.keys, setOf("target_fps"), "Unknown auto_tune settings")
            val fps = autoTune["target_fps"]?.let { positiveOrZeroInt(it, "target_fps") }
            requireArgument(fps != null && fps in 1..MAX_TARGET_FPS, "target_fps must be between 1 and $MAX_TARGET_FPS")
            fps!!
        }
        return AssignmentRequest(packageName, profileQuery, custom, autoTuneFps)
    }

    private fun parseCpuEntries(value: JsonElement) {
        val cpus = value as? JsonArray ?: fail("invalid_argument", "cpu must be an array")
        requireArgument(cpus.isNotEmpty() && cpus.size <= 64, "cpu must contain between 1 and 64 policies")
        val seen = mutableSetOf<Int>()
        cpus.forEach { entry ->
            val cpu = entry as? JsonObject ?: fail("invalid_argument", "Each CPU entry must be an object")
            rejectUnknownKeys(cpu.keys, setOf("id", "min_khz", "max_khz", "governor"), "Unknown settings")
            val id = cpu["id"]?.let { positiveOrZeroInt(it, "CPU id") }
                ?: fail("invalid_argument", "Each CPU entry needs an id")
            requireArgument(seen.add(id), "Duplicate CPU policy: $id")
            requireArgument(cpu.size > 1, "CPU $id has no settings")
            if ("min_khz" in cpu) cpu["min_khz"].nullablePositiveInt("min_khz")
            if ("max_khz" in cpu) cpu["max_khz"].nullablePositiveInt("max_khz")
            if ("governor" in cpu) cpu["governor"].nullableGovernor()
        }
    }

    private fun parseGpuEntry(value: JsonElement) {
        val gpu = value as? JsonObject ?: fail("invalid_argument", "gpu must be an object")
        rejectUnknownKeys(gpu.keys, setOf("max_hz", "governor"), "Unknown settings")
        requireArgument(gpu.isNotEmpty(), "gpu has no settings")
        if ("max_hz" in gpu) gpu["max_hz"].nullablePositiveInt("max_hz")
        if ("governor" in gpu) gpu["governor"].nullableGovernor()
    }

    private data class AssignmentRequest(
        val packageName: String,
        /** A profile ID or name. */
        val profileQuery: String?,
        val custom: JsonObject?,
        val autoTuneTargetFps: Int?,
        val shortCustom: List<ShortSetting>? = null,
    )

    private companion object {
        val EXTRA_KEYS = setOf(ClusterTuneApi.Extra.API_VERSION, ClusterTuneApi.Extra.IF_REVISION)
        val MUTATIONS = ClusterTuneApiContract.TUNING_MUTATIONS +
            setOf(ClusterTuneApi.Method.APP_SET, ClusterTuneApi.Method.APP_CLEAR)
        val REVISION_PATTERN = Regex("[0-9a-f]{16}")
        val AUTO_TUNE = Regex("auto_?tune=(\\d{1,4})", RegexOption.IGNORE_CASE)
        const val MAX_TARGET_FPS = 1000
    }
}

internal class ExternalApiFailure(
    val code: String,
    override val message: String,
    val data: JsonObject = JsonObject(emptyMap()),
) : Exception(message)

/**
 * The saved normal settings (`tuning`) that `tuning.set` patches, resolved exactly like the repository's
 * normal-baseline repair: invalid or missing state becomes Stock, and an unset or unsupported
 * GPU value becomes the Stock GPU ceiling.
 */
internal fun resolveNormalSettings(state: TunerState, stored: StoredNormalSettings): ResolvedPerformanceTarget {
    val resolved = resolvePersistedTarget(
        policies = state.policies,
        profiles = state.displayProfiles,
        profileId = stored.profileId,
        values = stored.values,
        gpuValue = stored.gpuMaximum,
        gpuStockFallback = state.gpuPolicy?.observedMaxFrequencyHz,
        controls = stored.controls,
    ) ?: resolveLegacyStockBaseline(state.policies)
    val gpu = state.gpuPolicy?.let { policy ->
        resolved.gpuValue?.takeIf { it in policy.supportedFrequenciesHz || it == policy.observedMaxFrequencyHz }
            ?: policy.observedMaxFrequencyHz
    }
    return resolved.copy(gpuValue = gpu)
}

/** A short, stable identity of the saved normal settings, used for conditional writes. */
internal fun normalRevision(stored: StoredNormalSettings): String {
    val canonical = buildString {
        append("v=").append(stored.values.toSortedMap())
        append(";g=").append(stored.gpuMaximum)
        append(";min=").append(stored.controls.minFrequencies.toSortedMap())
        append(";gov=").append(stored.controls.cpuGovernors.toSortedMap())
        append(";gg=").append(stored.controls.gpuGovernor)
        append(";p=").append(stored.profileId)
    }
    return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
        .take(8).joinToString("") { "%02x".format(it) }
}

internal fun conflict(currentRevision: String?): Nothing = throw ExternalApiFailure(
    "conflict",
    "The saved settings changed. Read tuning.get and retry with its revision.",
    buildJsonObject { put("revision", currentRevision?.let(::JsonPrimitive) ?: JsonNull) },
)

/** Stable public names for the execution methods stored by Settings. */
internal fun publicExecutionMethod(methodId: String?): String? = when (methodId) {
    null -> null
    "pserver-stdout" -> "pserver"
    "root-shell" -> "root"
    else -> methodId
}

internal fun unavailableReason(state: TunerState): String? = when {
    state.isPrivilegedHostAvailable && state.policies.isNotEmpty() -> null
    state.isPrivilegedHostAvailable -> "no_cpu_policies"
    state.privilegedExecutionMethodId == null -> "no_execution_method"
    else -> "host_unavailable"
}

private fun fail(code: String, message: String): Nothing = throw ExternalApiFailure(code, message)
private fun requireArgument(condition: Boolean, message: String) { if (!condition) fail("invalid_argument", message) }
private fun requireNoArgument(arg: String?) = requireArgument(arg == null, "This method takes no argument")
private fun requireIdentifier(arg: String?, message: String): String {
    requireArgument(!arg.isNullOrBlank() && arg.length <= 256, message)
    return arg!!
}
private fun requirePackageName(value: String): String {
    requireArgument(HostTelemetryParsers.isValidPackageName(value), "Invalid package name")
    return value
}
private fun requireAvailable(state: TunerState) {
    val reason = unavailableReason(state) ?: return
    throw ExternalApiFailure(
        "unavailable",
        when (reason) {
            "no_execution_method" -> "No PServer or root execution method is available. Set up ClusterTune first."
            "no_cpu_policies" -> "The privileged host reported no tunable CPU policies."
            else -> "The privileged host could not be reached${state.privilegedHostError?.let { ": $it" } ?: "."}"
        },
        buildJsonObject {
            put("reason", reason)
            put("execution_method", publicExecutionMethod(state.privilegedExecutionMethodId)?.let(::JsonPrimitive) ?: JsonNull)
            put("host_error", state.privilegedHostError?.take(500)?.let(::JsonPrimitive) ?: JsonNull)
        },
    )
}
private fun parseObject(arg: String?, message: String): JsonObject {
    requireArgument(!arg.isNullOrBlank(), message)
    val root = try { Json.parseToJsonElement(arg!!) as? JsonObject } catch (_: IllegalArgumentException) { null }
    return root ?: fail("invalid_argument", "A valid JSON object is required")
}
private fun rejectUnknownKeys(keys: Set<String>, allowed: Set<String>, label: String) {
    requireArgument(keys.all { it in allowed }, "$label: ${(keys - allowed).joinToString()}")
}
private fun positiveOrZeroInt(value: JsonElement, name: String): Int {
    val primitive = value as? JsonPrimitive
    val number = primitive?.takeUnless { it.isString }?.intOrNull
    requireArgument(number != null && number >= 0, "$name must be a non-negative integer")
    return number!!
}
private fun JsonElement?.nullablePositiveInt(name: String): Int? {
    if (this == null || this == JsonNull) return null
    val value = positiveOrZeroInt(this, name)
    requireArgument(value > 0, "$name must be a positive integer or null")
    return value
}
private fun JsonElement?.stockOrInt(name: String, stock: Int): Int = nullablePositiveInt(name) ?: stock
private fun JsonElement?.nullableGovernor(): String? {
    if (this == null || this == JsonNull) return null
    val value = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    requireArgument(value != null && value.matches(Regex("[A-Za-z0-9_-]{1,64}")), "governor must be a name or null for Default")
    return value
}

private fun validMaximums(cpu: CpuPolicyInfo): List<Int> =
    (cpu.supportedFrequencies.filter { it > 0 && it <= cpu.selectableMaxFreq } + cpu.observedMaxFreq).filter { it > 0 }.distinct().sorted()
private fun validMinimums(cpu: CpuPolicyInfo): List<Int> =
    (cpu.supportedFrequencies + cpu.minimumCandidates).filter { it > 0 && it <= cpu.selectableMaxFreq }.distinct().sorted()
private fun stockMinimum(cpu: CpuPolicyInfo): Int? = validMinimums(cpu).firstOrNull()
/** Steps the short syntax snaps to; custom assignment maximums must also be real driver steps. */
private fun cpuSteps(state: TunerState, forAssignment: Boolean): Map<Int, CpuSteps> = state.policies.associate { cpu ->
    val maximums = validMaximums(cpu).let { values -> if (forAssignment) values.filter { it in cpu.supportedFrequencies } else values }
    cpu.id to CpuSteps(maximums, validMinimums(cpu))
}
private fun gpuSteps(state: TunerState): List<Int>? = state.gpuPolicy?.let(::validGpuMaximums)
private fun validGpuMaximums(gpu: GpuPolicyInfo): List<Int> =
    (gpu.supportedFrequenciesHz.filter { it > 0 && it <= gpu.selectableMaxFrequencyHz } + gpu.observedMaxFrequencyHz).filter { it > 0 }.distinct().sorted()
private fun ints(values: List<Int>) = JsonArray(values.map(::JsonPrimitive))
private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
private fun Int?.json(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull
private fun String?.json(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull
private fun profileIdentity(id: String, name: String) = buildJsonObject { put("id", id); put("name", name) }
private fun profileName(state: TunerState, id: String): String =
    state.displayProfiles.firstOrNull { it.id == id }?.name ?: id

private fun JsonObjectBuilder.putAvailability(state: TunerState) {
    put("available", unavailableReason(state) == null)
    put("unavailable_reason", unavailableReason(state).json())
    put("execution_method", publicExecutionMethod(state.privilegedExecutionMethodId).json())
}

private fun apiInfo() = buildJsonObject {
    put("api_version", ClusterTuneApi.VERSION)
    put("methods", strings(ClusterTuneApiContract.METHODS))
    put("shortcuts", buildJsonObject { ClusterTuneApiContract.SHORTCUTS.forEach { (resource, method) -> put(resource, method) } })
    put("request_method", ClusterTuneApi.Method.REQUEST)
    put("cpu_frequency_unit", ClusterTuneApi.CPU_FREQUENCY_UNIT)
    put("gpu_frequency_unit", ClusterTuneApi.GPU_FREQUENCY_UNIT)
    put("extras", strings(listOf(ClusterTuneApi.Extra.API_VERSION, ClusterTuneApi.Extra.IF_REVISION)))
    put("notification_uris", strings(listOf(ClusterTuneApi.URI_STATE, ClusterTuneApi.URI_TUNING, ClusterTuneApi.URI_PROFILE, ClusterTuneApi.URI_APP)))
}

private fun controlsCpuJson(ids: Collection<Int>, maximums: Map<Int, Int>, controls: ProfileControls) =
    JsonArray(ids.sorted().map { id ->
        buildJsonObject {
            put("id", id)
            put("min_khz", controls.minFrequencies[id].json())
            put("max_khz", maximums[id].json())
            put("governor", controls.cpuGovernors[id].json())
        }
    })

private fun profileJson(profile: PerformanceProfile) = buildJsonObject {
    put("id", profile.id)
    put("name", profile.name)
    put("source", profile.source.name.lowercase())
    put("cpu", controlsCpuJson(profile.maxFrequencies.keys, profile.maxFrequencies, profile.controls))
    put("gpu", buildJsonObject {
        put("max_hz", profile.gpuMaxFrequencyHz.json())
        put("governor", profile.controls.gpuGovernor.json())
    })
}

private fun capabilitiesJson(state: TunerState) = buildJsonObject {
    putAvailability(state)
    put("cpu", JsonArray(state.policies.map { cpu -> buildJsonObject {
        put("id", cpu.id)
        put("cores", ints(cpu.cpuIds))
        put("min_khz", ints(validMinimums(cpu)))
        put("max_khz", ints(validMaximums(cpu)))
        put("stock_min_khz", stockMinimum(cpu).json())
        put("stock_max_khz", cpu.observedMaxFreq)
        put("governors", strings(cpu.availableGovernors.takeIf { cpu.governorPath != null }.orEmpty()))
    } }))
    put("gpu", state.gpuPolicy?.let { gpu -> buildJsonObject {
        put("max_hz", ints(validGpuMaximums(gpu)))
        put("stock_max_hz", gpu.observedMaxFrequencyHz)
        put("governors", strings(gpu.availableGovernors.takeIf { gpu.governorPath != null }.orEmpty()))
    } } ?: JsonNull)
}

private fun appDetectionJson(context: ExternalApiContext) = buildJsonObject {
    put("connected", context.appDetectionConnected)
    put("error", context.appDetectionError?.take(500).json())
}

/** What is applied right now and why: `state.get`. */
private fun stateJson(state: TunerState, context: ExternalApiContext) = buildJsonObject {
    val profileId = state.activeDisplayProfileId?.takeUnless {
        it == ProfileStateResolver.MANUAL_PROFILE_ID || state.autoTuneRuntime.active
    }
    put("profile", profileId?.let { profileIdentity(it, state.activeDisplayProfileName ?: it) } ?: JsonNull)
    put("execution_method", publicExecutionMethod(state.privilegedExecutionMethodId).json())
    put("cpu", JsonArray(state.policies.map { cpu -> buildJsonObject {
        put("id", cpu.id)
        put("min_khz", state.actualControls.minFrequencies[cpu.id].json())
        put("max_khz", state.actualValues[cpu.id].json())
        put("governor", state.actualControls.cpuGovernors[cpu.id].json())
        put("requested_min_khz", state.appliedControls.minFrequencies[cpu.id].json())
        put("requested_governor", state.appliedControls.cpuGovernors[cpu.id].json())
    } }))
    put("gpu", state.gpuPolicy?.let { buildJsonObject {
        put("max_hz", state.actualGpuMaxFrequencyHz.json())
        put("governor", state.actualControls.gpuGovernor.json())
        put("requested_governor", state.appliedControls.gpuGovernor.json())
    } } ?: JsonNull)
    put("effective", context.effective?.let { effective -> buildJsonObject {
        put("source", effective.source.name.lowercase())
        put("id", effective.id)
        put("name", effective.name)
        put("packages", strings(effective.contributingPackageNames))
    } } ?: JsonNull)
    put("auto_tune", buildJsonObject {
        put("enabled", context.autoTuneEnabled)
        put("active", state.autoTuneRuntime.active)
        put("target_fps", state.autoTuneRuntime.targetFps.json())
        put("package", state.autoTuneRuntime.packageName.takeIf { state.autoTuneRuntime.active }.json())
        // Diagnostics from the latest session, also after it stops (status "stopped").
        put("status", state.autoTuneRuntime.status?.name?.lowercase().json())
        put("reason", state.autoTuneRuntime.reason?.name?.lowercase().json())
        put("measured_fps", state.autoTuneRuntime.measuredFps?.let(::JsonPrimitive) ?: JsonNull)
        put("frame_backend", state.autoTuneRuntime.frameBackend.json())
        put("message", state.autoTuneRuntime.message?.take(500).json())
    })
    put("app_detection", appDetectionJson(context))
}

/** The saved settings ClusterTune applies and restores, and their revision: `tuning.get`. */
private fun tuningJson(state: TunerState, context: ExternalApiContext) = buildJsonObject {
    val normal = resolveNormalSettings(state, context.storedNormal)
    put("revision", normalRevision(context.storedNormal))
    put("profile", normal.profileId?.takeUnless { it == ProfileStateResolver.MANUAL_PROFILE_ID }
        ?.let { profileIdentity(it, profileName(state, it)) } ?: JsonNull)
    put("cpu", controlsCpuJson(state.policies.map { it.id }, normal.values, normal.controls))
    put("gpu", state.gpuPolicy?.let { buildJsonObject {
        put("max_hz", normal.gpuValue.json())
        put("governor", normal.controls.gpuGovernor.json())
    } } ?: JsonNull)
}

private fun assignmentJson(assignment: AppProfileAssignment, state: TunerState, autoTuneEnabled: Boolean) = buildJsonObject {
    put("package", assignment.packageName)
    put("label", assignment.appLabel)
    put("type", when {
        assignment.isAutoTune -> "auto_tune"
        assignment.isCustom -> "custom"
        else -> "profile"
    })
    put("profile", assignment.profileId?.takeUnless { assignment.isCustom || assignment.isAutoTune }
        ?.let { profileIdentity(it, profileName(state, it)) } ?: JsonNull)
    put("custom", if (assignment.isCustom && !assignment.isAutoTune) buildJsonObject {
        val controls = assignment.customControls
        val ids = assignment.customMaxFrequencies.keys + controls.minFrequencies.keys + controls.cpuGovernors.keys
        put("cpu", controlsCpuJson(ids, assignment.customMaxFrequencies, controls))
        put("gpu", buildJsonObject {
            put("max_hz", assignment.customGpuMaxFrequencyHz.json())
            put("governor", controls.gpuGovernor.json())
        })
    } else JsonNull)
    put("auto_tune", assignment.autoTuneTargetFps?.let { buildJsonObject { put("target_fps", it) } } ?: JsonNull)
    put("active", !assignment.isAutoTune || autoTuneEnabled)
}

private fun assignmentsJson(state: TunerState, context: ExternalApiContext) = buildJsonObject {
    put("auto_tune_enabled", context.autoTuneEnabled)
    put("app_detection", appDetectionJson(context))
    put("assignments", JsonArray(state.appProfileAssignments.sortedBy { it.packageName }
        .map { assignmentJson(it, state, context.autoTuneEnabled) }))
}
