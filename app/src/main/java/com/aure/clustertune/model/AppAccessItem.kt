package com.aure.clustertune.model

import android.graphics.drawable.Drawable

/** An app that asked to control ClusterTune, or the always-listed ADB shell, as shown in Settings. */
data class AppAccessItem(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val allowed: Boolean,
    val lastUsedAtMillis: Long?,
    /** ADB commands rather than an app; listed even before it asks so it can be allowed in advance. */
    val isAdb: Boolean = false,
    /** False until the user answers; only ADB is listed while undecided. */
    val decided: Boolean = true,
)
