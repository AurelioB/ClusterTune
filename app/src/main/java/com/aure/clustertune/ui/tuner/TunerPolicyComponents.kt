package com.aure.clustertune.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import com.aure.clustertune.ui.designsystem.component.CtRangeSlider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.aure.clustertune.model.CpuPolicyInfo
import com.aure.clustertune.model.GpuPolicyInfo
import com.aure.clustertune.ui.designsystem.component.CtRowSurface

@Composable
internal fun TunerPolicyCard(
    policy: CpuPolicyInfo,
    selectedValue: Int,
    onValueChanged: (Int) -> Unit,
    compactMode: Boolean = false,
    displayFrequenciesAsPercent: Boolean = false,
    actualValue: Int = selectedValue,
    selectedMinimum: Int? = null,
    onRangeChanged: ((Int?, Int) -> Unit)? = null,
    selectedGovernor: String? = null,
    onGovernorChanged: ((String?) -> Unit)? = null,
) {
    val maximums = policy.supportedFrequencies.filter { it > 0 && it <= policy.selectableMaxFreq }
        .distinct().sorted().ifEmpty { listOf(policy.selectableMaxFreq) }
    val supported = if (onRangeChanged == null) maximums else
        (maximums + policy.minimumCandidates).filter { it > 0 && it <= policy.selectableMaxFreq }.distinct().sorted()
    // The extra left stop is Stock. Keep the lowest explicit floor selectable beside it.
    val rangeOffset = if (onRangeChanged != null) 1 else 0
    val displaySelectedValue = policy.clampToWritableMax(selectedValue)
    val currentIndex = (supported.indexOf(displaySelectedValue).takeIf { it >= 0 } ?: supported.lastIndex) + rangeOffset
    TunerFrequencyCard(
        title = "Cluster ${policy.id}",
        actualLabel = formatFrequency(
            actualValue,
            boosted = policy.isBoosted(actualValue),
            policy = policy,
            displayAsPercent = displayFrequenciesAsPercent,
            showStockLabel = false,
        ),
        selectedMinimumLabel = if (onRangeChanged != null) {
            selectedMinimum?.let {
                formatFrequency(it, policy = policy, displayAsPercent = displayFrequenciesAsPercent, showStockLabel = false)
            } ?: "Stock"
        } else null,
        selectedLabel = formatFrequency(
            displaySelectedValue,
            boosted = false,
            policy = policy,
            displayAsPercent = displayFrequenciesAsPercent,
        ),
        valueIndex = currentIndex,
        maxIndex = supported.lastIndex + rangeOffset,
        onIndexChange = { index -> onValueChanged(supported[index]) },
        compactMode = compactMode,
        minimumIndex = if (onRangeChanged != null) {
            selectedMinimum?.let {
                (supported.indexOf(it).coerceAtLeast(0) + rangeOffset).coerceAtMost(currentIndex)
            } ?: 0
        } else null,
        onRangeChange = { minimum, maximum ->
            val newMinimum = if (minimum == 0) null else supported[minimum - rangeOffset]
            // Stock is only a minimum stop. Maximums start at the first writable frequency.
            val requestedMaximum = supported[(maximum - rangeOffset).coerceAtLeast(0)]
            // Some kernels advertise an additional repair floor which is not a selectable maximum.
            val newMaximum = maximums.firstOrNull { it >= requestedMaximum } ?: maximums.last()
            onRangeChanged?.invoke(newMinimum, newMaximum)
        },
        hasExplicitMinimum = selectedMinimum != null,
        minimumLabel = "Cluster ${policy.id} minimum",
        maximumLabel = "Cluster ${policy.id} maximum",
        tagId = policy.id.toString(),
        footer = if (policy.availableGovernors.isNotEmpty() && onGovernorChanged != null) ({
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                GovernorPicker(
                    selected = selectedGovernor, available = policy.availableGovernors, onSelected = onGovernorChanged,
                    label = "Cluster ${policy.id} governor",
                )
            }
        }) else null,
    )
}

@Composable
private fun TunerFrequencyCard(
    title: String,
    actualLabel: String,
    selectedLabel: String,
    valueIndex: Int,
    maxIndex: Int,
    onIndexChange: (Int) -> Unit,
    compactMode: Boolean,
    minimumIndex: Int? = null,
    selectedMinimumLabel: String? = null,
    onRangeChange: (Int, Int) -> Unit = { _, _ -> },
    hasExplicitMinimum: Boolean = false,
    minimumLabel: String = "Minimum",
    maximumLabel: String = "Maximum",
    tagId: String = "frequency",
    footer: (@Composable () -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val stock = valueIndex >= maxIndex && !hasExplicitMinimum
    val sliderColor = if (stock) colorScheme.onSurfaceVariant.copy(alpha = 0.58f) else colorScheme.primary
    CtRowSurface(
        minimumHeight = 62.dp,
        shape = RoundedCornerShape(20.dp),
        contentPadding = PaddingValues(0.dp),
    ) {
        CompositionLocalProvider(
            LocalMinimumInteractiveComponentSize provides if (compactMode) Dp.Unspecified else 48.dp,
        ) {
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                val tightRow = maxWidth < 420.dp
                val veryTightRow = maxWidth < 340.dp
                val horizontalGap = when {
                    veryTightRow -> 4.dp
                    tightRow -> 5.dp
                    else -> 6.dp
                }
                val labelColumnWidth = when {
                    veryTightRow -> 72.dp
                    tightRow -> 84.dp
                    else -> 96.dp
                }
                val valueColumnWidth = if (minimumIndex != null) 112.dp else when {
                    veryTightRow -> 58.dp
                    tightRow -> 66.dp
                    else -> 76.dp
                }
                val stackedRange = veryTightRow && minimumIndex != null
                val frequencyControl: @Composable (Modifier) -> Unit = { sliderModifier ->
                    if (minimumIndex != null) {
                        CtRangeSlider(
                            value = minimumIndex.toFloat()..valueIndex.toFloat(),
                            onValueChange = { range -> onRangeChange(range.start.roundToInt().coerceIn(0, maxIndex), range.endInclusive.roundToInt().coerceIn(0, maxIndex)) },
                            valueRange = 0f..maxIndex.coerceAtLeast(1).toFloat(),
                            steps = (maxIndex - 1).coerceAtLeast(0),
                            enabled = maxIndex > 0,
                            minimumLabel = minimumLabel, maximumLabel = maximumLabel,
                            minimumTag = "frequency_min_$tagId", maximumTag = "frequency_max_$tagId",
                            stock = stock && !hasExplicitMinimum,
                            modifier = sliderModifier.testTag("frequency_range_$tagId"),
                        )
                    } else {
                        TunerFrequencySlider(valueIndex, maxIndex, onIndexChange, sliderModifier)
                    }
                }
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 62.dp)
                            .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = if (stackedRange) Modifier.weight(1f) else Modifier.width(labelColumnWidth),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            androidx.compose.material3.Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            androidx.compose.material3.Text(
                                text = "Now $actualLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant.copy(alpha = 0.84f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!stackedRange) frequencyControl(Modifier.weight(1f))
                        Column(
                            modifier = Modifier.width(valueColumnWidth),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            horizontalAlignment = Alignment.End,
                        ) {
                            if (selectedMinimumLabel != null) Text(
                                text = "min: $selectedMinimumLabel",
                                modifier = Modifier.fillMaxWidth().testTag("frequency_min_value_$tagId"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = sliderColor,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (selectedMinimumLabel != null) "max: $selectedLabel" else selectedLabel,
                                modifier = Modifier.fillMaxWidth().testTag("frequency_max_value_$tagId"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = sliderColor,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (stackedRange) frequencyControl(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                    footer?.invoke()
                }
            }
        }
    }
}

@Composable
private fun TunerFrequencySlider(
    valueIndex: Int,
    maxIndex: Int,
    onIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val sliderColor = if (valueIndex >= maxIndex) colorScheme.onSurfaceVariant.copy(alpha = 0.58f) else colorScheme.primary
    val density = LocalDensity.current
    val trackHeight = with(density) { 4.dp.toPx() }
    val tickRadius = with(density) { 1.4.dp.toPx() }
    val thumbRadius = with(density) { 7.dp.toPx() }
    val cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)

    BoxWithConstraints(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics {
                val rangeMax = maxIndex.coerceAtLeast(0).toFloat()
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = valueIndex.coerceIn(0, maxIndex.coerceAtLeast(0)).toFloat(),
                    range = 0f..rangeMax,
                    steps = (maxIndex - 1).coerceAtLeast(0),
                )
                setProgress { targetValue ->
                    onIndexChange(targetValue.roundToInt().coerceIn(0, maxIndex.coerceAtLeast(0)))
                    true
                }
            }
            .pointerInput(maxIndex) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    fun indexAt(x: Float): Int = if (maxIndex <= 0) {
                        0
                    } else {
                        ((x / width) * maxIndex).roundToInt().coerceIn(0, maxIndex)
                    }
                    onIndexChange(indexAt(down.position.x))
                    val pointerId = down.id
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId }
                        if (change != null) {
                            onIndexChange(indexAt(change.position.x))
                            change.consume()
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .align(Alignment.Center),
        ) {
            val centerY = size.height / 2f
            val clampedMax = maxIndex.coerceAtLeast(1)
            val progress = valueIndex.coerceIn(0, clampedMax).toFloat() / clampedMax.toFloat()
            val thumbX = size.width * progress
            drawRoundRect(
                color = colorScheme.outlineVariant.copy(alpha = 0.34f),
                topLeft = Offset(0f, centerY - trackHeight / 2f),
                size = Size(size.width, trackHeight),
                cornerRadius = cornerRadius,
            )
            drawRoundRect(
                color = sliderColor,
                topLeft = Offset(0f, centerY - trackHeight / 2f),
                size = Size(thumbX, trackHeight),
                cornerRadius = cornerRadius,
            )
            if (maxIndex > 1) {
                for (index in 0..maxIndex) {
                    val tickX = size.width * (index.toFloat() / maxIndex.toFloat())
                    drawCircle(
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.14f),
                        radius = tickRadius,
                        center = Offset(tickX, centerY),
                    )
                }
            }
            drawCircle(color = sliderColor, radius = thumbRadius, center = Offset(thumbX, centerY))
        }
    }
}

@Composable
internal fun TunerGpuPolicyCard(
    policy: GpuPolicyInfo,
    selectedValue: Int,
    actualValue: Int = selectedValue,
    onValueChanged: (Int) -> Unit,
    compactMode: Boolean = false,
    selectedGovernor: String? = null,
    onGovernorChanged: ((String?) -> Unit)? = null,
) {
    val supported = policy.supportedFrequenciesHz.filter { it <= policy.selectableMaxFrequencyHz }
        .ifEmpty { listOf(policy.selectableMaxFrequencyHz) }.distinct().sorted()
    val selected = selectedValue.coerceIn(supported.first(), supported.last())
    val currentIndex = supported.indexOf(selected).takeIf { it >= 0 }
        ?: supported.indexOfLast { it <= selected }.coerceAtLeast(0)
    TunerFrequencyCard(
        title = "GPU",
        actualLabel = formatGpuFrequency(actualValue),
        selectedLabel = formatGpuFrequency(selected, policy),
        valueIndex = currentIndex,
        maxIndex = supported.lastIndex.coerceAtLeast(0),
        onIndexChange = { index ->
            onValueChanged(supported[index.coerceIn(0, supported.lastIndex)])
        },
        compactMode = compactMode,
        footer = if (policy.availableGovernors.isNotEmpty() && onGovernorChanged != null) ({
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                GovernorPicker(selectedGovernor, policy.availableGovernors, onGovernorChanged, "GPU governor")
            }
        }) else null,
    )
}

@Composable
private fun GovernorPicker(selected: String?, available: List<String>, onSelected: (String?) -> Unit, label: String) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.semantics { contentDescription = label },
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text("Governor: ${selected ?: "Default"} ▾", style = MaterialTheme.typography.labelSmall)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Default") }, onClick = { onSelected(null); expanded = false })
            available.forEach { governor ->
                DropdownMenuItem(text = { Text(governor) }, onClick = { onSelected(governor); expanded = false })
            }
        }
    }
}

internal fun formatCpuRange(minimum: Int, maximum: Int, policy: CpuPolicyInfo?, percent: Boolean = false): String {
    val lower = formatFrequency(minimum, policy = policy, displayAsPercent = percent, showStockLabel = false)
    val upper = formatFrequency(maximum, policy = policy, displayAsPercent = percent, showStockLabel = false)
    return if (lower.endsWith(" GHz") && upper.endsWith(" GHz")) "${lower.removeSuffix(" GHz")}–$upper" else "$lower–$upper"
}

internal fun formatGpuFrequency(valueHz: Int, policy: GpuPolicyInfo? = null): String {
    if (policy != null && valueHz >= policy.selectableMaxFrequencyHz) return "Stock"
    val mhz = valueHz / 1_000_000f
    return if (mhz >= 1000f) "${"%.1f".format(mhz / 1000f)} GHz" else "${mhz.roundToInt()} MHz"
}
