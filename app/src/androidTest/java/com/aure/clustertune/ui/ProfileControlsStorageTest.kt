package com.aure.clustertune.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aure.clustertune.data.ProfileStorage
import com.aure.clustertune.model.ProfileControls
import com.aure.clustertune.model.ProfileStateResolver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileControlsStorageTest {
    @Test fun normalAndSleepSnapshotsKeepTheirOwnRangesAndGovernors() = runBlocking {
        val storage = ProfileStorage(InstrumentationRegistry.getInstrumentation().targetContext)
        val values = storage.lastValues.first(); val gpu = storage.lastGpuValue.first()
        val id = storage.lastAppliedDisplayProfileId.first(); val selected = storage.selectedProfileId.first()
        val controls = storage.lastControls.first()
        val sleepValues = storage.sleepRestoreValues.first(); val sleepGpu = storage.sleepRestoreGpuValue.first()
        val sleepId = storage.sleepRestoreDisplayProfileId.first(); val sleepKnown = storage.sleepRestoreGpuKnown.first()
        val sleepEffective = storage.sleepRestoreEffectiveProfileState.first(); val sleepControls = storage.sleepRestoreControls.first()
        try {
            val normal = ProfileControls(mapOf(0 to 600),mapOf(0 to "walt"),"simple_ondemand")
            val asleep = ProfileControls(mapOf(0 to 300),mapOf(0 to "powersave"))
            storage.persistNormalProfileState(mapOf(0 to 900),ProfileStateResolver.MANUAL_PROFILE_ID,900,null,normal)
            storage.persistSleepRestoreState(mapOf(0 to 600),"previous",600,controls = asleep)
            assertEquals(normal,storage.lastControls.first())
            assertEquals(asleep,storage.sleepRestoreControls.first())
            storage.clearSleepRestoreState()
            assertEquals(ProfileControls(),storage.sleepRestoreControls.first())
            assertEquals(normal,storage.lastControls.first())
        } finally {
            storage.persistNormalProfileState(values,id,gpu,selected,controls)
            if (sleepValues.isEmpty()) storage.clearSleepRestoreState()
            else storage.persistSleepRestoreState(sleepValues,sleepId,sleepGpu,sleepKnown,sleepEffective,sleepControls)
        }
    }
}
