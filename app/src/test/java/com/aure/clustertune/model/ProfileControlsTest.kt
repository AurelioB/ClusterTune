package com.aure.clustertune.model

import com.aure.clustertune.apps.CombinedAppProfileResolver
import com.aure.clustertune.apps.VisibleAppProfileTarget
import com.aure.clustertune.data.ProfileJsonCodec
import com.aure.clustertune.data.ProfileStorageCodec
import com.aure.clustertune.data.resolvePersistedTarget
import org.junit.Assert.*
import org.junit.Test

class ProfileControlsTest {
    private val policy = CpuPolicyInfo(0, "/cpu/policy0", "/cpu/policy0/scaling_max_freq", 900, 900, 900, 300,
        listOf(300,600,900), governorPath = "/cpu/policy0/scaling_governor", availableGovernors = listOf("walt","performance"))
    private val controls = ProfileControls(mapOf(0 to 600), mapOf(0 to "performance"), "simple_ondemand")
    private val profile = PerformanceProfile("range", "Range", mapOf(0 to 900), ProfileSource.USER, controls = controls)

    @Test fun `saved and shared profiles retain optional settings`() {
        assertEquals(profile, ProfileStorageCodec.parseProfiles(ProfileStorageCodec.encodeProfiles(listOf(profile))).single())
        val shared = ProfileJsonCodec.parseShareProfiles(ProfileJsonCodec.encodeShareFile(listOf(profile), "test")).single()
        assertEquals(controls, shared.controls)
        assertEquals(profile.maxFrequencies, shared.maxFrequencies)
    }

    @Test fun `old profiles keep automatic minima and default governors`() {
        val raw = """[{"id":"old","name":"Old","maxFrequencies":{"0":600}}]"""
        assertEquals(ProfileControls(), ProfileStorageCodec.parseProfiles(raw).single().controls)
        val share = """{"schemaVersion":2,"profiles":[{"id":"old","name":"Old","maxFrequencies":{"0":600}}]}"""
        assertEquals(ProfileControls(), ProfileJsonCodec.parseShareProfiles(share).single().controls)
    }

    @Test fun `custom app controls survive persistence but named profiles remain declarative`() {
        val custom = AppProfileAssignment("example.game", "Game", customMaxFrequencies = mapOf(0 to 900), customControls = controls)
        assertTrue(custom.hasValidTarget)
        assertEquals(custom, ProfileStorageCodec.parseAppProfileAssignments(ProfileStorageCodec.encodeAppProfileAssignments(listOf(custom))).single())
        val named = ProfileStorageCodec.parseAppProfileAssignments("""[{"packageName":"example.game","appLabel":"Game","profileId":"range","customControls":{"minFrequencies":{"0":600}}}]""").single()
        assertEquals(ProfileControls(), named.customControls)
        assertTrue(named.hasValidTarget)
    }

    @Test fun `minimum governor and maximum jointly identify an edited profile`() {
        val cpuControls = controls.copy(gpuGovernor = null)
        val named = profile.copy(controls = cpuControls)
        assertTrue(ProfileStateResolver.matchesProfile(mapOf(0 to 900), named, listOf(policy), controls = cpuControls))
        assertFalse(ProfileStateResolver.matchesProfile(mapOf(0 to 900), named, listOf(policy), controls = ProfileControls()))
        assertFalse(ProfileStateResolver.matchesProfile(mapOf(0 to 900), named, listOf(policy), controls = cpuControls.withMinimum(0, 300)))
        val legacy = named.copy(controls = ProfileControls())
        assertFalse(ProfileStateResolver.matchesProfile(mapOf(0 to 900), legacy, listOf(policy), controls = cpuControls))
    }

    @Test fun `active range profile is distinct from the normal maximum only profile`() {
        val range = profile.copy(controls = controls.copy(gpuGovernor = null))
        val normal = range.copy(id = "normal", controls = ProfileControls())
        val state = ProfileStateResolver.resolve(TunerState(policies = listOf(policy),
            displayProfiles = listOf(normal, range), selectedProfileId = normal.id,
            currentValues = normal.maxFrequencies, actualValues = range.maxFrequencies,
            actualControls = range.controls, appliedControls = range.controls))
        assertEquals(normal.id, state.selectedDisplayProfileId)
        assertEquals(range.id, state.activeDisplayProfileId)
    }

    @Test fun `independent boosts do not make a satisfied minimum look unapplied`() {
        val named = profile.copy(controls = controls.copy(gpuGovernor = null))
        assertTrue(ProfileStateResolver.matchesProfile(mapOf(0 to 900), named, listOf(policy),
            controls = ProfileControls(mapOf(0 to 900), mapOf(0 to "performance")), configuredControls = false))
    }

    @Test fun `minimum and governor settings are validated against the detected device`() {
        validateProfileControls(ProfileControls(mapOf(0 to 600), mapOf(0 to "walt")), listOf(policy), mapOf(0 to 900), null)
        for (bad in listOf(ProfileControls(mapOf(0 to 900)), ProfileControls(mapOf(0 to 123)),
            ProfileControls(mapOf(9 to 300)), ProfileControls(cpuGovernors = mapOf(0 to "made_up")),
            ProfileControls(gpuGovernor = "performance"))) {
            assertTrue(runCatching { validateProfileControls(bad, listOf(policy), mapOf(0 to 600), null) }.isFailure)
        }
    }

    @Test fun `visible profiles combine minimum demands and use the focused governor`() {
        val a = VisibleAppProfileTarget("game.a", cpuMaxFrequencies = mapOf(0 to 600),
            controls = ProfileControls(mapOf(0 to 300), mapOf(0 to "walt"), "simple_ondemand"))
        val b = VisibleAppProfileTarget("game.b", cpuMaxFrequencies = mapOf(0 to 900),
            controls = ProfileControls(mapOf(0 to 600), mapOf(0 to "performance"), "performance"))
        val result = CombinedAppProfileResolver.resolve(listOf(a,b), focusedPackageName = "game.b")
        assertEquals(mapOf(0 to 900), result.cpuMaxFrequencies)
        assertEquals(controls.copy(gpuGovernor = "performance"), result.controls)
        assertEquals("walt", CombinedAppProfileResolver.resolve(listOf(b,a)).controls.cpuGovernors[0])
    }

    @Test fun `manual and deleted-profile restoration retain their stored controls`() {
        val target = resolvePersistedTarget(listOf(policy), emptyList(), "deleted", mapOf(0 to 900), controls = controls)!!
        assertEquals(controls, target.controls)
        val named = resolvePersistedTarget(listOf(policy), listOf(profile), profile.id, emptyMap())!!
        assertEquals(controls, named.controls)
    }
}
