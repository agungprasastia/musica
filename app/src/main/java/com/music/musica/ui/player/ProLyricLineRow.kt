package com.music.musica.ui.player

import android.graphics.RenderEffect as PlatformRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.musica.data.lyrics.LyricAlignment
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.SyncedLyricsParser
import kotlin.math.roundToInt

private const val LYRIC_SETTLE_MS = 400
private const val BACKING_LEAD_MS = 250L
private const val BACKING_OPEN_MS = 400
private const val BACKING_CLOSE_MS = 450
private const val INACTIVE_SCALE = 0.98f
private const val PRESSED_SCALE = 0.96f
private const val BROWSING_ALPHA = 0.80f
private val DUET_LANE = 44.dp
private val LINE_FALLOFF_ALPHA = floatArrayOf(1.0f, 0.78f, 0.66f, 0.56f, 0.50f, 0.46f)
private val LINE_FALLOFF_BLUR_DP = floatArrayOf(0f, 0.75f, 1.0f, 1.3f, 1.6f)
private const val BLUR_QUANTIZE_STEP_DP = 0.2f
private const val BLUR_MAX_STEPS = 10

// Shared immutable RenderEffect cache (API 31+) keyed by quantized 0.2dp step to eliminate
// structural Modifier.blur node reconstruction when lines activate/deactivate.
private var cachedBlurDensity = -1f
private val cachedBlurSteps = arrayOfNulls<RenderEffect>(BLUR_MAX_STEPS + 1)

private fun cachedLyricBlurEffect(radiusDp: Float, density: Float): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || radiusDp < 0.1f) return null
    if (cachedBlurDensity != density) {
        cachedBlurDensity = density
        cachedBlurSteps.fill(null)
    }
    val step = (radiusDp / BLUR_QUANTIZE_STEP_DP).roundToInt().coerceIn(0, BLUR_MAX_STEPS)
    if (step == 0) return null
    return cachedBlurSteps[step] ?: run {
        val px = (step * BLUR_QUANTIZE_STEP_DP * density).coerceAtLeast(0.5f)
        PlatformRenderEffect.createBlurEffect(px, px, Shader.TileMode.DECAL)
            .asComposeRenderEffect()
            .also { cachedBlurSteps[step] = it }
    }
}

/**
 * Individual lyric row supporting duet alternating lanes, progressive depth blur, handover stagger,
 * translated/romanized sub-line accordions, and timed background vocal reveals.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ProLyricLineRow(
    line: LyricLine,
    subLine: LyricLine?,
    subRevealProvider: () -> Float,
    isSynced: Boolean,
    isActive: Boolean,
    isFocusLine: Boolean,
    distanceFromActive: Int,
    hasDuet: Boolean,
    clock: MutableLongState,
    blurEnabled: Boolean,
    isBrowsing: Boolean,
    picking: Boolean,
    selectedForShare: Boolean,
    reduceAnimation: Boolean,
    handoverOffsetProvider: () -> Float,
    particleProgressProvider: (() -> Float)?,
    particleSeed: Int,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    if (!isSynced && SyncedLyricsParser.isSectionHeader(line.text)) {
        val label = line.text.trim().removePrefix("[").removeSuffix("]").trim().uppercase()
        Box(
            modifier = Modifier
                .padding(horizontal = GLOW_ROOM, vertical = 4.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(Color.White.copy(alpha = 0.14f))
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.5.sp,
                    letterSpacing = 1.3.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White.copy(alpha = 0.80f),
            )
        }
        return
    }

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val alignEnd = hasDuet && line.alignment == LyricAlignment.END

    val targetScale = when {
        reduceAnimation -> 1f
        pressed -> PRESSED_SCALE
        !isSynced || isActive -> 1.0f
        else -> INACTIVE_SCALE
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = if (pressed) tween(120) else tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
        label = "lyric_row_scale",
    )

    val targetAlpha = when {
        picking -> if (selectedForShare) 1f else 0.42f
        !isSynced -> 0.95f
        isActive -> 1f
        isBrowsing -> BROWSING_ALPHA
        else -> LINE_FALLOFF_ALPHA[distanceFromActive.coerceIn(0, LINE_FALLOFF_ALPHA.lastIndex)]
    }
    val alpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (reduceAnimation) 0 else LYRIC_SETTLE_MS, easing = LYRIC_EASING),
        label = "lyric_row_alpha",
    )

    val targetBlurDp = when {
        !blurEnabled || isActive || reduceAnimation || Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> 0f
        else -> LINE_FALLOFF_BLUR_DP[distanceFromActive.coerceIn(0, LINE_FALLOFF_BLUR_DP.lastIndex)]
    }
    val blurDpState = animateFloatAsState(
        targetValue = targetBlurDp,
        animationSpec = tween(durationMillis = if (reduceAnimation) 0 else LYRIC_SETTLE_MS, easing = LYRIC_EASING),
        label = "lyric_row_blur",
    )
    val densityValue = LocalDensity.current.density

    val fontSize = when {
        line.isBackgroundVocal -> 23.sp
        isSynced -> 34.sp
        else -> 30.sp
    }
    val lineHeight = when {
        line.isBackgroundVocal -> 29.sp
        isSynced -> 41.sp
        else -> 38.sp
    }

    val startLanePad = if (hasDuet && alignEnd) DUET_LANE else 0.dp
    val endLanePad = if (hasDuet && !alignEnd) DUET_LANE else 0.dp
    val isRtlText = remember(line.text) { isRtlScript(line.text) }
    val physicalAlign = when {
        hasDuet && alignEnd -> TextAlign.Right
        hasDuet -> TextAlign.Left
        isRtlText -> TextAlign.Right
        else -> TextAlign.Left
    }

    val bgVocal = line.background
    val backingOpen by remember(bgVocal, isSynced, isActive, isFocusLine, picking) {
        derivedStateOf(structuralEqualityPolicy()) {
            when {
                bgVocal == null -> false
                !isSynced || picking -> true
                bgVocal.isWordSynced -> {
                    val now = clock.longValue
                    now >= (bgVocal.startMs - BACKING_LEAD_MS) && now < bgVocal.effectiveEndMs
                }
                else -> isActive || isFocusLine
            }
        }
    }
    val backingAnim = remember(bgVocal) { Animatable(if (backingOpen) 1f else 0f) }
    LaunchedEffect(backingOpen, reduceAnimation) {
        if (bgVocal == null) return@LaunchedEffect
        val target = if (backingOpen) 1f else 0f
        if (reduceAnimation) {
            backingAnim.snapTo(target)
        } else {
            backingAnim.animateTo(
                targetValue = target,
                animationSpec = if (backingOpen) {
                    tween(BACKING_OPEN_MS, easing = LYRIC_EASING)
                } else {
                    tween(BACKING_CLOSE_MS, easing = FastOutSlowInEasing)
                },
            )
        }
    }

    val subVisible by remember(subLine, subRevealProvider) {
        derivedStateOf { subLine != null && subRevealProvider() > 0.001f }
    }
    val backingVisible by remember(bgVocal, backingAnim) {
        derivedStateOf { bgVocal != null && backingAnim.value > 0.001f }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = startLanePad, end = endLanePad)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = handoverOffsetProvider()
                    transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0.5f)
                    renderEffect = cachedLyricBlurEffect(blurDpState.value, densityValue)
                }
                .alpha(alpha)
                .clip(RoundedCornerShape(14.dp))
                .then(
                    if (picking && selectedForShare) {
                        Modifier
                            .background(Color.White.copy(alpha = 0.16f))
                            .border(1.dp, Color.White.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (isSynced || picking) {
                        Modifier.combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onClick,
                            onLongClick = onLongPress,
                        )
                    } else {
                        Modifier.pointerInput(onLongPress) {
                            detectTapGestures(onLongPress = { onLongPress() })
                        }
                    },
                ),
            horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        ) {
            val glowEnabled = !reduceAnimation && blurEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            SweptLyricLine(
                line = line,
                clock = clock,
                isSynced = isSynced,
                isActive = isActive,
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = FontWeight.ExtraBold,
                textAlign = physicalAlign,
                unsungAlpha = 0.45f,
                enableWordLift = isSynced && !line.isBackgroundVocal && !reduceAnimation,
                enableGrowingWave = isSynced && !line.isBackgroundVocal && !reduceAnimation,
                enableBloom = glowEnabled && !line.isBackgroundVocal,
                particleProgressProvider = particleProgressProvider,
                particleSeed = particleSeed,
                modifier = Modifier.fillMaxWidth(),
            )

            if (subLine != null && subVisible) {
                val subRtl = remember(subLine.text) { isRtlScript(subLine.text) }
                val subAlign = when {
                    hasDuet && alignEnd -> TextAlign.Right
                    hasDuet -> TextAlign.Left
                    subRtl -> TextAlign.Right
                    else -> TextAlign.Left
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .revealAccordion(subRevealProvider, alignEnd = alignEnd),
                ) {
                    SweptLyricLine(
                        line = subLine,
                        clock = clock,
                        isSynced = isSynced,
                        isActive = isActive,
                        fontSize = 20.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = subAlign,
                        baseColor = Color.White.copy(alpha = 0.85f),
                        unsungAlpha = 0.48f,
                        enableWordLift = false,
                        enableGrowingWave = false,
                        enableBloom = false,
                        roomPadding = 4.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (bgVocal != null && backingVisible) {
                val cleanBg = remember(bgVocal) { bgVocal.withoutOuterParentheses() }
                val bgSub = subLine?.background?.takeIf { !it.text.equals(cleanBg.text, ignoreCase = true) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .revealAccordion({ backingAnim.value }, alignEnd = alignEnd),
                    horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
                ) {
                    SweptLyricLine(
                        line = cleanBg,
                        clock = clock,
                        isSynced = isSynced,
                        isActive = isActive || backingOpen,
                        fontSize = 23.sp,
                        lineHeight = 29.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = physicalAlign,
                        baseColor = Color.White.copy(alpha = 0.72f),
                        unsungAlpha = 0.45f,
                        enableWordLift = false,
                        enableGrowingWave = false,
                        enableBloom = false,
                        roomPadding = 4.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (bgSub != null && subVisible) {
                        Box(modifier = Modifier.revealAccordion(subRevealProvider, alignEnd = alignEnd)) {
                            SweptLyricLine(
                                line = bgSub,
                                clock = clock,
                                isSynced = isSynced,
                                isActive = isActive || backingOpen,
                                fontSize = 16.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = physicalAlign,
                                baseColor = Color.White.copy(alpha = 0.62f),
                                unsungAlpha = 0.48f,
                                enableWordLift = false,
                                enableGrowingWave = false,
                                enableBloom = false,
                                roomPadding = 2.dp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}
