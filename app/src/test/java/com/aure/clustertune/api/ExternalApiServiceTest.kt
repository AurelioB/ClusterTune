package com.aure.clustertune.api

import com.aure.clustertune.autotune.AdaptiveTuneRuntimeState
import com.aure.clustertune.data.StoredNormalSettings
import com.aure.clustertune.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ExternalApiServiceTest {
    private val cpu0 = CpuPolicyInfo(0, "/cpu0", "/cpu0/max", 900, 900, 1200, 300,
        listOf(300, 600, 900), minimumCandidates = listOf(300), governorPath = "/cpu0/gov",
        availableGovernors = listOf("walt", "performance"), currentGovernor = "walt")
    private val cpu4 = cpu0.copy(id = 4, cpuIds = listOf(4, 5))
    private val gpu = GpuPolicyInfo("/gpu", "/gpu/max", currentMaxFrequencyHz = 600,
        selectableMaxFrequencyHz = 900, observedMaxFrequencyHz = 1200,
        supportedFrequenciesHz = listOf(300, 600, 900), governorPath = "/gpu/gov",
        availableGovernors = listOf("simple_ondemand", "performance"), currentGovernor = "simple_ondemand")
    private val range = PerformanceProfile("range", "Example range", mapOf(0 to 900, 4 to 600), ProfileSource.USER,
        gpuMaxFrequencyHz = 600, controls = ProfileControls(mapOf(0 to 600), mapOf(0 to "performance"), "performance"))
    private val stock = ProfileStateResolver.buildStockProfile(listOf(cpu0, cpu4), gpu)!!
    private val initial = TunerState(isLoading = false, isPrivilegedHostAvailable = true,
        privilegedExecutionMethodId = "pserver-stdout",
        policies = listOf(cpu0, cpu4), gpuPolicy = gpu, actualValues = mapOf(0 to 900, 4 to 900),
        actualGpuMaxFrequencyHz = 600, actualControls = ProfileControls(mapOf(0 to 600, 4 to 300),
            mapOf(0 to "performance", 4 to "walt"), "performance"), appliedControls = range.controls,
        displayProfiles = listOf(range, stock), activeDisplayProfileId = "range", activeDisplayProfileName = "Example range")
    private val rangeNormal = StoredNormalSettings(range.maxFrequencies, 600, range.controls, "range")
    private val manualNormal = StoredNormalSettings(mapOf(0 to 600, 4 to 900), 900,
        ProfileControls(mapOf(4 to 300), mapOf(4 to "performance"), "simple_ondemand"), ProfileStateResolver.MANUAL_PROFILE_ID)

    private class Backend(
        var state: TunerState,
        var context: ExternalApiContext = ExternalApiContext(StoredNormalSettings(), null, true, true, null),
    ) : ExternalApiBackend {
        var reads = 0
        val applied = mutableListOf<Pair<ExternalApiTarget, String?>>()
        var failure: Exception? = null
        var readFailure: Exception? = null
        var readback: ExternalApiApplied? = null
        val labels = mutableMapOf("com.example.game" to "Example Game", "com.example.other" to "Other")
        val saved = mutableListOf<AppProfileAssignment>()
        var saveResult = true
        var deleteResult = true
        val deleted = mutableListOf<String>()
        var detectionRequests = 0
        val lastTarget get() = applied.last().first

        override val ownPackageName = "com.aure.clustertune"
        override suspend fun readState(): TunerState { readFailure?.let { throw it }; reads++; return state }
        override suspend fun readContext() = context
        override suspend fun apply(state: TunerState, target: ExternalApiTarget, expectedRevision: String?): ExternalApiApplied {
            failure?.let { throw it }
            applied += target to expectedRevision
            return readback ?: ExternalApiApplied(target.maximums, target.gpuMaximum, "0123456789abcdef")
        }
        override fun appLabel(packageName: String) = labels[packageName]
        override suspend fun saveAssignment(assignment: AppProfileAssignment): Boolean { saved += assignment; return saveResult }
        override suspend fun deleteAssignment(packageName: String): Boolean { deleted += packageName; return deleteResult }
        override fun requestAppDetection() { detectionRequests++ }
    }

    private fun backend(state: TunerState = initial, normal: StoredNormalSettings = rangeNormal, autoTuneEnabled: Boolean = true) =
        Backend(state, ExternalApiContext(normal, null, autoTuneEnabled, true, null))

    private fun JsonObject.obj(key: String) = getValue(key).jsonObject
    private fun JsonObject.arr(key: String) = getValue(key).jsonArray
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonArray.ints() = map { it.jsonPrimitive.int }

    @Test fun `partial update starts from saved normal settings, not live Auto Tune ceilings or process controls`() = runTest {
        // Cold process: no known applied controls; Auto Tune is holding temporary lower ceilings.
        val backend = backend(initial.copy(appliedControls = ProfileControls(), actualValues = mapOf(0 to 300, 4 to 300),
            actualGpuMaxFrequencyHz = 300, autoTuneRuntime = AdaptiveTuneRuntimeState(active = true, targetFps = 60)))
        val response = ExternalApiService(backend).execute("tuning.set", """{"cpu":[{"id":4,"max_khz":900}]}""")
        assertTrue(response.message, response.ok)
        val target = backend.lastTarget
        assertEquals(mapOf(0 to 900, 4 to 900), target.maximums)
        assertEquals(600, target.gpuMaximum)
        assertEquals(range.controls, target.controls)
        assertNull(target.profileId)
    }

    @Test fun `partial update of a manual normal state keeps its other values and controls`() = runTest {
        val backend = backend(normal = manualNormal)
        assertTrue(ExternalApiService(backend).execute("tuning.set", """{"gpu":{"max_hz":300}}""").ok)
        assertEquals(manualNormal.values, backend.lastTarget.maximums)
        assertEquals(300, backend.lastTarget.gpuMaximum)
        assertEquals(manualNormal.controls, backend.lastTarget.controls)
    }

    @Test fun `missing saved normal settings fall back to the Stock baseline`() = runTest {
        val backend = backend(normal = StoredNormalSettings())
        assertTrue(ExternalApiService(backend).execute("tuning.set", """{"cpu":[{"id":0,"governor":"performance"}]}""").ok)
        assertEquals(mapOf(0 to 1200, 4 to 1200), backend.lastTarget.maximums)
        assertEquals(1200, backend.lastTarget.gpuMaximum)
        assertEquals(ProfileControls(cpuGovernors = mapOf(0 to "performance")), backend.lastTarget.controls)
    }

    @Test fun `partial updates are conditional on the saved revision they were built from`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        assertTrue(service.execute("tuning.set", """{"cpu":[{"id":4,"max_khz":900}]}""").ok)
        assertEquals(normalRevision(rangeNormal), backend.applied.last().second)
        assertTrue(service.execute("profile.apply", "range").ok)
        assertNull("profile applies are unconditional unless the caller asks", backend.applied.last().second)
    }

    @Test fun `if_revision rejects stale saved settings and is passed through when current`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        val stale = service.execute("tuning.set", """{"cpu":[{"id":4,"max_khz":900}]}""",
            mapOf("if_revision" to "0000000000000000"))
        assertEquals("conflict", stale.code)
        assertEquals(normalRevision(rangeNormal), stale.data.str("revision"))
        assertTrue(backend.applied.isEmpty())

        val current = normalRevision(rangeNormal)
        assertTrue(service.execute("tuning.set", """{"cpu":[{"id":4,"max_khz":900}]}""", mapOf("if_revision" to current)).ok)
        assertTrue(service.execute("profile.apply", "range", mapOf("if_revision" to current)).ok)
        assertEquals(listOf(current, current), backend.applied.map { it.second })
    }

    @Test fun `extras are validated before any host access`() = runTest {
        val cases = listOf(
            Triple("api.info", mapOf<String, Any?>("api_version" to 2), "unsupported_version"),
            Triple("api.info", mapOf<String, Any?>("api_version" to "1"), "unsupported_version"),
            Triple("api.info", mapOf<String, Any?>("caller_uid" to "0"), "invalid_argument"),
            Triple("state.get", mapOf<String, Any?>("if_revision" to normalRevision(rangeNormal)), "invalid_argument"),
            Triple("profile.apply", mapOf<String, Any?>("if_revision" to "not-a-revision"), "invalid_argument"),
            Triple("profile.apply", mapOf<String, Any?>("if_revision" to 12), "invalid_argument"),
        )
        cases.forEach { (method, extras, code) ->
            val backend = backend()
            val response = ExternalApiService(backend).execute(method, if (method == "profile.apply") "range" else null, extras)
            assertEquals("$method $extras", code, response.code)
            assertEquals(0, backend.reads)
        }
        assertTrue(ExternalApiService(backend()).execute("api.info", null, mapOf("api_version" to 1)).ok)
    }

    @Test fun `Stock maximum preserves explicit lowest floor and only null clears it`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        assertTrue(service.execute("tuning.set", """{"cpu":[{"id":0,"max_khz":null,"min_khz":300}]}""").ok)
        assertEquals(1200, backend.lastTarget.maximums[0])
        assertEquals(300, backend.lastTarget.controls.minFrequencies[0])
        assertTrue(service.execute("tuning.set", """{"cpu":[{"id":0,"min_khz":null,"governor":null}],"gpu":{"governor":null}}""").ok)
        assertFalse(backend.lastTarget.controls.minFrequencies.containsKey(0))
        assertFalse(backend.lastTarget.controls.cpuGovernors.containsKey(0))
        assertNull(backend.lastTarget.controls.gpuGovernor)
    }

    @Test fun `minimum equal to maximum is accepted`() = runTest {
        val backend = backend()
        assertTrue(ExternalApiService(backend).execute("tuning.set", """{"cpu":[{"id":4,"min_khz":600,"max_khz":600}]}""").ok)
        assertEquals(600, backend.lastTarget.controls.minFrequencies[4])
    }

    @Test fun `hidden observed Stock ceiling is advertised and accepted for arbitrary and named requests`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        val caps = service.execute("device.get", null).data.arr("cpu").first().jsonObject
        assertEquals(listOf(300, 600, 900, 1200), caps.arr("max_khz").ints())
        assertTrue(service.execute("tuning.set", """{"cpu":[{"id":0,"max_khz":1200}]}""").ok)
        assertTrue(service.execute("profile.apply", ProfileStateResolver.STOCK_PROFILE_ID).ok)
        assertEquals(mapOf(0 to 1200, 4 to 1200), backend.lastTarget.maximums)
        assertTrue(backend.lastTarget.isStock)
    }

    @Test fun `GPU Stock alias and null maximum select the observed ceiling`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        assertEquals(listOf(300, 600, 900, 1200), service.execute("device.get", null).data.obj("gpu").arr("max_hz").ints())
        assertTrue(service.execute("tuning.set", """{"gpu":{"max_hz":1200}}""").ok)
        assertEquals(1200, backend.lastTarget.gpuMaximum)
        assertTrue(service.execute("tuning.set", """{"gpu":{"max_hz":null}}""").ok)
        assertEquals(1200, backend.lastTarget.gpuMaximum)
    }

    @Test fun `a hidden boost minimum outside advertised choices is rejected before applying`() = runTest {
        val backend = backend(initial.copy(policies = listOf(cpu0.copy(minimumCandidates = listOf(300, 1200)), cpu4)))
        val service = ExternalApiService(backend)
        val cpu = service.execute("device.get", null).data.arr("cpu").first().jsonObject
        assertEquals(listOf(300, 600, 900), cpu.arr("min_khz").ints())
        val response = service.execute("tuning.set", """{"cpu":[{"id":0,"min_khz":1200,"max_khz":null}]}""")
        assertEquals("invalid_argument", response.code)
        assertTrue(backend.applied.isEmpty())
    }

    @Test fun `governors listed without a writable governor path are hidden and rejected`() = runTest {
        val backend = backend(initial.copy(policies = listOf(cpu0.copy(governorPath = null), cpu4)),
            normal = StoredNormalSettings(mapOf(0 to 900, 4 to 900), 600, ProfileControls(), ProfileStateResolver.MANUAL_PROFILE_ID))
        val service = ExternalApiService(backend)
        assertEquals(JsonArray(emptyList()), service.execute("device.get", null).data.arr("cpu").first().jsonObject["governors"])
        assertEquals("invalid_argument", service.execute("tuning.set", """{"cpu":[{"id":0,"governor":"walt"}]}""").code)
        assertTrue(backend.applied.isEmpty())
    }

    @Test fun `invalid saved normal values and an unset GPU resolve like the normal-baseline repair`() = runTest {
        // 700 kHz is no longer a supported bin, so the saved envelope is invalid and repairs to Stock.
        val backend = backend(normal = manualNormal.copy(values = mapOf(0 to 700, 4 to 900), gpuMaximum = null))
        assertTrue(ExternalApiService(backend).execute("tuning.set", """{"cpu":[{"id":4,"max_khz":600}]}""").ok)
        assertEquals(mapOf(0 to 1200, 4 to 600), backend.lastTarget.maximums)
        assertEquals(1200, backend.lastTarget.gpuMaximum)

        val unsetGpu = backend(normal = manualNormal.copy(gpuMaximum = null))
        assertTrue(ExternalApiService(unsetGpu).execute("tuning.set", """{"cpu":[{"id":4,"max_khz":600}]}""").ok)
        assertEquals(1200, unsetGpu.lastTarget.gpuMaximum)
    }

    @Test fun `saved profiles with unsupported or incomplete values are unsupported, not caller errors`() = runTest {
        val partial = range.copy(id = "partial", maxFrequencies = mapOf(0 to 900))
        val stale = range.copy(id = "stale", maxFrequencies = mapOf(0 to 700, 4 to 600))
        val staleGpu = range.copy(id = "stale-gpu", gpuMaxFrequencyHz = 700)
        val badControls = range.copy(id = "bad-controls", controls = ProfileControls(cpuGovernors = mapOf(0 to "powersave")))
        val backend = backend(initial.copy(displayProfiles = listOf(partial, stale, staleGpu, badControls, stock)))
        listOf("partial", "stale", "stale-gpu", "bad-controls").forEach { id ->
            assertEquals(id, "unsupported", ExternalApiService(backend).execute("profile.apply", id).code)
        }
        assertTrue(backend.applied.isEmpty())
    }

    @Test fun `profiles preserve order ranges governor settings sources and stable IDs`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        val data = service.execute("profile.list", null).data
        assertTrue(data.getValue("available").jsonPrimitive.boolean)
        assertEquals(JsonNull, data["unavailable_reason"])
        val profiles = data.arr("profiles").map { it.jsonObject }
        assertEquals(listOf("range", ProfileStateResolver.STOCK_PROFILE_ID), profiles.map { it.str("id") })
        assertEquals(listOf("user", "virtual"), profiles.map { it.str("source") })
        assertEquals(600, profiles.first().arr("cpu").first().jsonObject.int("min_khz"))
        assertTrue(service.execute("profile.apply", "range").ok)
        assertEquals(range.controls, backend.lastTarget.controls)
        assertEquals(range.maxFrequencies, backend.lastTarget.maximums)
        assertEquals("profile_not_found", service.execute("profile.apply", "missing").code)
        assertEquals(1, backend.applied.size)
    }

    @Test fun `mutation responses report host readback and the new revision, not the request`() = runTest {
        val backend = backend().apply { readback = ExternalApiApplied(mapOf(0 to 600, 4 to 300), 300, "fedcba9876543210") }
        val service = ExternalApiService(backend)
        val applied = service.execute("profile.apply", "range").data
        assertTrue(applied.getValue("applied").jsonPrimitive.boolean)
        assertEquals("range", applied.obj("profile").str("id"))
        assertEquals("Example range", applied.obj("profile").str("name"))
        assertEquals(listOf(600, 300), applied.arr("cpu").map { it.jsonObject.int("max_khz") })
        assertEquals(300, applied.obj("gpu").int("max_hz"))
        assertEquals("fedcba9876543210", applied.str("revision"))
        assertEquals(JsonNull, service.execute("tuning.set", """{"cpu":[{"id":4,"max_khz":900}]}""").data["profile"])
    }

    @Test fun `current values distinguish effective floors and governors from requested overrides`() = runTest {
        val backend = backend(initial.copy(actualControls = initial.actualControls.copy(minFrequencies = mapOf(0 to 900, 4 to 300))))
        val data = ExternalApiService(backend).execute("state.get", null).data
        val cpu = data.arr("cpu").first().jsonObject
        assertEquals(900, cpu.int("min_khz"))
        assertEquals(600, cpu.int("requested_min_khz"))
        assertEquals("performance", cpu.str("requested_governor"))
        assertEquals("range", data.obj("profile").str("id"))
        assertEquals("pserver", data.str("execution_method"))
        backend.state = initial.copy(activeDisplayProfileId = ProfileStateResolver.MANUAL_PROFILE_ID)
        assertEquals(JsonNull, ExternalApiService(backend).execute("state.get", null).data["profile"])
        backend.state = initial.copy(autoTuneRuntime = AdaptiveTuneRuntimeState(active = true, packageName = "com.example.game", targetFps = 60,
            status = com.aure.clustertune.autotune.AdaptiveTuneStatus.WAITING_FOR_FRAMES,
            reason = com.aure.clustertune.autotune.AdaptiveTuneReason.FRAME_DATA_STALE, measuredFps = 59.5,
            frameBackend = "surfaceflinger-latency", message = "No fresh frames"))
        val automatic = ExternalApiService(backend).execute("state.get", null).data
        assertEquals(JsonNull, automatic["profile"])
        assertTrue(automatic.obj("auto_tune").getValue("active").jsonPrimitive.boolean)
        val autoTune = automatic.obj("auto_tune")
        assertEquals("com.example.game", autoTune.str("package"))
        assertEquals("waiting_for_frames", autoTune.str("status"))
        assertEquals("frame_data_stale", autoTune.str("reason"))
        assertEquals(59.5, autoTune.getValue("measured_fps").jsonPrimitive.double, 0.0)
        assertEquals("surfaceflinger-latency", autoTune.str("frame_backend"))
        assertEquals("No fresh frames", autoTune.str("message"))
    }

    @Test fun `tuning reports the saved settings and state reports the owner and automation status`() = runTest {
        val backend = Backend(initial, ExternalApiContext(manualNormal,
            EffectiveProfileState("app:com.example.game", "Example Game", EffectiveProfileSource.APP, listOf("com.example.game")),
            autoTuneEnabled = false, appDetectionConnected = false, appDetectionError = "App detection did not respond"))
        val tuning = ExternalApiService(backend).execute("tuning.get", null).data
        assertEquals(normalRevision(manualNormal), tuning.str("revision"))
        assertEquals(JsonNull, tuning["profile"])
        assertEquals(listOf(600, 900), tuning.arr("cpu").map { it.jsonObject.int("max_khz") })
        assertEquals(300, tuning.arr("cpu")[1].jsonObject.int("min_khz"))
        assertEquals("performance", tuning.arr("cpu")[1].jsonObject.str("governor"))
        assertEquals(900, tuning.obj("gpu").int("max_hz"))
        assertEquals("simple_ondemand", tuning.obj("gpu").str("governor"))
        val state = ExternalApiService(backend).execute("state.get", null).data
        assertFalse("saved settings live in tuning.get", "normal" in state)
        val effective = state.obj("effective")
        assertEquals("app", effective.str("source"))
        assertEquals(listOf("com.example.game"), effective.arr("packages").map { it.jsonPrimitive.content })
        assertFalse(state.obj("auto_tune").getValue("enabled").jsonPrimitive.boolean)
        assertFalse(state.obj("app_detection").getValue("connected").jsonPrimitive.boolean)
        assertEquals("App detection did not respond", state.obj("app_detection").str("error"))
        backend.context = backend.context.copy(storedNormal = rangeNormal)
        assertEquals("range", ExternalApiService(backend).execute("tuning", null).data.obj("profile").str("id"))
    }

    @Test fun `a bare resource name runs its read method and unknown names list the valid ones`() = runTest {
        mapOf("state" to "state.get", "tuning" to "tuning.get", "profile" to "profile.list", "app" to "app.list",
            "device" to "device.get", "api" to "api.info").forEach { (shortcut, method) ->
            assertEquals(shortcut, ExternalApiService(backend()).execute(method, null).data,
                ExternalApiService(backend()).execute(shortcut, null).data)
        }
        val unknown = ExternalApiService(backend()).execute("profiles", null)
        assertEquals("unknown_method", unknown.code)
        assertTrue(unknown.message!!.contains("profile.list"))
        assertEquals("if_revision applies to tuning writes only", "invalid_argument",
            ExternalApiService(backend()).execute("tuning", null, mapOf("if_revision" to normalRevision(rangeNormal))).code)
    }

    @Test fun `invalid settings never invoke the mutating backend`() = runTest {
        val invalid = listOf(
            """{"cpu":[{"id":0,"max_khz":700}]}""",
            """{"cpu":[{"id":0,"min_khz":700}]}""",
            """{"cpu":[{"id":0,"min_khz":900,"max_khz":600}]}""",
            """{"cpu":[{"id":0,"governor":"powersave"}]}""",
            """{"cpu":[{"id":99,"max_khz":600}]}""",
            """{"gpu":{"max_hz":700}}""",
            """{"gpu":{"governor":"missing"}}""",
            """{"cpu":[{"id":0,"max_khz":-1}]}""",
            """{"cpu":[{"id":0,"max_khz":2147483648}]}""",
            """{"cpu":[{"id":0,"max_khz":"600"}]}""",
            """{"cpu":[{"id":0,"max_khz":600.0}]}""",
        )
        invalid.forEach { request ->
            val backend = backend()
            val response = ExternalApiService(backend).execute("tuning.set", request)
            assertEquals(request, "invalid_argument", response.code)
            assertTrue(request, backend.applied.isEmpty())
        }
    }

    @Test fun `malformed or unknown fields fail before even connecting to the host`() = runTest {
        val malformed = listOf(null, "", "{", "[]", "null", "{}", """{"cpu":null}""", """{"cpu":[]}""",
            """{"cpu":[{"id":0}]}""", """{"cpu":[{"id":0,"min_khz":300},{"id":0,"max_khz":600}]}""",
            """{"cpu":[{"id":0,"bogus":300}]}""", """{"gpu":{"min_hz":300}}""",
            """{"max_khz":900}""", """{"cpu":[{"id":0,"governor":"performance; reboot"}]}""")
        malformed.forEach { request ->
            val backend = backend()
            val response = ExternalApiService(backend).execute("tuning.set", request)
            assertEquals(request, "invalid_argument", response.code)
            assertEquals(request, 0, backend.reads)
            assertTrue(backend.applied.isEmpty())
        }
    }

    @Test fun `unavailable responses explain why and discovery stays read only`() = runTest {
        val noMethod = backend(initial.copy(isPrivilegedHostAvailable = false, privilegedExecutionMethodId = null))
        val service = ExternalApiService(noMethod)
        assertTrue(service.execute("api.info", null).ok)
        assertEquals(0, noMethod.reads)
        val profiles = service.execute("profile.list", null).data
        assertFalse(profiles.getValue("available").jsonPrimitive.boolean)
        assertEquals("no_execution_method", profiles.str("unavailable_reason"))
        assertEquals("no_execution_method", service.execute("device.get", null).data.str("unavailable_reason"))
        val current = service.execute("state.get", null)
        assertEquals("unavailable", current.code)
        assertEquals("no_execution_method", current.data.str("reason"))
        assertEquals("unavailable", service.execute("profile.apply", "range").code)
        assertTrue(noMethod.applied.isEmpty())

        val hostDown = ExternalApiService(backend(initial.copy(isPrivilegedHostAvailable = false,
            privilegedExecutionMethodId = "root-shell", privilegedHostError = "su denied")))
        val down = hostDown.execute("tuning.set", """{"cpu":[{"id":0,"max_khz":600}]}""")
        assertEquals("host_unavailable", down.data.str("reason"))
        assertEquals("root", down.data.str("execution_method"))
        assertEquals("su denied", down.data.str("host_error"))

        val noPolicies = ExternalApiService(backend(initial.copy(policies = emptyList())))
        assertEquals("no_cpu_policies", noPolicies.execute("state.get", null).data.str("reason"))
    }

    @Test fun `GPU requests are rejected when GPU support is absent`() = runTest {
        val backend = backend(initial.copy(gpuPolicy = null, actualGpuMaxFrequencyHz = null,
            appliedControls = ProfileControls(), actualControls = ProfileControls()),
            normal = StoredNormalSettings(mapOf(0 to 900, 4 to 900), null, ProfileControls(), ProfileStateResolver.MANUAL_PROFILE_ID))
        val service = ExternalApiService(backend)
        assertEquals(JsonNull, service.execute("device.get", null).data["gpu"])
        assertEquals("unsupported", service.execute("tuning.set", """{"gpu":{"max_hz":300}}""").code)
        assertTrue(service.execute("tuning.set", """{"cpu":[{"id":0,"max_khz":600}]}""").ok)
        assertNull(backend.lastTarget.gpuMaximum)
    }

    @Test fun `unknown method unexpected arguments and oversize requests do not touch the host`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        assertEquals("unknown_method", service.execute("reboot", null).code)
        assertEquals("invalid_argument", service.execute("state.get", "unexpected").code)
        assertEquals("invalid_argument", service.execute("app.list", "unexpected").code)
        assertEquals("invalid_argument", service.execute("profile.apply", "").code)
        assertEquals("invalid_argument", service.execute("tuning.set", " ".repeat(32_769)).code)
        assertEquals(0, backend.reads)
    }

    @Test fun `oversize read responses fail explicitly`() = runTest {
        val many = (0 until 600).map { index -> range.copy(id = "p$index", name = "x".repeat(400)) }
        val response = ExternalApiService(backend(initial.copy(displayProfiles = many))).execute("profile.list", null)
        assertEquals("response_too_large", response.code)
    }

    @Test fun `backend failures are reported instead of successful applies`() = runTest {
        val backend = backend().apply { failure = ExternalApiFailure("apply_failed", "Readback did not match") }
        val response = ExternalApiService(backend).execute("profile.apply", "range")
        assertFalse(response.ok)
        assertEquals("apply_failed", response.code)
        assertEquals("Readback did not match", response.message)
    }

    @Test fun `unexpected exceptions become operation_failed and cancellation propagates`() = runTest {
        val backend = backend().apply { readFailure = IllegalStateException("DataStore unavailable") }
        val response = ExternalApiService(backend).execute("profile.list", null)
        assertEquals("operation_failed", response.code)
        assertEquals("DataStore unavailable", response.message)
        backend.readFailure = CancellationException("caller went away")
        try {
            ExternalApiService(backend).execute("profile.list", null)
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun `profile assignment is stored with the installed label and starts app detection`() = runTest {
        val backend = backend()
        val response = ExternalApiService(backend).execute("app.set", """{"package":"com.example.game","profile_id":"range"}""")
        assertTrue(response.message, response.ok)
        assertEquals(AppProfileAssignment("com.example.game", "Example Game", profileId = "range"), backend.saved.single())
        assertEquals(1, backend.detectionRequests)
        val assignment = response.data.obj("assignment")
        assertEquals("profile", assignment.str("type"))
        assertEquals("Example range", assignment.obj("profile").str("name"))
        assertTrue(response.data.obj("app_detection").getValue("connected").jsonPrimitive.boolean)
    }

    @Test fun `Auto Tune assignments require the experimental setting and a sane target`() = runTest {
        val disabled = backend(autoTuneEnabled = false)
        assertEquals("unsupported", ExternalApiService(disabled)
            .execute("app.set", """{"package":"com.example.game","auto_tune":{"target_fps":60}}""").code)
        assertTrue(disabled.saved.isEmpty())

        val enabled = backend()
        val service = ExternalApiService(enabled)
        assertTrue(service.execute("app.set", """{"package":"com.example.game","auto_tune":{"target_fps":60}}""").ok)
        assertEquals(60, enabled.saved.single().autoTuneTargetFps)
        listOf(0, 1001).forEach { fps ->
            assertEquals("invalid_argument", service.execute("app.set",
                """{"package":"com.example.game","auto_tune":{"target_fps":$fps}}""").code)
        }
        assertEquals(1, enabled.saved.size)
    }

    @Test fun `custom assignments are validated exactly before storing`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        val ok = service.execute("app.set", """{"package":"com.example.game","custom":{
            "cpu":[{"id":0,"max_khz":600,"min_khz":300,"governor":"performance"},{"id":4,"max_khz":null}],
            "gpu":{"max_hz":600,"governor":null}}}""")
        assertTrue(ok.message, ok.ok)
        val saved = backend.saved.single()
        assertEquals(mapOf(0 to 600), saved.customMaxFrequencies)
        assertEquals(600, saved.customGpuMaxFrequencyHz)
        assertEquals(ProfileControls(mapOf(0 to 300), mapOf(0 to "performance")), saved.customControls)
        assertEquals("custom", ok.data.obj("assignment").str("type"))

        val invalid = listOf(
            """{"package":"com.example.game","custom":{"cpu":[{"id":0,"max_khz":1200}]}}""", // Stock alias is not a custom value
            """{"package":"com.example.game","custom":{"cpu":[{"id":0,"max_khz":700}]}}""",
            """{"package":"com.example.game","custom":{"cpu":[{"id":0,"governor":"powersave"}]}}""",
            """{"package":"com.example.game","custom":{"cpu":[{"id":0,"min_khz":900,"max_khz":600}]}}""",
            """{"package":"com.example.game","custom":{"cpu":[{"id":0,"max_khz":null}]}}""",
            """{"package":"com.example.game","custom":{"gpu":{"max_hz":700}}}""",
        )
        invalid.forEach { request -> assertEquals(request, "invalid_argument", service.execute("app.set", request).code) }
        assertEquals(1, backend.saved.size)

        val offline = backend(initial.copy(isPrivilegedHostAvailable = false))
        assertEquals("unavailable", ExternalApiService(offline)
            .execute("app.set", """{"package":"com.example.game","custom":{"cpu":[{"id":0,"max_khz":600}]}}""").code)
    }

    @Test fun `assignment requests reject bad packages, ambiguous targets and unknown profiles`() = runTest {
        val cases = mapOf(
            """{"package":"com.example.missing","profile_id":"range"}""" to "invalid_argument",
            """{"package":"com.aure.clustertune","profile_id":"range"}""" to "invalid_argument",
            """{"package":"not a package","profile_id":"range"}""" to "invalid_argument",
            """{"package":"com.example.game"}""" to "invalid_argument",
            """{"package":"com.example.game","profile_id":"range","auto_tune":{"target_fps":60}}""" to "invalid_argument",
            """{"package":"com.example.game","profile_id":"range","label":"spoofed"}""" to "invalid_argument",
            """{"package":"com.example.game","profile_id":"missing"}""" to "profile_not_found",
            "[]" to "invalid_argument",
        )
        cases.forEach { (request, code) ->
            val backend = backend()
            assertEquals(request, code, ExternalApiService(backend).execute("app.set", request).code)
            assertTrue(request, backend.saved.isEmpty())
        }
        val refused = backend().apply { saveResult = false }
        assertEquals("operation_failed", ExternalApiService(refused)
            .execute("app.set", """{"package":"com.example.game","profile_id":"range"}""").code)
        assertEquals(0, refused.detectionRequests)
    }

    @Test fun `assignments list every type and mark Auto Tune inactive when the setting is off`() = runTest {
        val assignments = listOf(
            AppProfileAssignment("com.example.other", "Other", autoTuneTargetFps = 45),
            AppProfileAssignment("com.example.game", "Example Game", profileId = "range"),
            AppProfileAssignment("com.example.custom", "Custom", customMaxFrequencies = mapOf(4 to 600),
                customControls = ProfileControls(gpuGovernor = "performance")),
        )
        val data = ExternalApiService(backend(initial.copy(appProfileAssignments = assignments), autoTuneEnabled = false))
            .execute("app.list", null).data
        assertFalse(data.getValue("auto_tune_enabled").jsonPrimitive.boolean)
        val listed = data.arr("assignments").map { it.jsonObject }
        assertEquals(listOf("com.example.custom", "com.example.game", "com.example.other"), listed.map { it.str("package") })
        assertEquals(listOf("custom", "profile", "auto_tune"), listed.map { it.str("type") })
        assertEquals(listOf(true, true, false), listed.map { it.getValue("active").jsonPrimitive.boolean })
        assertEquals(600, listed[0].obj("custom").arr("cpu").single().jsonObject.int("max_khz"))
        assertEquals("performance", listed[0].obj("custom").obj("gpu").str("governor"))
        assertEquals(45, listed[2].obj("auto_tune").int("target_fps"))
    }

    @Test fun `clearing an assignment is idempotent and validates the package`() = runTest {
        val backend = backend()
        val service = ExternalApiService(backend)
        assertTrue(service.execute("app.clear", "com.example.game").data.getValue("removed").jsonPrimitive.boolean)
        backend.deleteResult = false
        val again = service.execute("app.clear", "com.example.game")
        assertTrue(again.ok)
        assertFalse(again.data.getValue("removed").jsonPrimitive.boolean)
        assertEquals("invalid_argument", service.execute("app.clear", null).code)
        assertEquals("invalid_argument", service.execute("app.clear", "bad package").code)
        assertEquals(listOf("com.example.game", "com.example.game"), backend.deleted)
    }

    @Test fun `revisions are stable across map order and change with every saved field`() {
        val base = StoredNormalSettings(linkedMapOf(0 to 600, 4 to 900), 600,
            ProfileControls(linkedMapOf(0 to 300, 4 to 600), linkedMapOf(0 to "walt"), "performance"), "range")
        val reordered = base.copy(values = linkedMapOf(4 to 900, 0 to 600),
            controls = base.controls.copy(minFrequencies = linkedMapOf(4 to 600, 0 to 300)))
        assertEquals(normalRevision(base), normalRevision(reordered))
        assertTrue(Regex("[0-9a-f]{16}").matches(normalRevision(base)))
        listOf(
            base.copy(values = mapOf(0 to 600, 4 to 600)),
            base.copy(gpuMaximum = 900),
            base.copy(controls = base.controls.copy(minFrequencies = mapOf(0 to 300))),
            base.copy(controls = base.controls.copy(cpuGovernors = emptyMap())),
            base.copy(controls = base.controls.copy(gpuGovernor = null)),
            base.copy(profileId = ProfileStateResolver.MANUAL_PROFILE_ID),
        ).forEach { changed -> assertNotEquals(changed.toString(), normalRevision(base), normalRevision(changed)) }
    }

    @Test fun `profiles can be applied by name or a unique word, and ambiguity is never guessed`() = runTest {
        listOf("example", "Example Range", "range", "ran").forEach { query ->
            val backend = backend()
            val response = ExternalApiService(backend).execute("profile.apply", query)
            assertTrue(query, response.ok)
            assertEquals(query, "range", backend.lastTarget.profileId)
        }
        val other = range.copy(id = "other", name = "Example other")
        val ambiguous = backend(initial.copy(displayProfiles = listOf(range, other, stock)))
        val response = ExternalApiService(ambiguous).execute("profile.apply", "example")
        assertEquals("ambiguous_profile", response.code)
        assertEquals(listOf("range", "other"), response.data.arr("matches").map { it.jsonObject.str("id") })
        assertTrue(ambiguous.applied.isEmpty())
        assertEquals("profile_not_found", ExternalApiService(backend()).execute("profile.apply", "turbo").code)
    }

    @Test fun `short settings snap to supported steps, report each move and patch the saved normal settings`() = runTest {
        val backend = backend()
        val response = ExternalApiService(backend).execute("tuning.set", "cpu4.max=700kHz gpu.max=650Hz cpu.gov=walt cpu0.min=400kHz")
        assertTrue(response.message, response.ok)
        val target = backend.lastTarget
        assertEquals(mapOf(0 to 900, 4 to 600), target.maximums)
        assertEquals(600, target.gpuMaximum)
        assertEquals(mapOf(0 to "walt", 4 to "walt"), target.controls.cpuGovernors)
        assertEquals(600, target.controls.minFrequencies[0])
        assertEquals("performance", target.controls.gpuGovernor)
        assertEquals(
            listOf("cpu0.min" to 600, "cpu4.max" to 600, "gpu.max" to 600),
            response.data.arr("adjusted").map { it.jsonObject.let { a -> a.str("setting") to (a["applied_khz"] ?: a["applied_hz"])!!.jsonPrimitive.int } },
        )
        val stockMax = backend().also { ExternalApiService(it).execute("tuning.set", "cpu0.max=stock") }
        assertEquals(1200, stockMax.lastTarget.maximums[0])
        assertFalse(ExternalApiService(backend()).execute("tuning.set", "cpu0.max=900kHz").data.containsKey("adjusted"))
    }

    @Test fun `malformed short settings fail before the host is touched`() = runTest {
        listOf("cpu0.max=fast", "cpu0.speed=1", "gpu.min=300").forEach { request ->
            val backend = backend()
            assertEquals(request, "invalid_argument", ExternalApiService(backend).execute("tuning.set", request).code)
            assertEquals(request, 0, backend.reads)
        }
    }

    @Test fun `short assignments take a profile name, settings or an Auto Tune target`() = runTest {
        val byName = backend()
        assertTrue(ExternalApiService(byName).execute("app.set", "com.example.game example").ok)
        assertEquals("range", byName.saved.single().profileId)

        val custom = backend()
        val response = ExternalApiService(custom).execute("app.set", "com.example.game cpu4.max=700kHz cpu0.gov=walt")
        assertTrue(response.message, response.ok)
        assertEquals(mapOf(4 to 600), custom.saved.single().customMaxFrequencies)
        assertEquals(mapOf(0 to "walt"), custom.saved.single().customControls.cpuGovernors)
        assertEquals("cpu4.max", response.data.arr("adjusted").single().jsonObject.str("setting"))

        val autoTune = backend()
        assertTrue(ExternalApiService(autoTune).execute("app.set", "com.example.game autotune=60").ok)
        assertEquals(60, autoTune.saved.single().autoTuneTargetFps)

        listOf("com.example.game", "com.example.game cpu0.max=stock", "com.example.game autotune=0", "bad! example").forEach { request ->
            val backend = backend()
            assertEquals(request, "invalid_argument", ExternalApiService(backend).execute("app.set", request).code)
            assertTrue(request, backend.saved.isEmpty())
        }
    }

    @Test fun `a request object runs exactly like method, arg and extras`() = runTest {
        val revision = normalRevision(rangeNormal)
        val viaObject = backend()
        val response = ExternalApiService(viaObject).execute("request",
            """{"method":"tuning.set","arg":"cpu4.max=700kHz","if_revision":"$revision","api_version":1}""")
        assertTrue(response.message, response.ok)
        val viaFields = backend()
        ExternalApiService(viaFields).execute("tuning.set", "cpu4.max=700kHz", mapOf("if_revision" to revision))
        assertEquals(viaFields.applied, viaObject.applied)
        assertEquals("cpu4.max", response.data.arr("adjusted").single().jsonObject.str("setting"))

        // profile.apply hands if_revision to the backend, which compares it under the apply lock.
        val profile = backend()
        assertTrue(ExternalApiService(profile).execute("request", """{"method":"profile.apply","arg":"example","if_revision":"0000000000000000"}""").ok)
        assertEquals("range" to "0000000000000000", profile.lastTarget.profileId to profile.applied.last().second)
        assertEquals(ExternalApiService(backend()).execute("tuning", null).data,
            ExternalApiService(backend()).execute("request", """{"method":"tuning"}""").data)
    }

    @Test fun `a request object can carry JSON settings as an object`() = runTest {
        val backend = backend()
        val response = ExternalApiService(backend).execute("request", """{"method":"tuning.set","arg":{"cpu":[{"id":4,"max_khz":600}]}}""")
        assertTrue(response.message, response.ok)
        assertEquals(600, backend.lastTarget.maximums[4])
    }

    @Test fun `malformed request objects fail before the host is touched`() = runTest {
        listOf(
            null, "", "[]", "{", """{"arg":"medium"}""", """{"method":7}""", """{"method":"request","arg":"{}"}""",
            """{"method":"profile.apply","arg":"medium","label":"x"}""", """{"method":"profile.apply","arg":{"id":"medium"}}""",
            """{"method":"tuning.set","arg":["cpu0.max=1"]}""", """{"method":"profile.apply","arg":"medium","if_revision":7}""",
        ).forEach { request ->
            val backend = backend()
            assertEquals(request, "invalid_argument", ExternalApiService(backend).execute("request", request).code)
            assertEquals(request, 0, backend.reads)
        }
        val outerRevision = backend()
        assertEquals("if_revision belongs inside the object", "invalid_argument", ExternalApiService(outerRevision)
            .execute("request", """{"method":"profile.apply","arg":"example"}""", mapOf("if_revision" to normalRevision(rangeNormal))).code)
        assertEquals("unsupported_version", ExternalApiService(backend()).execute("request", """{"method":"api","api_version":2}""").code)
        assertEquals("unknown_method", ExternalApiService(backend()).execute("request", """{"method":"nope"}""").code)
        assertEquals("request", ExternalApiService(backend()).execute("api", null).data.str("request_method"))
    }
}
