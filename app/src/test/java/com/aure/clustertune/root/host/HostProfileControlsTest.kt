package com.aure.clustertune.root.host

import org.junit.Assert.*
import org.junit.Test

class HostProfileControlsTest {
    private class MemoryMinimumStore : MinimumProtectionStore {
        var value: MinimumProtectionRecord? = null
        override fun load() = value
        override fun save(record: MinimumProtectionRecord) { value = record }
    }
    private class MemoryGovernorStore : GovernorSettingsStore {
        var value: GovernorRecord? = null
        override fun load() = value
        override fun save(record: GovernorRecord) { value = record }
    }
    private class Files : HostFilesystem {
        val values = mutableMapOf("/cpu/max" to "1200", "/cpu/min" to "300", "/cpu/governor" to "walt",
            "/gpu/max" to "1200", "/gpu/min" to "300", "/gpu/governor" to "simple_ondemand")
        val modes = values.keys.associateWith { 436 }.toMutableMap()
        val mutations = mutableListOf<String>()
        var failOnce: Pair<String,String>? = null
        var ignoreWrite: Pair<String,String>? = null
        override fun read(path: String) = values[path]
        override fun exists(path: String) = path in values
        override fun mode(path: String) = modes[path]
        override fun chmod(path: String, mode: Int): Boolean {
            if (path !in modes) return false
            mutations += "mode:$path:$mode"; modes[path] = mode; return true
        }
        override fun write(path: String, value: String): Boolean {
            mutations += "write:$path:$value"
            if (failOnce == (path to value)) { failOnce = null; return false }
            if ((modes[path] ?: 0) and 0x80 == 0) return false
            if (ignoreWrite != (path to value)) values[path] = value
            return true
        }
        // Mirror RealHostFilesystem: numeric writes reject names, so governor writes must use WriteName.
        override fun mutate(operations: List<HostMutation>): Boolean {
            operations.forEach { operation ->
                if (operation is HostMutation.Write) require(operation.value.matches(Regex("[0-9]+"))) { "non-numeric Write: $operation" }
                if (operation is HostMutation.WriteName) require(governorNamePattern.matches(operation.value)) { "invalid WriteName: $operation" }
            }
            return super.mutate(operations)
        }
    }
    private class Fixture {
        val fs = Files()
        val minimumStore = MemoryMinimumStore()
        val governorStore = MemoryGovernorStore()
        val engine = HostApplyEngine(fs)
        val minimums = HostMinimumProtection(fs, minimumStore, "boot")
        val governors = HostGovernorSettings(fs, governorStore, "boot")
        val caps = HostCapabilities(listOf(CpuDomain("policy0", "/cpu/min", "/cpu/max", null,
            listOf(300), listOf(300,600,900,1200), 1200,1200,300,
            governorPath = "/cpu/governor", availableGovernors = listOf("walt","performance","powersave"))),
            GpuDomain("gpu", "/gpu/min", "/gpu/max", null, listOf(300,600,900,1200),1200,1200,300,
                governorPath = "/gpu/governor", availableGovernors = listOf("simple_ondemand","performance")))
        fun request(max: Long = 900, min: Long? = null, governor: String? = null, gpuGovernor: String? = null) =
            ApplyRequest(listOf(max), 900, false, cpuIds = listOf("policy0"), cpuMin = listOf(min),
                cpuGovernors = listOf(governor), gpuGovernor = gpuGovernor)
        fun apply(request: ApplyRequest) = governors.applyOrThrow(engine, minimums, caps, request)
    }

    @Test fun `custom minimum and CPU and GPU governors apply together`() {
        val f = Fixture(); f.apply(f.request(min = 600, governor = "performance", gpuGovernor = "performance"))
        assertEquals("600", f.fs.values["/cpu/min"])
        assertEquals("900", f.fs.values["/cpu/max"])
        assertEquals("performance", f.fs.values["/cpu/governor"])
        assertEquals("performance", f.fs.values["/gpu/governor"])
        assertEquals(292, f.fs.mode("/cpu/min"))
        assertEquals(436, f.fs.mode("/cpu/governor"))
    }

    @Test fun `minimum greater than maximum and unsupported governors fail before sysfs mutation`() {
        val f = Fixture()
        for (bad in listOf(f.request(max = 600,min = 900), f.request(min = 123), f.request(governor = "missing"),
            f.request(gpuGovernor = "missing"), f.request(governor = "walt;reboot"))) {
            assertTrue(runCatching { f.apply(bad) }.isFailure)
            assertTrue(f.fs.mutations.isEmpty())
        }
    }

    @Test fun `same minimum and maximum is supported`() {
        val f = Fixture(); f.apply(f.request(max = 600,min = 600))
        assertEquals("600",f.fs.values["/cpu/min"])
        assertEquals("600",f.fs.values["/cpu/max"])
    }

    @Test fun `stock maximum can have an explicitly selected minimum`() {
        val f = Fixture(); f.apply(f.request(max = 1200,min = 600))
        assertEquals("600", f.fs.values["/cpu/min"])
        assertEquals(292, f.fs.mode("/cpu/min"))
    }

    @Test fun `legacy profile restores automatic floor and default governors`() {
        val f = Fixture(); f.apply(f.request(min = 600, governor = "performance", gpuGovernor = "performance"))
        f.apply(f.request())
        assertEquals("300",f.fs.values["/cpu/min"])
        assertEquals("walt",f.fs.values["/cpu/governor"])
        assertEquals("simple_ondemand",f.fs.values["/gpu/governor"])
        assertTrue(f.governorStore.value!!.nodes.isEmpty())
    }

    @Test fun `stock releases a custom floor and restores governor baselines`() {
        val f = Fixture(); f.apply(f.request(min = 600,governor = "performance"))
        f.apply(f.request(max = 1200).copy(gpuMax = 1200,resetToStock = true))
        assertEquals("300",f.fs.values["/cpu/min"])
        assertEquals("walt",f.fs.values["/cpu/governor"])
        assertEquals(436,f.fs.mode("/cpu/min"))
        assertTrue(f.minimumStore.value!!.nodes.isEmpty())
    }

    @Test fun `failed ceiling write restores previous minimum governor and permissions`() {
        val f = Fixture(); f.apply(f.request(max = 600,min = 300,governor = "performance"))
        f.fs.failOnce = "/cpu/max" to "900"
        val failure = runCatching { f.apply(f.request(min = 600,governor = "powersave")) }.exceptionOrNull() as HostApplyFailure
        assertTrue(failure.rollbackComplete)
        assertEquals("600",f.fs.values["/cpu/max"])
        assertEquals("300",f.fs.values["/cpu/min"])
        assertEquals("performance",f.fs.values["/cpu/governor"])
        assertEquals(292,f.fs.mode("/cpu/min"))
    }

    @Test fun `failed first apply returns newly acquired controls to the system`() {
        val f = Fixture(); f.fs.failOnce = "/cpu/max" to "900"
        assertTrue(runCatching { f.apply(f.request(min = 600,governor = "performance")) }.isFailure)
        assertEquals("300",f.fs.values["/cpu/min"])
        assertEquals("walt",f.fs.values["/cpu/governor"])
        assertEquals(436,f.fs.mode("/cpu/min"))
        assertTrue(f.governorStore.value!!.nodes.isEmpty())
        assertTrue(f.minimumStore.value!!.nodes.isEmpty())
    }

    @Test fun `failed governor write leaves clocks untouched`() {
        val f = Fixture(); f.fs.failOnce = "/gpu/governor" to "performance"
        assertTrue(runCatching { f.apply(f.request(min = 600,governor = "performance",gpuGovernor = "performance")) }.isFailure)
        assertEquals("1200",f.fs.values["/cpu/max"])
        assertEquals("300",f.fs.values["/cpu/min"])
        assertEquals("walt",f.fs.values["/cpu/governor"])
    }

    @Test fun `host replacement recovers custom minimum and governors from their journals`() {
        val f = Fixture(); f.apply(f.request(min = 600,governor = "performance",gpuGovernor = "performance"))
        HostMinimumProtection(f.fs,f.minimumStore,"boot").recoverOrThrow(f.caps)
        HostGovernorSettings(f.fs,f.governorStore,"boot").recoverOrThrow(f.caps)
        assertEquals("300",f.fs.values["/cpu/min"])
        assertEquals("walt",f.fs.values["/cpu/governor"])
        assertEquals("simple_ondemand",f.fs.values["/gpu/governor"])
        assertEquals(436,f.fs.mode("/cpu/min"))
    }

    @Test fun `releasing governors preserves another owners subsequent change`() {
        val f = Fixture(); f.apply(f.request(governor = "performance"))
        f.fs.values["/cpu/governor"] = "powersave"
        f.governors.releaseOrThrow(f.caps)
        assertEquals("powersave",f.fs.values["/cpu/governor"])
        assertTrue(f.governorStore.value!!.nodes.isEmpty())
    }

    @Test fun `unverified governor recovery keeps its journal for retry`() {
        val f = Fixture(); f.apply(f.request(governor = "performance"))
        f.fs.ignoreWrite = "/cpu/governor" to "walt"
        assertTrue(runCatching { f.governors.releaseOrThrow(f.caps) }.isFailure)
        assertEquals(1, f.governorStore.value!!.nodes.size)
        f.fs.ignoreWrite = null
        f.governors.releaseOrThrow(f.caps)
        assertEquals("walt", f.fs.values["/cpu/governor"])
        assertTrue(f.governorStore.value!!.nodes.isEmpty())
    }

    @Test fun `auto tune maximum only steps cannot mutate optional controls`() {
        val f = Fixture()
        for (bad in listOf(f.request(min = 300), f.request(governor = "performance"),f.request(gpuGovernor = "performance"))) {
            assertTrue(f.engine.applyMaxOnly(f.caps,bad.copy(maximumsOnly = true)).isFailure)
            assertTrue(f.fs.mutations.isEmpty())
        }
    }
}
