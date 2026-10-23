package com.aure.clustertune.ui.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The tuner's compact round handles and ticked track, with Material range input/accessibility. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CtRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    minimumLabel: String,
    maximumLabel: String,
    modifier: Modifier = Modifier,
    minimumTag: String = "range_minimum",
    maximumTag: String = "range_maximum",
    stock: Boolean = false,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val activeColor = if (stock) scheme.onSurfaceVariant.copy(alpha = 0.58f) else scheme.primary
    RangeSlider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        startThumb = {
            Canvas(Modifier.size(14.dp).testTag(minimumTag).semantics { contentDescription = minimumLabel }) {
                drawCircle(activeColor)
            }
        },
        endThumb = {
            Canvas(Modifier.size(14.dp).testTag(maximumTag).semantics { contentDescription = maximumLabel }) {
                drawCircle(activeColor)
            }
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1f)
                val start = ((state.activeRangeStart - valueRange.start) / span).coerceIn(0f, 1f) * size.width
                val end = ((state.activeRangeEnd - valueRange.start) / span).coerceIn(0f, 1f) * size.width
                val h = 4.dp.toPx()
                val y = size.height / 2f
                drawRoundRect(scheme.outlineVariant.copy(alpha = 0.34f), Offset(0f, y - h / 2),
                    Size(size.width, h), CornerRadius(h / 2))
                drawRoundRect(activeColor, Offset(start, y - h / 2), Size((end - start).coerceAtLeast(0f), h), CornerRadius(h / 2))
                if (steps > 0) for (index in 0..steps + 1) {
                    drawCircle(scheme.onSurfaceVariant.copy(alpha = 0.14f), 1.4.dp.toPx(),
                        Offset(size.width * index / (steps + 1), y))
                }
            }
        },
    )
}
