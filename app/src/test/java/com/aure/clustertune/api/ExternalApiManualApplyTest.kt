package com.aure.clustertune.api

import com.aure.clustertune.data.PerformanceRepository
import com.aure.clustertune.data.StoredNormalSettings
import com.aure.clustertune.model.ProfileControls
import com.aure.clustertune.model.ProfileStateResolver
import com.aure.clustertune.model.TunerState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ExternalApiManualApplyTest {
    private val before = StoredNormalSettings(mapOf(0 to 900), 600, ProfileControls(), "range")
    private val after = StoredNormalSettings(mapOf(0 to 600), 600, ProfileControls(), ProfileStateResolver.MANUAL_PROFILE_ID)
    private val manualTarget = ExternalApiTarget(mapOf(0 to 600), 600, ProfileControls(), null, "Manual")
    private val profileTarget = ExternalApiTarget(mapOf(0 to 900), 600, ProfileControls(), "range", "Example range")

    private inner class Harness(
        var result: (suspend (precondition: (suspend () -> Boolean)?) -> Result<PerformanceRepository.ApplyOutcome>)? = null,
    ) {
        var stored = before
        var token = 0L
        var currentToken = 0L
        val switches = mutableListOf<Pair<String, String>>()
        val warnings = mutableListOf<String>()
        var recordFailure: Exception? = null
        var tileFailure: Exception? = null
        var tileRefreshes = 0
        var preconditionSeen: (suspend () -> Boolean)? = null

        val apply = ExternalApiManualApply(
            applyValues = { _, _, issued, precondition ->
                assertEquals(token, issued)
                preconditionSeen = precondition
                result?.invoke(precondition) ?: run {
                    if (precondition != null && !precondition()) {
                        Result.failure(PerformanceRepository.ApplyPreconditionFailedException())
                    } else {
                        stored = after
                        Result.success(outcome(persisted = true))
                    }
                }
            },
            readStoredNormal = { stored },
            recordSwitch = { id, name -> recordFailure?.let { throw it }; switches += id to name },
            afterApply = { tileFailure?.let { throw it }; tileRefreshes++ },
            onWarning = { message, _ -> warnings += message },
            allocateToken = { (++token).also { currentToken = it } },
            isTokenCurrent = { it == currentToken },
        )

        suspend fun run(target: ExternalApiTarget = manualTarget, expected: String? = null) =
            apply.run(TunerState(), target, expected)
    }

    private fun outcome(persisted: Boolean) = PerformanceRepository.ApplyOutcome(
        actualValues = mapOf(0 to 595), verificationPassed = true, commandOutput = null,
        actualGpuMaxFrequencyHz = 598, normalStatePersisted = persisted,
    )

    private suspend fun failureOf(block: suspend () -> Unit): ExternalApiFailure = try {
        block()
        throw AssertionError("Expected ExternalApiFailure")
    } catch (failure: ExternalApiFailure) {
        failure
    }

    @Test fun `success returns readback, records history once and reports the new revision`() = runTest {
        val harness = Harness()
        val applied = harness.run()
        assertEquals(mapOf(0 to 595), applied.maximums)
        assertEquals(598, applied.gpuMaximum)
        assertEquals(normalRevision(after), applied.revision)
        assertEquals(listOf(ProfileStateResolver.MANUAL_PROFILE_ID to "Manual"), harness.switches)
        assertEquals(1, harness.tileRefreshes)
        assertNull("no precondition unless a revision is supplied", harness.preconditionSeen)

        harness.run(profileTarget)
        assertEquals("range" to "Example range", harness.switches.last())
    }

    @Test fun `hardware updated without saved normal state is persistence_failed and not recorded`() = runTest {
        val harness = Harness { Result.success(outcome(persisted = false)) }
        assertEquals("persistence_failed", failureOf { harness.run() }.code)
        assertTrue(harness.switches.isEmpty())
    }

    @Test fun `superseded requests are reported before and after the hardware write`() = runTest {
        val rejected = Harness { Result.failure(PerformanceRepository.SupersededManualApplyException()) }
        assertEquals("superseded", failureOf { rejected.run() }.code)

        lateinit var overtaken: Harness
        overtaken = Harness {
            overtaken.currentToken++ // a newer UI apply allocated a token after this write
            Result.success(outcome(persisted = true))
        }
        val failure = failureOf { overtaken.run() }
        assertEquals("superseded", failure.code)
        assertTrue(failure.message.contains("Hardware was updated"))
        assertTrue(overtaken.switches.isEmpty())
    }

    @Test fun `expected revision becomes a lock-held precondition and reports the current revision on conflict`() = runTest {
        val harness = Harness()
        val conflict = failureOf { harness.run(expected = normalRevision(after)) }
        assertEquals("conflict", conflict.code)
        assertEquals(normalRevision(before), conflict.data.getValue("revision").jsonPrimitive.content)
        assertEquals(before, harness.stored)

        val applied = harness.run(expected = normalRevision(before))
        assertNotNull(harness.preconditionSeen)
        assertEquals(normalRevision(after), applied.revision)
    }

    @Test fun `other repository failures are apply_failed with the repository message`() = runTest {
        val harness = Harness { Result.failure(IllegalStateException("Readback did not match")) }
        val failure = failureOf { harness.run() }
        assertEquals("apply_failed", failure.code)
        assertEquals("Readback did not match", failure.message)
    }

    @Test fun `history or tile failures after a successful write do not fail the apply`() = runTest {
        val harness = Harness().apply {
            recordFailure = IllegalStateException("history full")
            tileFailure = IllegalStateException("tile gone")
        }
        val applied = harness.run()
        assertEquals(mapOf(0 to 595), applied.maximums)
        assertEquals(2, harness.warnings.size)
    }
}
