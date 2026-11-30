package com.aure.clustertune.model

import android.graphics.drawable.Drawable

data class AppProfileAssignment(
    val packageName: String,
    val appLabel: String,
    val profileId: String? = null,
    val customMaxFrequencies: Map<Int, Int> = emptyMap(),
    val customGpuMaxFrequencyHz: Int? = null,
    val autoTuneTargetFps: Int? = null,
    val customControls: ProfileControls = ProfileControls(),
) {
    val isCustom: Boolean
        get() = customMaxFrequencies.isNotEmpty() || customGpuMaxFrequencyHz != null || !customControls.isEmpty

    val isAutoTune: Boolean
        get() = autoTuneTargetFps != null

    /** Exactly one supported reusable, custom, or auto-tune target must be present. */
    val hasValidTarget: Boolean
        get() {
            val targetCount = listOf(profileId != null, isCustom, isAutoTune).count { it }
            val hasPositiveAutoTuneTarget = autoTuneTargetFps?.let { it > 0 } == true
            return targetCount == 1 && (!isAutoTune || hasPositiveAutoTuneTarget)
        }
}

const val MIN_AUTO_TUNE_TARGET_FPS = 1

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val icon: Drawable? = null,
)
