package com.aure.clustertune.model

import android.graphics.drawable.Drawable

/** An approved automation app as shown in Settings. */
data class AutomationClientItem(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val registeredAtMillis: Long,
    val lastUsedAtMillis: Long?,
)
