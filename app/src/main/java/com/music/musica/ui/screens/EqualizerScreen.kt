package com.music.musica.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.music.musica.R
import com.music.musica.core.settings.UserSettings
import com.music.musica.playback.EqLayout
import com.music.musica.playback.EqualizerMode
import com.music.musica.playback.EqualizerPreset
import com.music.musica.ui.components.FrostedCircleButton
import com.music.musica.ui.components.IosSwitch
import com.music.musica.ui.components.PillSegmentedControl
import com.music.musica.ui.components.glassCard
import dev.chrisbanes.haze.HazeState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * In-app DSP Equalizer screen with two synchronized control modes driving the same
 * 10-slot State-Variable Filter cascade:
 * - Dynamic: 2D Tone Pad (warm/bright tilt + mid contour) with Broad / Focused bandwidth
 * - Manual: 7-band signed vertical faders with 16 built-in presets & reset
 * Plus stereo L/R balance and an escape hatch to Android's System Equalizer panel.
 */
@Composable
fun EqualizerScreen(
    settings: UserSettings,
    hazeState: HazeState?,
    frostedGlassEnabled: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetMode: (EqualizerMode) -> Unit,
    onSetTone: (Int, Int) -> Unit,
    onSetFocused: (Boolean) -> Unit,
    onSetBands: (List<Float>) -> Unit,
    onResetFlat: () -> Unit,
    onSetBalance: (Float) -> Unit,
    onOpenPresets: () -> Unit,
    onOpenSystemEqualizer: () -> Unit,
) {
    val enabled = settings.equalizerEnabled
    val mode = settings.equalizerMode
    val preset = settings.equalizerPreset
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        EqualizerTopBar(
            title = stringResource(R.string.equalizer_title),
            hazeState = hazeState,
            frostedGlassEnabled = frostedGlassEnabled,
            onBack = onBack,
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = bottomPadding + 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            EqCardGroup(
                footer = stringResource(R.string.equalizer_footer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = enabled,
                            role = Role.Switch,
                            onValueChange = { next ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSetEnabled(next)
                            },
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = stringResource(R.string.equalizer_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    IosSwitch(
                        checked = enabled,
                        onCheckedChange = onSetEnabled,
                        interactive = false,
                    )
                }
            }

            val controlsAlpha by animateFloatAsState(
                targetValue = if (enabled) 1f else 0.38f,
                animationSpec = tween(220),
                label = "equalizerControlsAlpha",
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = controlsAlpha },
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                PillSegmentedControl(
                    options = listOf(
                        stringResource(R.string.equalizer_dynamic),
                        stringResource(R.string.equalizer_manual),
                    ),
                    selectedIndex = EqualizerMode.entries.indexOf(mode),
                    enabled = enabled,
                    onSelect = { idx ->
                        if (enabled) onSetMode(EqualizerMode.entries[idx])
                    },
                )

                when (mode) {
                    EqualizerMode.DYNAMIC -> {
                        EqCardGroup(
                            header = stringResource(R.string.equalizer_tone),
                            footer = stringResource(
                                if (settings.equalizerFocused) {
                                    R.string.equalizer_focused_footer
                                } else {
                                    R.string.equalizer_broad_footer
                                },
                            ),
                        ) {
                            TonePad(
                                x = settings.equalizerToneX,
                                y = settings.equalizerToneY,
                                enabled = enabled,
                                onChange = onSetTone,
                            )
                            ToneReadout(
                                x = settings.equalizerToneX,
                                y = settings.equalizerToneY,
                            )
                            EqDivider()
                            EqChoiceRow(
                                label = stringResource(R.string.equalizer_broad),
                                selected = !settings.equalizerFocused,
                                enabled = enabled,
                                onClick = { onSetFocused(false) },
                            )
                            EqDivider()
                            EqChoiceRow(
                                label = stringResource(R.string.equalizer_focused),
                                selected = settings.equalizerFocused,
                                enabled = enabled,
                                onClick = { onSetFocused(true) },
                            )
                        }
                    }

                    EqualizerMode.MANUAL -> {
                        EqCardGroup {
                            EqNavRow(
                                icon = Icons.Rounded.GraphicEq,
                                title = stringResource(R.string.equalizer_preset),
                                value = equalizerPresetLabel(preset),
                                enabled = enabled,
                                onClick = onOpenPresets,
                            )
                        }

                        EqCardGroup(
                            header = stringResource(R.string.equalizer_bands),
                            footer = stringResource(R.string.equalizer_bands_footer),
                        ) {
                            BandSliders(
                                bands = settings.equalizerBands,
                                enabled = enabled,
                                onChange = onSetBands,
                            )
                            EqDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = enabled) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onResetFlat()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.equalizer_reset),
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }

                EqCardGroup(
                    header = stringResource(R.string.equalizer_balance),
                    footer = stringResource(R.string.equalizer_balance_footer),
                ) {
                    BalanceControl(
                        balance = settings.equalizerBalance,
                        enabled = enabled,
                        onChange = onSetBalance,
                    )
                }
            }

            // Always active regardless of the in-app equalizer toggle
            EqCardGroup(
                footer = stringResource(R.string.equalizer_system_footer),
            ) {
                EqNavRow(
                    icon = Icons.Rounded.GraphicEq,
                    title = stringResource(R.string.settings_equalizer),
                    subtitle = stringResource(R.string.settings_equalizer_desc),
                    enabled = true,
                    onClick = onOpenSystemEqualizer,
                )
            }
        }
    }
}

/**
 * Full-page list of built-in equalizer presets; tapping any preset applies it immediately
 * and navigates back to [EqualizerScreen].
 */
@Composable
fun EqualizerPresetScreen(
    selectedPreset: EqualizerPreset,
    hazeState: HazeState?,
    frostedGlassEnabled: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onSelectPreset: (EqualizerPreset) -> Unit,
) {
    val options = EqualizerPreset.entries.filter {
        it != EqualizerPreset.CUSTOM || selectedPreset == EqualizerPreset.CUSTOM
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        EqualizerTopBar(
            title = stringResource(R.string.equalizer_preset),
            hazeState = hazeState,
            frostedGlassEnabled = frostedGlassEnabled,
            onBack = onBack,
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = bottomPadding + 24.dp),
        ) {
            EqCardGroup {
                options.forEachIndexed { idx, preset ->
                    if (idx > 0) EqDivider()
                    EqChoiceRow(
                        label = equalizerPresetLabel(preset),
                        selected = preset == selectedPreset,
                        enabled = preset != EqualizerPreset.CUSTOM,
                        onClick = { onSelectPreset(preset) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun equalizerPresetLabel(preset: EqualizerPreset): String = stringResource(
    when (preset) {
        EqualizerPreset.FLAT -> R.string.eq_preset_flat
        EqualizerPreset.ACOUSTIC -> R.string.eq_preset_acoustic
        EqualizerPreset.BASS_BOOST -> R.string.eq_preset_bass_boost
        EqualizerPreset.BASS_CUT -> R.string.eq_preset_bass_cut
        EqualizerPreset.VOCAL -> R.string.eq_preset_vocal
        EqualizerPreset.TREBLE_BOOST -> R.string.eq_preset_treble_boost
        EqualizerPreset.TREBLE_CUT -> R.string.eq_preset_treble_cut
        EqualizerPreset.LOUDNESS -> R.string.eq_preset_loudness
        EqualizerPreset.SPOKEN_WORD -> R.string.eq_preset_spoken_word
        EqualizerPreset.ELECTRONIC -> R.string.eq_preset_electronic
        EqualizerPreset.ROCK -> R.string.eq_preset_rock
        EqualizerPreset.HIP_HOP -> R.string.eq_preset_hip_hop
        EqualizerPreset.JAZZ -> R.string.eq_preset_jazz
        EqualizerPreset.CLASSICAL -> R.string.eq_preset_classical
        EqualizerPreset.SMALL_SPEAKERS -> R.string.eq_preset_small_speakers
        EqualizerPreset.LATE_NIGHT -> R.string.eq_preset_late_night
        EqualizerPreset.CUSTOM -> R.string.eq_preset_custom
    },
)

@Composable
internal fun equalizerSummarySubtitle(settings: UserSettings): String {
    if (!settings.equalizerEnabled) return stringResource(R.string.equalizer_status_off)
    return when (settings.equalizerMode) {
        EqualizerMode.DYNAMIC -> stringResource(R.string.equalizer_dynamic)
        EqualizerMode.MANUAL -> "${stringResource(R.string.equalizer_manual)} · ${equalizerPresetLabel(settings.equalizerPreset)}"
    }
}

// ---- Shared Building Blocks ----

@Composable
private fun EqualizerTopBar(
    title: String,
    hazeState: HazeState?,
    frostedGlassEnabled: Boolean,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostedCircleButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.action_back),
            hazeState = hazeState,
            frostedGlassEnabled = frostedGlassEnabled,
            onClick = onBack,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EqCardGroup(
    header: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (!header.isNullOrBlank()) {
            Text(
                text = header,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glassCard(RoundedCornerShape(18.dp)),
            content = content,
        )
        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
            )
        }
    }
}

@Composable
private fun EqDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
    )
}

@Composable
private fun EqNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    value: String = "",
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun EqChoiceRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) {
                if (!selected) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ---- Dynamic Tone Pad ----

@Composable
private fun TonePad(
    x: Int,
    y: Int,
    enabled: Boolean,
    onChange: (Int, Int) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant
    val puckColor = Color.White
    val puckStrokeColor = if (isDark) Color.Transparent else Color.Black.copy(alpha = 0.12f)
    val shadowColor = Color.Black.copy(alpha = if (isDark) 0.28f else 0.16f)
    val steps = EqLayout.TONE_STEPS

    var draftX by remember { androidx.compose.runtime.mutableIntStateOf(x) }
    var draftY by remember { androidx.compose.runtime.mutableIntStateOf(y) }
    var dragging by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(x, y) {
        if (!dragging) {
            draftX = x
            draftY = y
        }
    }
    val currentOnChange by rememberUpdatedState(onChange)

    val animatedX by animateFloatAsState(
        targetValue = draftX.toFloat(),
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessHigh),
        label = "tonePadX",
    )
    val animatedY by animateFloatAsState(
        targetValue = draftY.toFloat(),
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessHigh),
        label = "tonePadY",
    )

    val tonePadDescription = stringResource(R.string.equalizer_tone)
    val toneStateDescription = stringResource(R.string.equalizer_tone_state, draftX, draftY)
    val toneWarmerLabel = stringResource(R.string.equalizer_tone_warmer)
    val toneBrighterLabel = stringResource(R.string.equalizer_tone_brighter)
    val toneMorePresenceLabel = stringResource(R.string.equalizer_tone_more_presence)
    val toneLessPresenceLabel = stringResource(R.string.equalizer_tone_less_presence)
    val toneResetLabel = stringResource(R.string.equalizer_tone_reset)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 18.dp)
            .height(PAD_HEIGHT)
            .testTag("eq_tone_pad")
            .semantics(mergeDescendants = true) {
                contentDescription = tonePadDescription
                stateDescription = toneStateDescription
                if (!enabled) {
                    disabled()
                } else {
                    customActions = listOf(
                        CustomAccessibilityAction(toneWarmerLabel) {
                            if (x > -steps) {
                                onChange(x - 1, y)
                                true
                            } else {
                                false
                            }
                        },
                        CustomAccessibilityAction(toneBrighterLabel) {
                            if (x < steps) {
                                onChange(x + 1, y)
                                true
                            } else {
                                false
                            }
                        },
                        CustomAccessibilityAction(toneMorePresenceLabel) {
                            if (y < steps) {
                                onChange(x, y + 1)
                                true
                            } else {
                                false
                            }
                        },
                        CustomAccessibilityAction(toneLessPresenceLabel) {
                            if (y > -steps) {
                                onChange(x, y - 1)
                                true
                            } else {
                                false
                            }
                        },
                        CustomAccessibilityAction(toneResetLabel) {
                            if (x != 0 || y != 0) {
                                onChange(0, 0)
                                true
                            } else {
                                false
                            }
                        },
                    )
                }
            }
            .pointerInput(steps, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    dragging = true
                    try {
                        var lastX = draftX
                        var lastY = draftY
                        fun report(offset: Offset) {
                            val (newX, newY) = stepAt(offset, size.toSize(), PUCK_RADIUS.toPx(), steps)
                            if (newX != lastX || newY != lastY) {
                                lastX = newX
                                lastY = newY
                                draftX = newX
                                draftY = newY
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnChange(newX, newY)
                            }
                        }
                        report(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (change.positionChanged()) {
                                change.consume()
                                report(change.position)
                            }
                        }
                    } finally {
                        dragging = false
                    }
                }
            },
    ) {
        val inset = PUCK_RADIUS.toPx()
        val usableWidth = size.width - inset * 2
        val usableHeight = size.height - inset * 2
        val columns = steps * 2
        val dotRadius = DOT_RADIUS.toPx()

        for (column in 0..columns) {
            for (row in 0..columns) {
                val onAxis = column == steps || row == steps
                drawCircle(
                    color = dotColor.copy(alpha = if (onAxis) 0.58f else 0.28f),
                    radius = dotRadius,
                    center = Offset(
                        inset + usableWidth * column / columns,
                        inset + usableHeight * row / columns,
                    ),
                )
            }
        }

        val puckCentre = Offset(
            inset + usableWidth * (animatedX + steps) / columns,
            inset + usableHeight * (steps - animatedY) / columns,
        )
        for (ring in 3 downTo 1) {
            drawCircle(
                color = shadowColor.copy(alpha = shadowColor.alpha / ring),
                radius = inset + ring * 2f,
                center = puckCentre.copy(y = puckCentre.y + ring),
            )
        }
        drawCircle(color = puckColor, radius = inset, center = puckCentre)
        if (puckStrokeColor.alpha > 0f) {
            drawCircle(
                color = puckStrokeColor,
                radius = inset,
                center = puckCentre,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

private fun stepAt(offset: Offset, size: Size, inset: Float, steps: Int): Pair<Int, Int> {
    val usableWidth = (size.width - inset * 2).coerceAtLeast(1f)
    val usableHeight = (size.height - inset * 2).coerceAtLeast(1f)
    val fractionX = ((offset.x - inset) / usableWidth).coerceIn(0f, 1f)
    val fractionY = ((offset.y - inset) / usableHeight).coerceIn(0f, 1f)
    val x = (fractionX * steps * 2).roundToInt() - steps
    val y = steps - (fractionY * steps * 2).roundToInt()
    return x to y
}

@Composable
private fun ToneReadout(x: Int, y: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Waves,
            contentDescription = stringResource(R.string.equalizer_tilt),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = signed(x),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(24.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ShowChart,
            contentDescription = stringResource(R.string.equalizer_contour),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = signed(y),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun signed(value: Int): String = if (value > 0) "+$value" else value.toString()

// ---- Manual 7-Band Vertical Faders ----

@Composable
private fun BandSliders(
    bands: List<Float>,
    enabled: Boolean,
    onChange: (List<Float>) -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val draftBands = remember {
        androidx.compose.runtime.mutableStateListOf<Float>().apply {
            addAll(List(EqLayout.MANUAL_COUNT) { idx -> bands.getOrElse(idx) { 0f } })
        }
    }
    var activeDragCount by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(bands) {
        if (activeDragCount == 0) {
            for (i in 0 until EqLayout.MANUAL_COUNT) {
                draftBands[i] = bands.getOrElse(i) { 0f }
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        EqLayout.MANUAL_BANDS_HZ.forEachIndexed { index, hz ->
            val value = draftBands.getOrElse(index) { 0f }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = formatGain(value, locale),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = if (abs(value) < 0.05f) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 1,
                )
                Spacer(Modifier.height(8.dp))
                val bandFreqLabel = formatFrequency(hz, locale)
                BandFader(
                    bandLabel = bandFreqLabel,
                    value = value,
                    enabled = enabled,
                    onDragStateChange = { dragging ->
                        activeDragCount = (activeDragCount + if (dragging) 1 else -1).coerceAtLeast(0)
                    },
                    onChange = { updated ->
                        draftBands[index] = updated
                        onChange(draftBands.toList())
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = bandFreqLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun BandFader(
    bandLabel: String,
    value: Float,
    enabled: Boolean,
    onDragStateChange: (Boolean) -> Unit = {},
    onChange: (Float) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val fillColor = MaterialTheme.colorScheme.primary
    val knobColor = Color.White
    val knobStroke = if (isDark) Color.Transparent else Color.Black.copy(alpha = 0.12f)
    val range = EqLayout.MANUAL_RANGE_DB
    val latest by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnDragStateChange by rememberUpdatedState(onDragStateChange)
    val dbStateText = "%+.1f dB".format(value)
    val bandDescription = stringResource(R.string.equalizer_band_description, bandLabel)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(FADER_HEIGHT)
            .testTag("eq_band_$bandLabel")
            .semantics(mergeDescendants = true) {
                contentDescription = bandDescription
                stateDescription = dbStateText
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = value.coerceIn(-range, range),
                    range = -range..range,
                    steps = (range * 2f).toInt(),
                )
                if (!enabled) {
                    disabled()
                } else {
                    setProgress { target ->
                        val snapped = snapGain(target.coerceIn(-range, range), range)
                        onChange(snapped)
                        true
                    }
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    currentOnDragStateChange(true)
                    try {
                        var last = latest
                        fun report(offset: Offset) {
                            val inset = KNOB_RADIUS.toPx()
                            val usable = (size.height - inset * 2).coerceAtLeast(1f)
                            val fraction = ((offset.y - inset) / usable).coerceIn(0f, 1f)
                            val raw = (1f - fraction * 2f) * range
                            val snapped = snapGain(raw, range)
                            if (abs(snapped - last) > 0.001f) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                last = snapped
                                currentOnChange(snapped)
                            }
                        }
                        report(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (change.positionChanged()) {
                                change.consume()
                                report(change.position)
                            }
                        }
                    } finally {
                        currentOnDragStateChange(false)
                    }
                }
            },
    ) {
        val inset = KNOB_RADIUS.toPx()
        val usable = size.height - inset * 2
        val centreY = inset + usable / 2f
        val trackWidth = TRACK_WIDTH.toPx()
        val centreX = size.width / 2f
        val knobY = inset + usable * (1f - (value / range + 1f) / 2f)

        drawRoundRect(
            color = trackColor,
            topLeft = Offset(centreX - trackWidth / 2f, inset),
            size = Size(trackWidth, usable),
            cornerRadius = CornerRadius(trackWidth / 2f),
        )
        if (abs(value) > 0.05f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(centreX - trackWidth / 2f, minOf(centreY, knobY)),
                size = Size(trackWidth, abs(centreY - knobY)),
                cornerRadius = CornerRadius(trackWidth / 2f),
            )
        }
        drawLine(
            color = trackColor.copy(alpha = 0.9f),
            start = Offset(centreX - trackWidth, centreY),
            end = Offset(centreX + trackWidth, centreY),
            strokeWidth = 1.dp.toPx(),
        )
        drawCircle(
            color = Color.Black.copy(alpha = 0.18f),
            radius = inset + 1.5f,
            center = Offset(centreX, knobY + 1.5f),
        )
        drawCircle(color = knobColor, radius = inset, center = Offset(centreX, knobY))
        if (knobStroke.alpha > 0f) {
            drawCircle(
                color = knobStroke,
                radius = inset,
                center = Offset(centreX, knobY),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

private fun snapGain(raw: Float, range: Float): Float {
    if (abs(raw) < ZERO_DETENT_DB) return 0f
    return ((raw * 2f).roundToInt() / 2f).coerceIn(-range, range)
}

private fun formatGain(value: Float, locale: Locale): String = when {
    abs(value) < 0.05f -> "0"
    value > 0f -> "+" + trimGain(value, locale)
    else -> trimGain(value, locale)
}

private fun trimGain(value: Float, locale: Locale): String =
    if (abs(value - value.roundToInt()) < 0.05f) {
        value.roundToInt().toString()
    } else {
        String.format(locale, "%.1f", value)
    }

private fun formatFrequency(hz: Float, locale: Locale): String = when {
    hz < 1_000f -> hz.roundToInt().toString()
    hz % 1_000f == 0f -> "${(hz / 1_000f).roundToInt()}k"
    else -> String.format(locale, "%.1fk", hz / 1_000f)
}

// ---- Stereo Balance Control ----

@Composable
private fun BalanceControl(
    balance: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val locale = LocalLocale.current.platformLocale
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val fillColor = MaterialTheme.colorScheme.primary
    val knobColor = Color.White
    val knobStroke = if (isDark) Color.Transparent else Color.Black.copy(alpha = 0.12f)
    var draftBalance by remember { androidx.compose.runtime.mutableFloatStateOf(balance) }
    var dragging by remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(balance) {
        if (!dragging) draftBalance = balance
    }
    val currentOnChange by rememberUpdatedState(onChange)

    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.equalizer_balance_left),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = String.format(locale, "%.2f", draftBalance),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.equalizer_balance_right),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(4.dp))
        val balanceLabel = stringResource(R.string.equalizer_balance)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("eq_balance_slider")
                .semantics(mergeDescendants = true) {
                    contentDescription = balanceLabel
                    stateDescription = String.format(locale, "%.2f", draftBalance)
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = draftBalance.coerceIn(-1f, 1f),
                        range = -1f..1f,
                        steps = 20,
                    )
                    if (!enabled) {
                        disabled()
                    } else {
                        setProgress { target ->
                            val clamped = target.coerceIn(-1f, 1f)
                            val snapped = if (abs(clamped) < BALANCE_DETENT) 0f else clamped
                            draftBalance = snapped
                            currentOnChange(snapped)
                            true
                        }
                    }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        var dragStarted = false
                        var cancelledByVertical = false
                        var lastDraft = draftBalance
                        var lastPersisted = draftBalance
                        fun computeBalance(x: Float): Float {
                            val inset = KNOB_RADIUS.toPx()
                            val usable = (size.width - inset * 2).coerceAtLeast(1f)
                            val fraction = ((x - inset) / usable).coerceIn(0f, 1f)
                            val raw = fraction * 2f - 1f
                            return if (abs(raw) < BALANCE_DETENT) 0f else raw
                        }
                        fun updateDraft(x: Float, forcePersist: Boolean) {
                            val snapped = computeBalance(x)
                            if (snapped == 0f && lastDraft != 0f) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            lastDraft = snapped
                            draftBalance = snapped
                            if (forcePersist || abs(snapped - lastPersisted) >= 0.04f || snapped == 0f) {
                                lastPersisted = snapped
                                currentOnChange(snapped)
                            }
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) {
                                    cancelledByVertical = true
                                    break
                                }
                                if (!change.pressed) {
                                    change.consume()
                                    updateDraft(change.position.x, forcePersist = true)
                                    break
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (!dragStarted) {
                                    if (abs(dy) > slop && abs(dy) > abs(dx)) {
                                        cancelledByVertical = true
                                        break
                                    }
                                    if (abs(dx) > slop) {
                                        dragStarted = true
                                        dragging = true
                                        change.consume()
                                        updateDraft(change.position.x, forcePersist = false)
                                    }
                                } else if (change.positionChanged()) {
                                    change.consume()
                                    updateDraft(change.position.x, forcePersist = false)
                                }
                            }
                        } finally {
                            if (dragStarted && !cancelledByVertical && abs(lastDraft - lastPersisted) > 0.001f) {
                                currentOnChange(lastDraft)
                            }
                            dragging = false
                        }
                    }
                },
        ) {
            val inset = KNOB_RADIUS.toPx()
            val usable = size.width - inset * 2
            val centreY = size.height / 2f
            val centreX = inset + usable / 2f
            val trackHeight = TRACK_WIDTH.toPx()
            val knobX = inset + usable * (draftBalance + 1f) / 2f

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(inset, centreY - trackHeight / 2f),
                size = Size(usable, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f),
            )
            if (abs(draftBalance) > 0.004f) {
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(minOf(centreX, knobX), centreY - trackHeight / 2f),
                    size = Size(abs(centreX - knobX), trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f),
                )
            }
            drawCircle(
                color = Color.Black.copy(alpha = 0.18f),
                radius = inset + 1.5f,
                center = Offset(knobX, centreY + 1.5f),
            )
            drawCircle(color = knobColor, radius = inset, center = Offset(knobX, centreY))
            if (knobStroke.alpha > 0f) {
                drawCircle(
                    color = knobStroke,
                    radius = inset,
                    center = Offset(knobX, centreY),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}

private val PAD_HEIGHT = 220.dp
private val PUCK_RADIUS = 18.dp
private val DOT_RADIUS = 2.5.dp
private val FADER_HEIGHT = 150.dp
private val TRACK_WIDTH = 5.dp
private val KNOB_RADIUS = 10.dp
private const val ZERO_DETENT_DB = 0.6f
private const val BALANCE_DETENT = 0.04f
