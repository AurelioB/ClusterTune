package com.aure.clustertune.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class ShortArgumentsTest {
    // Odin 3-like steps: kHz for CPU, Hz for GPU.
    private val cpu = mapOf(
        0 to CpuSteps(listOf(384_000, 1_785_600, 2_400_000, 3_532_800), listOf(384_000, 556_800, 1_017_600)),
        6 to CpuSteps(listOf(1_017_600, 3_801_600, 4_089_600, 4_320_000), listOf(1_017_600, 2_016_000)),
    )
    private val gpu = listOf(160_000_000, 525_000_000, 607_000_000, 1_100_000_000)

    private fun patch(text: String, allowReset: Boolean = true) = shortSettingsToJson(parseShortSettings(text), cpu, gpu, allowReset)
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun `frequencies default to MHz and accept GHz, MHz, kHz and Hz in any case`() {
        val hz = listOf("1800", "1.8GHz", "1800mhz", "1800000kHz", "1800000000Hz", "1.8gHz")
            .map { (parseShortSettings("cpu0.max=$it").single().value as ShortValue.Frequency).hz }
        assertEquals(List(hz.size) { 1_800_000_000L }, hz)
        assertEquals(1_785_600_000L, (parseShortSettings("cpu0.max=1785.6").single().value as ShortValue.Frequency).hz)
    }

    @Test fun `maximums snap down and minimums snap up, clamping to the ends, and every move is reported`() {
        val result = patch("cpu6.max=4.1GHz gpu.max=600 cpu0.min=500 cpu0.max=100")
        assertEquals(json("""{"cpu":[{"id":0,"max_khz":384000,"min_khz":556800},{"id":6,"max_khz":4089600}],"gpu":{"max_hz":525000000}}"""), result.json)
        assertEquals(listOf(
            ShortAdjustment("cpu0.max", "100", 384_000, "kHz"),
            ShortAdjustment("cpu0.min", "500", 556_800, "kHz"),
            ShortAdjustment("cpu6.max", "4.1GHz", 4_089_600, "kHz"),
            ShortAdjustment("gpu.max", "600", 525_000_000, "Hz"),
        ), result.adjusted)
        assertTrue("exact steps are not adjustments", patch("cpu0.max=2.4GHz gpu.max=607").adjusted.isEmpty())
        assertEquals(json("""{"cpu":[{"id":6,"max_khz":4320000}]}"""), patch("cpu6.max=9GHz").json)
    }

    @Test fun `settings for all CPUs apply per policy and a single policy overrides them`() {
        val result = patch("cpu6.max=3801.6 cpu.max=2GHz cpu.gov=schedutil cpu0.gov=default")
        assertEquals(json("""{"cpu":[{"id":0,"max_khz":1785600,"governor":null},{"id":6,"max_khz":3801600,"governor":"schedutil"}]}"""), result.json)
        assertEquals(listOf(ShortAdjustment("cpu0.max", "2GHz", 1_785_600, "kHz")), result.adjusted)
    }

    @Test fun `stock and default reset to the JSON null, except in assignments`() {
        assertEquals(json("""{"cpu":[{"id":0,"max_khz":null,"min_khz":null}],"gpu":{"governor":null}}"""),
            patch("cpu0.max=stock cpu0.min=STOCK gpu.gov=default").json)
        assertThrows(IllegalArgumentException::class.java) { patch("cpu0.max=stock", allowReset = false) }
    }

    @Test fun `spaces and commas both separate settings`() {
        assertEquals(patch("cpu0.max=2400 gpu.max=607").json, patch(" cpu0.max=2400,gpu.max=607 , ").json)
    }

    @Test fun `malformed settings are rejected with a message`() {
        listOf("", "  ", "cpu0.max", "cpu0.speed=1", "cpux.max=1", "gpu.min=300", "cpu0.max=fast", "cpu0.max=-5",
            "cpu0.max=0", "cpu0.max=200GHz", "cpu0.gov=bad;gov", "cpu0.max=1 cpu0.max=2", "npu.max=1").forEach { text ->
            val failure = assertThrows(text, IllegalArgumentException::class.java) { parseShortSettings(text) }
            assertFalse(text, failure.message.isNullOrBlank())
        }
    }

    @Test fun `unknown policies and missing GPU support fail against the device`() {
        assertThrows(IllegalArgumentException::class.java) { patch("cpu3.max=2GHz") }
        val failure = assertThrows(ExternalApiFailure::class.java) {
            shortSettingsToJson(parseShortSettings("gpu.max=600"), cpu, null, allowReset = true)
        }
        assertEquals("unsupported", failure.code)
    }

    @Test fun `JSON stays JSON and anything else is the short syntax`() {
        assertFalse(isShortSyntax("""  {"cpu":[]}"""))
        assertTrue(isShortSyntax("cpu0.max=1"))
        assertFalse(isShortSyntax(null))
    }

    private val profiles = listOf(
        "bundled_small" to "Small Underclock",
        "bundled_medium" to "Medium Underclock",
        "bundled_large" to "Large Underclock",
        "virtual_stock" to "Stock",
        "user-1" to "Medium battery",
    )

    @Test fun `profiles match by ID, exact name, or a unique start of the name or a word`() {
        assertEquals(ProfileMatch.Found("bundled_large"), matchProfile("bundled_large", profiles))
        assertEquals(ProfileMatch.Found("bundled_medium"), matchProfile("medium underclock", profiles))
        assertEquals(ProfileMatch.Found("bundled_large"), matchProfile("large", profiles))
        assertEquals(ProfileMatch.Found("bundled_small"), matchProfile(" sm ", profiles))
        assertEquals(ProfileMatch.Found("virtual_stock"), matchProfile("STOCK", profiles))
        assertEquals(ProfileMatch.Found("user-1"), matchProfile("battery", profiles))
        assertEquals(ProfileMatch.Found("bundled_medium"), matchProfile("medium u", profiles))
    }

    @Test fun `several matches are ambiguous and no match is reported, never guessed`() {
        assertEquals(ProfileMatch.Ambiguous(profiles.take(3)), matchProfile("underclock", profiles))
        assertEquals(ProfileMatch.Ambiguous(listOf(profiles[1], profiles[4])), matchProfile("medium", profiles))
        assertEquals(ProfileMatch.None, matchProfile("turbo", profiles))
        assertEquals(ProfileMatch.None, matchProfile("derclock", profiles))
        assertEquals(ProfileMatch.None, matchProfile("", profiles))
    }
}
