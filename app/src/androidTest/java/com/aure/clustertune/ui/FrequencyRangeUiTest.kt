package com.aure.clustertune.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aure.clustertune.data.ProfileStorageCodec
import com.aure.clustertune.model.*
import com.aure.clustertune.ui.designsystem.component.CtCompactOverlayFrame
import com.aure.clustertune.ui.theme.ClusterTuneTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Compose UI with deterministic hardware capabilities; never writes physical CPU/GPU nodes. */
@RunWith(AndroidJUnit4::class)
class FrequencyRangeUiTest {
    @get:Rule val compose = createComposeRule()
    private val initial = sampleState()
    private var saved: PerformanceProfile? = null

    private fun mainScreen(showProfilePicker: Boolean = false) {
        var state by mutableStateOf(initial)
        compose.setContent {
            ClusterTuneTheme(darkTheme = true) {
                Box {
                    MainTunerScreen(
                        state = state, displayFrequenciesAsPercent = false, sleepProfileId = null,
                        onApplyProfile = {}, onApplyCurrent = {}, onCreateProfile = { _, _ -> },
                        onUpdateProfile = { id, name, edited ->
                            val profile = state.displayProfiles.single { it.id == id }.copy(name = name,
                                maxFrequencies = edited.currentValues, gpuMaxFrequencyHz = edited.currentGpuMaxFrequencyHz,
                                controls = edited.currentControls)
                            // Exercise the actual persistence codec before re-opening the editor.
                            saved = ProfileStorageCodec.parseProfiles(ProfileStorageCodec.encodeProfiles(listOf(profile))).single()
                            state = state.copy(displayProfiles = state.displayProfiles.map { if (it.id == id) saved!! else it })
                        },
                        onDeleteProfile = {}, onMoveProfile = { _, _ -> }, launchableApps = emptyList(), recentActiveApps = emptyList(),
                        onSaveAppProfileAssignment = { _, _, _, _, _, _, _ -> }, onDeleteAppProfileAssignment = {},
                        onRefreshInstalledApps = {}, onOpenSettings = {}, onOpenSupport = {}, onRefreshLiveValues = {},
                        onStatusMessageShown = {}, onErrorMessageShown = {},
                    )
                    if (showProfilePicker) {
                        CtCompactOverlayFrame(onDismissRequest = {}) {
                            CompactOverlayScreen(
                                state = state, displayFrequenciesAsPercent = false,
                                mode = CompactOverlayMode.PROFILES, onModeChange = {},
                                onApplyProfile = { _, _ -> }, onApplyCurrent = { _, _, _, _ -> },
                                onDismissRequest = {}, onRefreshLiveValues = {},
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Opens the editor scrolled to its end, where cluster 7's card sits above the GPU card: shorter screens show
     * only the first clusters at first. Swipes beside the sliders, like a user, since performScrollTo misjudges
     * what is visible inside the editor dialog.
     */
    private fun editExampleProfile() {
        compose.onNodeWithContentDescription("Edit Example range profile").performClick()
        repeat(2) {
            compose.onNodeWithTag("profile_editor_body", useUnmergedTree = true).performTouchInput {
                swipe(Offset(12f, height * 0.9f), Offset(12f, height * 0.1f), durationMillis = 300)
            }
        }
        compose.onNodeWithContentDescription("Cluster 7 governor").assertIsDisplayed()
    }

    @Test fun rangeAndGovernorsSurviveSavingAndReopening() {
        mainScreen()
        editExampleProfile()
        compose.onNodeWithTag("frequency_min_7", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("frequency_max_7", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Cluster 7 minimum").performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        compose.onNodeWithContentDescription("Cluster 7 maximum").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        compose.onNodeWithContentDescription("Cluster 7 governor").performClick()
        compose.onNodeWithText("performance", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Save", useUnmergedTree = true).performClick()
        compose.runOnIdle {
            assertEquals(1_248_000, saved!!.controls.minFrequencies[7])
            assertEquals(2_476_800, saved!!.maxFrequencies[7])
            assertEquals("performance", saved!!.controls.cpuGovernors[7])
            assertEquals("msm-adreno-tz", saved!!.controls.gpuGovernor)
        }
        editExampleProfile()
        assertCpuEndpoints(7, "1.25 GHz", "2.48 GHz")
        compose.onNodeWithText("Governor: performance ▾", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun touchingBothHandlesChangesTheRangeAndCancelDoesNotSave() {
        mainScreen()
        editExampleProfile()
        val width = compose.onNodeWithTag("frequency_range_7", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        compose.onNodeWithTag("frequency_min_7", useUnmergedTree = true).performTouchInput {
            swipe(center, center + Offset(width / 7f, 0f), durationMillis = 500)
        }
        screenshot("minimum-drag-dark.png")
        assertCpuEndpoints(7, "1.25 GHz", "1.84 GHz")
        compose.onNodeWithTag("frequency_max_7", useUnmergedTree = true).performTouchInput {
            swipe(center, center + Offset(width / 7f, 0f), durationMillis = 500)
        }
        assertCpuEndpoints(7, "1.25 GHz", "2.48 GHz")
        compose.onNodeWithText("Cancel", useUnmergedTree = true).performClick()
        compose.runOnIdle { assertNull(saved) }
        editExampleProfile()
        assertCpuEndpoints(7, "941 MHz", "1.84 GHz")
    }

    @Test fun minimumsCannotCrossMaximumsAndSlidingToStockKeepsTheMaximum() {
        mainScreen()
        editExampleProfile()
        compose.onNodeWithContentDescription("Cluster 7 minimum").performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        assertCpuEndpoints(7, "1.84 GHz", "1.84 GHz")
        // Reopen the saved equal-endpoint profile before switching from accessibility input to touch.
        compose.onNodeWithText("Save", useUnmergedTree = true).performClick()
        editExampleProfile()
        assertCpuEndpoints(7, "1.84 GHz", "1.84 GHz")
        val width = compose.onNodeWithTag("frequency_range_7", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        compose.onNodeWithTag("frequency_min_7", useUnmergedTree = true).performTouchInput {
            swipe(center, center - Offset(width * 0.8f, 0f), durationMillis = 500)
        }
        assertCpuEndpoints(7, "Stock", "1.84 GHz")
        compose.onNodeWithText("Reset minimum", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Save", useUnmergedTree = true).performClick()
        compose.runOnIdle {
            assertFalse(saved!!.controls.minFrequencies.containsKey(7))
            assertEquals(1_843_200, saved!!.maxFrequencies[7])
        }
    }

    @Test fun gpuGovernorCanBeResetToDefault() {
        mainScreen()
        compose.onNodeWithContentDescription("Edit Example range profile").performClick()
        compose.onNodeWithTag("profile_editor_body", useUnmergedTree = true).performTouchInput {
            // Start beside the sliders so this exercises the editor's scroll gesture.
            swipe(Offset(12f, height * 0.8f), Offset(12f, height * 0.2f), durationMillis = 500)
        }
        screenshot("gpu-scroll-dark.png")
        compose.onNodeWithContentDescription("GPU governor").assertIsDisplayed()
        compose.waitForIdle()
        screenshot("gpu-governor-before.png")
        compose.onNodeWithContentDescription("GPU governor").performClick()
        screenshot("gpu-governor-open.png")
        compose.onNodeWithText("Default", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Save", useUnmergedTree = true).performClick()
        compose.runOnIdle { assertNull(saved!!.controls.gpuGovernor) }
    }

    @Test fun compactTunerAppliesOptionalSettingsWithoutMistakingThemForAPreset() {
        var mode by mutableStateOf(CompactOverlayMode.TUNER)
        var applied: TunerState? = null
        var selected: PerformanceProfile? = null
        compose.setContent {
            ClusterTuneTheme(darkTheme = true) {
                Box(Modifier.width(470.dp)) {
                    CtCompactOverlayFrame(onDismissRequest = {}) {
                        CompactOverlayScreen(state = initial, displayFrequenciesAsPercent = false, mode = mode,
                            onModeChange = { mode = it }, onApplyProfile = { _, _ -> },
                            onApplyCurrent = { value, profile, _, _ -> applied = value; selected = profile },
                            onDismissRequest = {}, onRefreshLiveValues = {})
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Cluster 0 minimum").performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        screenshot("compact-tuner-dark.png")
        compose.onNodeWithText("Apply", useUnmergedTree = true).performClick()
        compose.runOnIdle {
            assertEquals(902_400, applied!!.currentControls.minFrequencies[0])
            assertNull(selected)
            assertEquals(initial.currentControls.cpuGovernors, applied!!.currentControls.cpuGovernors)
        }
    }

    @Test fun minimumOnlyBinsDoNotBecomeUnsupportedMaximumsAndMissingGovernorsStayHidden() {
        var maximum by mutableStateOf(900)
        var minimum by mutableStateOf<Int?>(null)
        val policy = initial.policies.first().copy(supportedFrequencies = listOf(600, 900),
            selectableMaxFreq = 900, minimumCandidates = listOf(300), availableGovernors = emptyList())
        compose.setContent {
            ClusterTuneTheme(darkTheme = true) {
                TunerPolicyCard(policy, maximum, { maximum = it }, selectedMinimum = minimum,
                    onRangeChanged = { low, high -> minimum = low; maximum = high }, onGovernorChanged = {})
            }
        }
        compose.onNodeWithContentDescription("Cluster 0 maximum").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.runOnIdle { assertEquals(600, maximum); assertNull(minimum) }
        compose.onNodeWithContentDescription("Cluster 0 governor").assertDoesNotExist()
    }

    @Test fun narrowEditorKeepsTheRangeSliderWideEnoughToUse() {
        val policy = initial.policies.first()
        compose.setContent {
            ClusterTuneTheme(darkTheme = true) {
                Box(Modifier.width(320.dp)) {
                    TunerPolicyCard(policy, initial.currentValues.getValue(policy.id), {},
                        selectedMinimum = initial.currentControls.minFrequencies[policy.id],
                        onRangeChanged = { _, _ -> }, selectedGovernor = "walt", onGovernorChanged = {})
                }
            }
        }
        compose.onNodeWithTag("frequency_range_0", useUnmergedTree = true).assertWidthIsAtLeast(280.dp)
        assertCpuEndpoints(0, "595 MHz", "1.46 GHz")
        compose.onNodeWithTag("frequency_min_0", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("frequency_max_0", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun stockEndpointsSurviveSavingWithoutClearingGovernors() {
        mainScreen()
        editExampleProfile()
        compose.onNodeWithContentDescription("Cluster 7 minimum").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.onNodeWithContentDescription("Cluster 7 maximum").performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        assertCpuEndpoints(7, "Stock", "Stock")
        screenshot("stock-endpoints-dark.png")
        compose.onNodeWithText("Save", useUnmergedTree = true).performClick()
        compose.runOnIdle {
            assertFalse(saved!!.controls.minFrequencies.containsKey(7))
            assertEquals(3_187_200, saved!!.maxFrequencies[7])
            assertEquals(initial.currentControls.cpuGovernors, saved!!.controls.cpuGovernors)
        }
        editExampleProfile()
        assertCpuEndpoints(7, "Stock", "Stock")
    }

    @Test fun lowestExplicitMinimumRemainsSelectableNextToStock() {
        val policy = initial.policies.first()
        var maximum by mutableStateOf(initial.currentValues.getValue(policy.id))
        var minimum by mutableStateOf<Int?>(null)
        compose.setContent {
            ClusterTuneTheme(darkTheme = true) {
                TunerPolicyCard(policy, maximum, { maximum = it }, selectedMinimum = minimum,
                    onRangeChanged = { low, high -> minimum = low; maximum = high })
            }
        }
        assertCpuEndpoints(0, "Stock", "1.46 GHz")
        compose.onNodeWithContentDescription("Cluster 0 minimum").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        assertCpuEndpoints(0, "307 MHz", "1.46 GHz")
        compose.runOnIdle { assertEquals(307_200, minimum) }
        compose.onNodeWithContentDescription("Cluster 0 maximum").performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        assertCpuEndpoints(0, "307 MHz", "Stock")
        compose.runOnIdle { assertEquals(307_200, minimum) }
        compose.onNodeWithContentDescription("Cluster 0 minimum").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        assertCpuEndpoints(0, "Stock", "Stock")
        compose.runOnIdle { assertNull(minimum); assertEquals(policy.selectableMaxFreq, maximum) }
    }

    @Test fun darkModeScreenshots() {
        mainScreen()
        compose.onNodeWithContentDescription("Edit Example range profile").assertIsDisplayed()
        editExampleProfile()
        screenshot("profile-editor-dark.png")
        compose.onNodeWithContentDescription("Cluster 7 governor").performClick()
        screenshot("governor-menu-dark.png")
        compose.onNodeWithText("walt", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Cancel", useUnmergedTree = true).performClick()
        screenshot("profiles-dark.png")
    }

    @Test fun darkModeProfilePickerScreenshot() {
        mainScreen(showProfilePicker = true)
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
        compose.onAllNodesWithText("Example range profile").assertCountEquals(2)
        screenshot("profile-picker-dark.png")
    }

    private fun assertCpuEndpoints(id: Int, minimum: String, maximum: String) {
        val min = compose.onNodeWithTag("frequency_min_value_$id", useUnmergedTree = true)
            .assertTextEquals("min: $minimum").assertIsDisplayed()
        val max = compose.onNodeWithTag("frequency_max_value_$id", useUnmergedTree = true)
            .assertTextEquals("max: $maximum").assertIsDisplayed()
        assertTrue("Minimum should be above maximum", min.fetchSemanticsNode().boundsInRoot.bottom <= max.fetchSemanticsNode().boundsInRoot.top)
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.waitForIdleSync()
        Thread.sleep(350) // Wait for the emulator GPU to present the already-idle Compose frame.
        val directory = File(inst.targetContext.filesDir, "frequency-range-ui").apply { mkdirs() }
        inst.uiAutomation.takeScreenshot().useBitmap { bitmap ->
            File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private inline fun Bitmap.useBitmap(block: (Bitmap) -> Unit) { try { block(this) } finally { recycle() } }

    private fun sampleState(): TunerState {
        fun cpu(id: Int, values: List<Int>) = CpuPolicyInfo(id, "/cpu/policy$id", "/cpu/policy$id/scaling_max_freq",
            values.last(), values.last(), values.last(), values.first(), values, hardwareMinFreq = values.first(),
            minimumCandidates = listOf(values.first()), governorPath = "/cpu/policy$id/scaling_governor",
            availableGovernors = listOf("walt", "schedutil", "performance", "powersave"), currentGovernor = "walt")
        val cpus = listOf(cpu(0, listOf(307200,595200,902400,1190400,1459200,2016000)),
            cpu(3, listOf(499200,1036800,1324800,1651200,1785600,2323200,2803200)),
            cpu(7, listOf(595200,940800,1248000,1555200,1843200,2476800,3187200)))
        val gpu = GpuPolicyInfo("kgsl-3d0", "/gpu/max_gpuclk", currentMaxFrequencyHz = 680000000,
            selectableMaxFrequencyHz = 680000000, observedMaxFrequencyHz = 680000000,
            supportedFrequenciesHz = listOf(220000000,401000000,550000000,680000000), governorPath = "/gpu/devfreq/governor",
            availableGovernors = listOf("msm-adreno-tz", "performance", "powersave"), currentGovernor = "msm-adreno-tz")
        val maximums = mapOf(0 to 1459200,3 to 1785600,7 to 1843200)
        val controls = ProfileControls(mapOf(0 to 595200,3 to 1036800,7 to 940800), mapOf(0 to "walt",3 to "walt",7 to "walt"), "msm-adreno-tz")
        val profile = PerformanceProfile("example_range", "Example range profile", maximums, ProfileSource.USER,
            gpuMaxFrequencyHz = 550000000, controls = controls)
        val profiles = listOf(profile, PerformanceProfile("example_max", "Maximums only", maximums, ProfileSource.USER,
            gpuMaxFrequencyHz = 680000000), ProfileStateResolver.buildStockProfile(cpus, gpu)!!)
        return TunerState(isLoading = false, isPrivilegedHostAvailable = true, policies = cpus, gpuPolicy = gpu,
            currentValues = maximums, actualValues = maximums, currentGpuMaxFrequencyHz = 550000000,
            actualGpuMaxFrequencyHz = 550000000, currentControls = controls, actualControls = controls, appliedControls = controls,
            selectedProfileId = profile.id, selectedDisplayProfileId = profile.id, activeDisplayProfileId = profile.id,
            lastAppliedDisplayProfileId = profile.id, displayProfiles = profiles)
    }
}
