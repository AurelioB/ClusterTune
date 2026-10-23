package com.aure.clustertune.api

import com.aure.clustertune.autotune.AdaptiveTuneRuntimeState
import com.aure.clustertune.model.*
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
        policies = listOf(cpu0, cpu4), gpuPolicy = gpu, actualValues = mapOf(0 to 900, 4 to 900),
        actualGpuMaxFrequencyHz = 600, actualControls = ProfileControls(mapOf(0 to 600, 4 to 300),
            mapOf(0 to "performance", 4 to "walt"), "performance"), appliedControls = range.controls,
        displayProfiles = listOf(range, stock), activeDisplayProfileId = "range", activeDisplayProfileName = "Example range")

    private class Backend(var state: TunerState) : ExternalApiBackend {
        var reads = 0
        val applied = mutableListOf<ExternalApiTarget>()
        var failure: Exception? = null
        override suspend fun readState(): TunerState { reads++; return state }
        override suspend fun apply(state: TunerState, target: ExternalApiTarget): ExternalApiApplied {
            failure?.let { throw it }
            applied += target
            return ExternalApiApplied(target.maximums, target.gpuMaximum)
        }
    }

    @Test fun `partial CPU update preserves other maxima GPU and requested controls`() = runTest {
        val backend = Backend(initial)
        val response = ExternalApiService(backend).execute("set_values", """{"cpu":[{"id":4,"max_khz":600}]}""")
        assertTrue(response.message, response.ok)
        val target = backend.applied.single()
        assertEquals(mapOf(0 to 900, 4 to 600), target.maximums)
        assertEquals(600, target.gpuMaximum)
        assertEquals(range.controls, target.controls)
        assertNull(target.profileId)
    }

    @Test fun `Stock maximum preserves explicit lowest floor and only null clears it`() = runTest {
        val backend = Backend(initial)
        val service = ExternalApiService(backend)
        assertTrue(service.execute("set_values", """{"cpu":[{"id":0,"max_khz":null,"min_khz":300}]}""").ok)
        assertEquals(1200, backend.applied.last().maximums[0])
        assertEquals(300, backend.applied.last().controls.minFrequencies[0])
        assertTrue(service.execute("set_values", """{"cpu":[{"id":0,"min_khz":null,"governor":null}],"gpu":{"governor":null}}""").ok)
        assertFalse(backend.applied.last().controls.minFrequencies.containsKey(0))
        assertFalse(backend.applied.last().controls.cpuGovernors.containsKey(0))
        assertNull(backend.applied.last().controls.gpuGovernor)
    }

    @Test fun `hidden observed Stock ceiling is advertised and accepted for arbitrary and named requests`() = runTest {
        val backend = Backend(initial)
        val service = ExternalApiService(backend)
        val caps = service.execute("get_capabilities", null).data["cpu"]!!.jsonArray.first().jsonObject
        assertEquals(listOf(300, 600, 900, 1200), caps["max_khz"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertTrue(service.execute("set_values", """{"cpu":[{"id":0,"max_khz":1200}]}""").ok)
        assertTrue(service.execute("apply_profile", ProfileStateResolver.STOCK_PROFILE_ID).ok)
        assertEquals(mapOf(0 to 1200, 4 to 1200), backend.applied.last().maximums)
        assertTrue(backend.applied.last().isStock)
    }

    @Test fun `a hidden boost minimum outside advertised choices is rejected before applying`() = runTest {
        val backend = Backend(initial.copy(policies = listOf(cpu0.copy(minimumCandidates = listOf(300, 1200)), cpu4)))
        val service = ExternalApiService(backend)
        val cpu = service.execute("get_capabilities", null).data["cpu"]!!.jsonArray.first().jsonObject
        assertEquals(listOf(300, 600, 900), cpu["min_khz"]!!.jsonArray.map { it.jsonPrimitive.int })
        val response = service.execute("set_values", """{"cpu":[{"id":0,"min_khz":1200,"max_khz":null}]}""")
        assertEquals("invalid_argument", response.code)
        assertTrue(backend.applied.isEmpty())
    }

    @Test fun `profiles preserve ranges governor settings and stable IDs`() = runTest {
        val backend = Backend(initial)
        val service = ExternalApiService(backend)
        val profiles = service.execute("list_profiles", null).data["profiles"]!!.jsonArray
        assertEquals("range", profiles.first().jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(600, profiles.first().jsonObject["cpu"]!!.jsonArray.first().jsonObject["min_khz"]!!.jsonPrimitive.int)
        assertTrue(service.execute("apply_profile", "range").ok)
        assertEquals(range.controls, backend.applied.single().controls)
        assertEquals(range.maxFrequencies, backend.applied.single().maximums)
        assertEquals("profile_not_found", service.execute("apply_profile", "missing").code)
        assertEquals(1, backend.applied.size)
    }

    @Test fun `current values distinguish effective floors and governors from requested overrides`() = runTest {
        val backend = Backend(initial.copy(actualControls = initial.actualControls.copy(minFrequencies = mapOf(0 to 900, 4 to 300))))
        val data = ExternalApiService(backend).execute("get_current", null).data
        val cpu = data["cpu"]!!.jsonArray.first().jsonObject
        assertEquals(900, cpu["min_khz"]!!.jsonPrimitive.int)
        assertEquals(600, cpu["requested_min_khz"]!!.jsonPrimitive.int)
        assertEquals("performance", cpu["requested_governor"]!!.jsonPrimitive.content)
        assertEquals("range", data["profile"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        backend.state = initial.copy(activeDisplayProfileId = ProfileStateResolver.MANUAL_PROFILE_ID)
        assertEquals(JsonNull, ExternalApiService(backend).execute("get_current", null).data["profile"])
        backend.state = initial.copy(autoTuneRuntime = AdaptiveTuneRuntimeState(active = true, targetFps = 60))
        val automatic = ExternalApiService(backend).execute("get_current", null).data
        assertEquals(JsonNull, automatic["profile"])
        assertTrue(automatic["auto_tune"]!!.jsonObject["active"]!!.jsonPrimitive.boolean)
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
        )
        invalid.forEach { request ->
            val backend = Backend(initial)
            val response = ExternalApiService(backend).execute("set_values", request)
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
            val backend = Backend(initial)
            val response = ExternalApiService(backend).execute("set_values", request)
            assertEquals(request, "invalid_argument", response.code)
            assertEquals(request, 0, backend.reads)
            assertTrue(backend.applied.isEmpty())
        }
    }

    @Test fun `discovery is read only and missing hardware returns a clear failure`() = runTest {
        val backend = Backend(initial.copy(isPrivilegedHostAvailable = false))
        val service = ExternalApiService(backend)
        assertTrue(service.execute("get_api_info", null).ok)
        assertEquals(0, backend.reads)
        assertTrue(service.execute("list_profiles", null).ok)
        assertFalse(service.execute("get_capabilities", null).data["available"]!!.jsonPrimitive.boolean)
        assertEquals("unavailable", service.execute("get_current", null).code)
        assertEquals("unavailable", service.execute("apply_profile", "range").code)
        assertTrue(backend.applied.isEmpty())
    }

    @Test fun `GPU requests are rejected when GPU support is absent`() = runTest {
        val backend = Backend(initial.copy(gpuPolicy = null, actualGpuMaxFrequencyHz = null,
            appliedControls = ProfileControls(), actualControls = ProfileControls()))
        val service = ExternalApiService(backend)
        assertEquals(JsonNull, service.execute("get_capabilities", null).data["gpu"])
        assertEquals("unsupported", service.execute("set_values", """{"gpu":{"max_hz":300}}""").code)
        assertTrue(service.execute("set_values", """{"cpu":[{"id":0,"max_khz":600}]}""").ok)
        assertNull(backend.applied.single().gpuMaximum)
    }

    @Test fun `unknown method unexpected arguments and oversize requests do not touch the host`() = runTest {
        val backend = Backend(initial)
        val service = ExternalApiService(backend)
        assertEquals("unknown_method", service.execute("reboot", null).code)
        assertEquals("invalid_argument", service.execute("get_current", "unexpected").code)
        assertEquals("invalid_argument", service.execute("apply_profile", "").code)
        assertEquals("invalid_argument", service.execute("set_values", " ".repeat(32_769)).code)
        assertEquals(0, backend.reads)
    }

    @Test fun `backend failures are reported instead of successful applies`() = runTest {
        val backend = Backend(initial).apply { failure = ExternalApiFailure("apply_failed", "Readback did not match") }
        val response = ExternalApiService(backend).execute("apply_profile", "range")
        assertFalse(response.ok)
        assertEquals("apply_failed", response.code)
        assertEquals("Readback did not match", response.message)
    }

    @Test fun `authorization trusts only actual own root shell UIDs or a granted permission`() {
        assertTrue(isExternalApiCallerAllowed(12345, 12345, false))
        assertTrue(isExternalApiCallerAllowed(0, 12345, false))
        assertTrue(isExternalApiCallerAllowed(2000, 12345, false))
        assertTrue(isExternalApiCallerAllowed(23456, 12345, true))
        listOf(-1, 1000, 10000, 2001, 102000, 23456).forEach { uid ->
            assertFalse("UID $uid", isExternalApiCallerAllowed(uid, 12345, false))
        }
    }
}
