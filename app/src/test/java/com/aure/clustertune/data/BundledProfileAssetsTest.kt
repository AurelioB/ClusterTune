package com.aure.clustertune.data

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** Checks the profile files that ship in the APK; the codec turns a malformed file into no profiles. */
class BundledProfileAssetsTest {
    // Gradle runs unit tests from the module directory.
    private val assets = File("src/main/assets/bundled_profiles").listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }

    @Test fun `every shipped file parses into small, medium and large profiles for its own SoC`() {
        assertTrue("No bundled profile assets found", assets.isNotEmpty())
        assets.forEach { file ->
            val raw = file.readText()
            val soc = file.nameWithoutExtension
            assertEquals(file.name, soc, Json.parseToJsonElement(raw).jsonObject.getValue("socModel").jsonPrimitive.content)
            val profiles = ProfileJsonCodec.parseShareProfiles(raw)
            assertEquals(file.name, listOf("Small Underclock", "Medium Underclock", "Large Underclock"), profiles.map { it.name })
            assertTrue(file.name, profiles.all { it.id.startsWith("bundled_${soc.lowercase()}_") })
            assertEquals(file.name, profiles.size, profiles.map { it.id }.toSet().size)
            val policies = profiles.first().maxFrequencies.keys
            assertTrue(file.name, profiles.all { it.maxFrequencies.keys == policies })
            profiles.zipWithNext().forEach { (lighter, heavier) ->
                policies.forEach { id ->
                    assertTrue("${file.name}: ${heavier.name} must cap CPU $id below ${lighter.name}",
                        heavier.maxFrequencies.getValue(id) < lighter.maxFrequencies.getValue(id))
                }
            }
        }
    }

    @Test fun `CQ7790S profiles use frequencies the Retroid Pocket Duo advertises`() {
        // scaling_available_frequencies read from a Retroid Pocket Duo (CQ7790S) over ADB.
        val advertised = mapOf(
            0 to setOf(441600, 595200, 787200, 902400, 1017600, 1113600, 1228800, 1344000, 1497600, 1593600, 1708800, 1843200),
            3 to setOf(480000, 633600, 787200, 940800, 1056000, 1190400, 1286400, 1401600, 1497600, 1612800, 1708800, 1824000,
                1920000, 2073600, 2208000, 2361600, 2400000),
            7 to setOf(480000, 633600, 787200, 864000, 960000, 1094400, 1209600, 1324800, 1459200, 1651200, 1766400, 1900800,
                2016000, 2150400, 2304000, 2496000, 2630400, 2803200),
        )
        val profiles = ProfileJsonCodec.parseShareProfiles(File("src/main/assets/bundled_profiles/CQ7790S.json").readText())
        assertEquals(3, profiles.size)
        profiles.forEach { profile ->
            assertEquals(profile.name, advertised.keys, profile.maxFrequencies.keys)
            profile.maxFrequencies.forEach { (id, value) ->
                assertTrue("${profile.name}: $value kHz is not a CPU $id frequency", value in advertised.getValue(id))
            }
        }
    }
}
