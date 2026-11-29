package com.aure.clustertune.model

import android.graphics.drawable.Drawable

/** An app that asked to control ClusterTune, as shown in Settings. */
data class AppAccessItem(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val allowed: Boolean,
    val lastUsedAtMillis: Long?,
)
