package com.music.musica.ui.components

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.ui.components.backdrop.LocalAppBackdrop
import com.music.musica.ui.components.backdrop.LocalGlassPerformanceMode
import com.music.musica.ui.components.backdrop.OpticalGlassVariant
import com.music.musica.ui.components.backdrop.isOpticalGlassSupported
import com.music.musica.ui.components.backdrop.isRenderEffectGlassSupported
import com.music.musica.ui.components.backdrop.opticalLiquidGlass
import com.music.musica.ui.theme.MusicaAccentRed
import com.music.musica.ui.theme.MusicaAccentRedLight
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import kotlinx.coroutines.launch

private val GESTURE_BAR_FLOOR = 15.dp
private const val SCRIM_STOPS = 16

/**
 * App-wide Liquid Glass toggle provided at [com.music.musica.MusicaAppRoot] so every
 * tier (live blur chrome/overlays, specular buttons/inputs, and subtle glass cards)
 * respects the user's "Frosted Glass" setting synchronously.
 */
val LocalLiquidGlassEnabled = staticCompositionLocalOf { true }

/**
 * App-wide Reduce Animation signal combining the in-app setting and Android's system
 * `ANIMATOR_DURATION_SCALE == 0f` ("Remove animations") preference.
 */
val LocalReduceAnimation = staticCompositionLocalOf { false }

/**
 * True for root/feed content while an opaque fullscreen overlay (e.g. expanded Now Playing)
 * completely covers the viewport, allowing hidden infinite animations to pause with 0 VSync cost.
 */
val LocalBackgroundContentOccluded = compositionLocalOf { false }

/**
 * Bottom inset shared by floating bars and bottom fade scrim:
 * honors system navigation bar height while maintaining a 15dp floor when gesture hint is hidden.
 */
internal val floatingBarInsets: WindowInsets
    @Composable get() = WindowInsets.navigationBars.union(WindowInsets(bottom = GESTURE_BAR_FLOOR))

/**
 * High-contrast foreground color for icons and text sitting on translucent Liquid Glass surfaces
 * over arbitrary blurred artwork.
 */
@Composable
fun glassContentColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color.Black else Color.White

/**
 * Active tab / segment capsule fill on Liquid Glass: softly raised white lift in dark mode
 * and crisp subtle graphite contrast in light mode so active tabs stay unmistakable.
 */
@Composable
fun glassIndicatorColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color.Black.copy(alpha = 0.09f)
    } else {
        Color.White.copy(alpha = 0.16f)
    }

@Composable
internal fun rememberGlassRimBrush(isDark: Boolean): Brush = remember(isDark) {
    Brush.linearGradient(
        colorStops = if (isDark) {
            arrayOf(
                0.00f to Color.White.copy(alpha = 0.36f),
                0.34f to Color.White.copy(alpha = 0.09f),
                0.66f to Color.White.copy(alpha = 0.06f),
                1.00f to Color.White.copy(alpha = 0.24f),
            )
        } else {
            arrayOf(
                0.00f to Color.White.copy(alpha = 0.94f),
                0.45f to Color.Black.copy(alpha = 0.09f),
                1.00f to Color.White.copy(alpha = 0.74f),
            )
        },
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
    )
}

@Composable
internal fun rememberGlassSheenBrush(isDark: Boolean, subtle: Boolean = false): Brush = remember(isDark, subtle) {
    val alpha = when {
        isDark && subtle -> 0.045f
        isDark -> 0.085f
        subtle -> 0.16f
        else -> 0.28f
    }
    Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = alpha),
        0.44f to Color.Transparent,
    )
}

/**
 * Tier 2 — Zero-blur Specular Liquid Glass for floating controls, capsule search bars,
 * segmented controls, and player buttons sitting over stable or gradient backgrounds.
 * Shares the exact same smoked tint, vertical top sheen, and diagonal specular rim as
 * [frostedGlass] without triggering an extra GPU backdrop capture pass per scroll frame.
 */
@Composable
fun Modifier.lightweightGlass(
    shape: Shape,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    onDarkBackdrop: Boolean = false,
    floatingChrome: Boolean = false,
): Modifier {
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rim = rememberGlassRimBrush(isDark)
    val sheen = rememberGlassSheenBrush(isDark, subtle = floatingChrome)
    val base = this.clip(shape)
    return if (enabled) {
        val fill = when {
            floatingChrome && isDark -> Color(0xFF14141A).copy(alpha = 0.86f)
            floatingChrome -> Color(0xFFF6F6FA).copy(alpha = 0.90f)
            onDarkBackdrop -> Color.White.copy(alpha = 0.14f)
            isDark -> Color(0xFF18181D).copy(alpha = 0.72f)
            else -> Color(0xFFF6F6FA).copy(alpha = 0.84f)
        }
        base
            .background(fill)
            .background(sheen)
            .border(0.8.dp, rim, shape)
    } else {
        val fallback = if (onDarkBackdrop) {
            Color(0xFF222228).copy(alpha = 0.88f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
        base
            .background(fallback)
            .border(0.6.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), shape)
    }
}

/**
 * Tier 3 — Subtle Liquid Glass Card surface (0 GPU blur passes) for grouped containers
 * (Settings cards, Library links, Search Top Result, Detail spotlight/bio, Mood chips, Replay stats).
 */
@Composable
fun Modifier.glassCard(
    shape: Shape,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    onDarkBackdrop: Boolean = false,
): Modifier {
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rim = rememberGlassRimBrush(isDark)
    val sheen = rememberGlassSheenBrush(isDark, subtle = true)
    val base = this.clip(shape)
    return if (enabled) {
        val fill = when {
            onDarkBackdrop -> Color.White.copy(alpha = 0.13f)
            isDark -> Color(0xFF16161B).copy(alpha = 0.76f)
            else -> Color(0xFFF5F5F9).copy(alpha = 0.88f)
        }
        base
            .background(fill)
            .background(sheen)
            .border(0.7.dp, rim, shape)
    } else {
        val fallback = if (onDarkBackdrop) {
            Color(0xFF1D1D22).copy(alpha = 0.90f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
        base
            .background(fallback)
            .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), shape)
    }
}

/**
 * Live Haze blur requires an active root/player [hazeSource], which is intentionally
 * disabled on API 26–30 to prevent per-frame software blur jank.
 */
internal fun isLiveHazeGlassEnabled(
    enabled: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = enabled && isRenderEffectGlassSupported(sdkInt)

/**
 * Tier 1A — Live frosted glass backed by Haze 2.3.0 [hazeBlur] (used on wide Nav Rail,
 * standalone top bar buttons, and fallback surfaces without [LocalAppBackdrop]).
 * Automatically downgrades to zero-blur [lightweightGlass] in Glass Performance Mode
 * and crisp translucent fills on API 26–30.
 */
@Composable
fun Modifier.frostedGlass(
    hazeState: HazeState,
    shape: Shape,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    tintAlpha: Float = 0.88f,
    onDarkBackdrop: Boolean = false,
    @Suppress("UNUSED_PARAMETER") interactive: Boolean = false,
    @Suppress("UNUSED_PARAMETER") interactionSource: InteractionSource? = null,
): Modifier {
    val performanceMode = LocalGlassPerformanceMode.current
    if (enabled && performanceMode) {
        return lightweightGlass(
            shape = shape,
            enabled = true,
            onDarkBackdrop = onDarkBackdrop,
            floatingChrome = true,
        )
    }
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val specularRim = rememberGlassRimBrush(isDark)
    val sheen = rememberGlassSheenBrush(isDark)
    val base = this.clip(shape)

    return if (isLiveHazeGlassEnabled(enabled)) {
        val bgColor = if (isDark) Color(0xFF101016) else Color(0xFFF6F6FA)
        val tintColor = when {
            onDarkBackdrop -> Color(0xFF14141C).copy(alpha = 0.36f)
            isDark -> Color(0xFF14141C).copy(alpha = 0.32f)
            else -> Color(0xFFFAFAFE).copy(alpha = 0.40f)
        }
        val blurStyle = remember(bgColor, tintColor) {
            HazeBlurStyle {
                backgroundColor(bgColor)
                colorEffects(listOf(HazeColorEffect.tint(tintColor)))
                blurRadius(16.dp)
                noiseFactor(0f)
            }
        }
        val input = remember(hazeState) { HazeInput.Sources(hazeState) }
        base
            .hazeBlur(
                input = input,
                style = blurStyle,
                performanceMode = HazePerformanceMode.Performance,
            )
            .background(sheen)
            .border(0.75.dp, specularRim, shape)
    } else {
        val fallbackBg = if (onDarkBackdrop) {
            Color(0xFF1C1C21).copy(alpha = tintAlpha.coerceAtLeast(0.92f))
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = tintAlpha.coerceAtLeast(0.92f))
        }
        base
            .background(fallbackBg)
            .border(0.6.dp, specularRim, shape)
    }
}

/**
 * Tier 1B — Live Regular iOS 26 Liquid Glass panel for detached modal overlays (Sheets, Dialogs,
 * Popover Menus, Snackbars, Held Context Menus):
 * - On API 33+ when root [LocalAppBackdrop] is live, uses Musica's native AGSL convex lens +
 *   7-band corner prism + additive `BlendMode.Plus` specular rim ([OpticalGlassVariant.OVERLAY])
 *   with balanced smoked/frosted legibility tint.
 * - Over NowPlayingSheet (where root backdrop is paused) or API 31–32, falls back cleanly to
 *   Haze 2.3.0 [hazeBlur] + specular rim.
 * - In Glass Performance Mode, downgrades to zero-blur [lightweightGlass].
 */
@Composable
fun Modifier.frostedOverlayPanel(
    hazeState: HazeState?,
    shape: CornerBasedShape,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    motionInvalidator: (() -> Unit)? = null,
): Modifier {
    val performanceMode = LocalGlassPerformanceMode.current
    if (enabled && performanceMode) {
        return lightweightGlass(
            shape = shape,
            enabled = true,
            floatingChrome = true,
        )
    }

    val backdrop = LocalAppBackdrop.current
    if (
        enabled &&
        hazeState != null &&
        backdrop != null &&
        backdrop.hasRecorded &&
        isOpticalGlassSupported()
    ) {
        return opticalLiquidGlass(
            shape = shape,
            hazeState = hazeState,
            enabled = true,
            variant = OpticalGlassVariant.OVERLAY,
            motionInvalidator = motionInvalidator,
        )
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val specularRim = rememberGlassRimBrush(isDark)
    val sheen = rememberGlassSheenBrush(isDark, subtle = true)
    val base = this.clip(shape)

    return if (isLiveHazeGlassEnabled(enabled) && hazeState != null) {
        val bgColor = if (isDark) Color(0xFF101016) else Color(0xFFF6F6FA)
        val tintColor = if (isDark) {
            Color(0xFF121218).copy(alpha = 0.62f)
        } else {
            Color(0xFFFAFAFE).copy(alpha = 0.72f)
        }
        val blurStyle = remember(bgColor, tintColor) {
            HazeBlurStyle {
                backgroundColor(bgColor)
                colorEffects(listOf(HazeColorEffect.tint(tintColor)))
                blurRadius(20.dp)
                noiseFactor(0f)
            }
        }
        val input = remember(hazeState) { HazeInput.Sources(hazeState) }
        base
            .hazeBlur(
                input = input,
                style = blurStyle,
                performanceMode = HazePerformanceMode.Performance,
            )
            .background(sheen)
            .border(0.8.dp, specularRim, shape)
    } else {
        base
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
            .border(0.7.dp, specularRim, shape)
    }
}

/**
 * In-hierarchy iOS 26-style Floating Detached Liquid Glass Sheet.
 * Rendered directly over the app/player [hazeState] so live artwork and pages refract
 * visibly behind the sheet instead of opening an opaque Material 3 popup window.
 * Supports enter/exit springs, velocity-tracked flick-to-dismiss, and zero-allocation drag tracking.
 */
@Composable
fun LiquidGlassSheet(
    hazeState: HazeState?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceAnimation = LocalReduceAnimation.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 88.dp.toPx() }
    val dismissFlingVelocityPx = with(density) { 900.dp.toPx() }
    val fallbackTravelPx = with(density) { 320.dp.toPx() }

    val progress = remember { Animatable(if (reduceAnimation) 1f else 0f) }
    val settleDrag = remember { Animatable(0f) }
    var isDragging by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var sheetHeightPx by remember { mutableFloatStateOf(fallbackTravelPx) }
    var dismissing by remember { mutableStateOf(false) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(Unit) {
        if (reduceAnimation) {
            progress.snapTo(1f)
        } else {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
            )
        }
    }

    val requestDismiss: (Float) -> Unit = remember(reduceAnimation, scope) {
        { initialVelocityPx ->
            if (!dismissing) {
                dismissing = true
                if (reduceAnimation) {
                    currentOnDismiss()
                } else {
                    val startDrag = if (isDragging) dragOffsetPx else settleDrag.value
                    isDragging = false
                    dragOffsetPx = 0f
                    val travel = sheetHeightPx.coerceAtLeast(fallbackTravelPx)
                    scope.launch {
                        settleDrag.snapTo(startDrag)
                        val scrimJob = launch {
                            progress.animateTo(
                                targetValue = 0f,
                                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            )
                        }
                        if (startDrag > 0.5f || initialVelocityPx > 100f) {
                            settleDrag.animateTo(
                                targetValue = travel,
                                initialVelocity = initialVelocityPx.coerceAtLeast(0f),
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = 320f,
                                ),
                            )
                        }
                        scrimJob.join()
                        currentOnDismiss()
                    }
                }
            }
        }
    }

    BackHandler(enabled = true) { if (!dismissing) requestDismiss(0f) }

    val shape = remember { ContinuousCornerShape(28.dp) }
    val grabberColor = glassContentColor().copy(alpha = 0.28f)
    val closeLabel = stringResource(R.string.action_close)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val activeDrag = if (isDragging) dragOffsetPx else settleDrag.value
                val dragFade = (1f - activeDrag / sheetHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val scrimAlpha = 0.44f * progress.value.coerceIn(0f, 1f) * dragFade
                if (scrimAlpha > 0.002f) {
                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = closeLabel,
                onClick = { requestDismiss(0f) },
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val windowHeightDp = with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height.toDp()
        }
        val sheetTopClearance = if (windowHeightDp < 480.dp) 12.dp else 36.dp
        Column(
            modifier = modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .statusBarsPadding()
                .windowInsetsPadding(floatingBarInsets)
                .imePadding()
                .padding(start = 12.dp, end = 12.dp, top = sheetTopClearance, bottom = 8.dp)
                .onSizeChanged { if (it.height > 0) sheetHeightPx = it.height.toFloat() }
                .graphicsLayer {
                    val activeDrag = if (isDragging) dragOffsetPx else settleDrag.value
                    val enterShift = (1f - progress.value) * sheetHeightPx.coerceAtLeast(fallbackTravelPx)
                    translationY = (enterShift + activeDrag).coerceAtLeast(0f)
                }
                .frostedOverlayPanel(
                    hazeState = hazeState,
                    shape = shape,
                    motionInvalidator = {
                        progress.value
                        if (isDragging) dragOffsetPx else settleDrag.value
                    },
                )
                .semantics { isTraversalGroup = true }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Drag handle zone for smooth finger-following & flick-to-dismiss
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 34.dp)
                    .pointerInput(reduceAnimation) {
                        val velocityTracker = VelocityTracker()
                        var trackedY = 0f
                        try {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    velocityTracker.resetTracking()
                                    trackedY = 0f
                                    dragOffsetPx = settleDrag.value
                                    isDragging = true
                                },
                                onDragEnd = {
                                    val releasedOffset = dragOffsetPx
                                    val velocityY = velocityTracker.calculateVelocity().y
                                    if (releasedOffset >= dismissThresholdPx || velocityY >= dismissFlingVelocityPx) {
                                        requestDismiss(velocityY)
                                    } else {
                                        isDragging = false
                                        dragOffsetPx = 0f
                                        scope.launch {
                                            settleDrag.snapTo(releasedOffset)
                                            if (reduceAnimation) {
                                                settleDrag.snapTo(0f)
                                            } else {
                                                settleDrag.animateTo(
                                                    targetValue = 0f,
                                                    initialVelocity = velocityY.coerceAtMost(0f),
                                                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                                                )
                                            }
                                        }
                                    }
                                },
                                onDragCancel = {
                                    val releasedOffset = dragOffsetPx
                                    isDragging = false
                                    dragOffsetPx = 0f
                                    scope.launch {
                                        settleDrag.snapTo(releasedOffset)
                                        if (reduceAnimation) {
                                            settleDrag.snapTo(0f)
                                        } else {
                                            settleDrag.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 420f))
                                        }
                                    }
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    trackedY += dragAmount
                                    velocityTracker.addPosition(change.uptimeMillis, Offset(0f, trackedY))
                                    dragOffsetPx = (dragOffsetPx + dragAmount).coerceAtLeast(0f)
                                },
                            )
                        } finally {
                            isDragging = false
                        }
                    }
                    .padding(top = 10.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.5.dp)
                        .clip(CircleShape)
                        .background(grabberColor),
                )
            }

            content()
        }
    }
}

/**
 * In-hierarchy centered Liquid Glass Dialog replacing stock opaque Material 3 AlertDialog.
 */
@Composable
fun LiquidGlassDialog(
    hazeState: HazeState?,
    onDismiss: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    dismissible: Boolean = true,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceAnimation = LocalReduceAnimation.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(if (reduceAnimation) 1f else 0f) }
    var dismissing by remember { mutableStateOf(false) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentDismissible by rememberUpdatedState(dismissible)

    LaunchedEffect(Unit) {
        if (reduceAnimation) {
            progress.snapTo(1f)
        } else {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
            )
        }
    }

    val requestDismiss: () -> Unit = remember(reduceAnimation, scope) {
        {
            if (currentDismissible && !dismissing) {
                dismissing = true
                if (reduceAnimation) {
                    currentOnDismiss()
                } else {
                    scope.launch {
                        progress.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                        )
                        currentOnDismiss()
                    }
                }
            }
        }
    }

    BackHandler(enabled = true) { if (currentDismissible && !dismissing) requestDismiss() }

    val shape = remember { ContinuousCornerShape(28.dp) }
    val fg = glassContentColor()
    val closeLabel = stringResource(R.string.action_close)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val scrimAlpha = 0.46f * progress.value.coerceIn(0f, 1f)
                if (scrimAlpha > 0.002f) drawRect(Color.Black.copy(alpha = scrimAlpha))
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = closeLabel,
                onClick = requestDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 360.dp)
                .imePadding()
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1.08f)
                    val s = 0.92f + 0.08f * p
                    scaleX = s
                    scaleY = s
                    alpha = progress.value.coerceIn(0f, 1f)
                }
                .frostedOverlayPanel(
                    hazeState = hazeState,
                    shape = shape,
                    motionInvalidator = { progress.value },
                )
                .semantics { isTraversalGroup = true }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 22.dp, vertical = 20.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = fg,
            )
            Spacer(Modifier.height(14.dp))
            content()
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/**
 * Capsule action button styled for [LiquidGlassDialog] and [LiquidGlassSheet] footers.
 */
@Composable
fun GlassDialogButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    destructive: Boolean = false,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val shape = RoundedCornerShape(percent = 50)
    val destructiveTextColor = if (isDark) Color(0xFFFF453A) else Color(0xFFD70015)
    val containerColor = when {
        destructive -> Color(0xFFFF3B30).copy(alpha = if (enabled) (if (isDark) 0.20f else 0.14f) else 0.08f)
        primary -> MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 0.92f else 0.35f)
        else -> Color.Transparent
    }
    val textColor = when {
        destructive -> destructiveTextColor
        primary -> MaterialTheme.colorScheme.onPrimary
        else -> glassContentColor().copy(alpha = if (enabled) 0.88f else 0.40f)
    }

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .then(
                if (!primary && !destructive) {
                    Modifier.lightweightGlass(shape)
                } else {
                    Modifier
                        .clip(shape)
                        .background(containerColor)
                        .border(
                            0.75.dp,
                            if (destructive && !isDark) destructiveTextColor.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.20f),
                            shape,
                        )
                },
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = textColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * In-hierarchy floating iOS-style Liquid Glass Popover Menu (e.g. Detail Sort menu).
 */
@Composable
fun LiquidGlassPopoverMenu(
    hazeState: HazeState?,
    onDismiss: () -> Unit,
    alignment: Alignment = Alignment.TopEnd,
    topPadding: Dp = 60.dp,
    endPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceAnimation = LocalReduceAnimation.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(if (reduceAnimation) 1f else 0f) }
    var dismissing by remember { mutableStateOf(false) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(Unit) {
        if (reduceAnimation) {
            progress.snapTo(1f)
        } else {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
            )
        }
    }

    val requestDismiss: () -> Unit = remember(reduceAnimation, scope) {
        {
            if (!dismissing) {
                dismissing = true
                if (reduceAnimation) {
                    currentOnDismiss()
                } else {
                    scope.launch {
                        progress.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
                        )
                        currentOnDismiss()
                    }
                }
            }
        }
    }

    BackHandler(enabled = true) { if (!dismissing) requestDismiss() }

    val shape = remember { ContinuousCornerShape(22.dp) }
    val closeLabel = stringResource(R.string.action_close)
    val pivotX = if (alignment == Alignment.TopEnd) 0.92f else if (alignment == Alignment.TopStart) 0.08f else 0.5f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val scrimAlpha = 0.24f * progress.value.coerceIn(0f, 1f)
                if (scrimAlpha > 0.002f) drawRect(Color.Black.copy(alpha = scrimAlpha))
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = closeLabel,
                onClick = requestDismiss,
            ),
        contentAlignment = alignment,
    ) {
        Column(
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = topPadding, end = endPadding, start = 14.dp)
                .widthIn(min = 200.dp, max = 260.dp)
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1.08f)
                    val s = 0.86f + 0.14f * p
                    scaleX = s
                    scaleY = s
                    alpha = progress.value.coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(pivotX, 0.06f)
                }
                .frostedOverlayPanel(
                    hazeState = hazeState,
                    shape = shape,
                    motionInvalidator = { progress.value },
                )
                .semantics { isTraversalGroup = true }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(vertical = 8.dp),
            content = content,
        )
    }
}

@Composable
fun LiquidGlassMenuRow(
    label: String,
    selected: Boolean = false,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val fg = glassContentColor()
    val tint = when {
        destructive -> if (isDark) Color(0xFFFF453A) else Color(0xFFD70015)
        selected -> MaterialTheme.colorScheme.primary
        else -> fg
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(if (selected) fg.copy(alpha = 0.09f) else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = tint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Liquid Glass floating SnackbarHost with optional Undo / Retry action pill.
 */
@Composable
fun LiquidGlassSnackbarHost(
    hostState: SnackbarHostState,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val fg = glassContentColor()
    val actionAccent = if (isDark) MusicaAccentRed else MusicaAccentRedLight
    val shape = remember { ContinuousCornerShape(20.dp) }

    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        Row(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .frostedOverlayPanel(hazeState = hazeState, shape = shape)
                .padding(start = 16.dp, end = if (data.visuals.actionLabel != null) 8.dp else 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = data.visuals.message,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = fg,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp),
            )
            data.visuals.actionLabel?.let { label ->
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .clickable(role = Role.Button) { data.performAction() }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = actionAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 16-stop cubic ease-in bottom fade scrim:
 * keeps the upper half below ~12% alpha so colorful album cards remain richly visible right
 * behind and below the floating Liquid Glass bars without a harsh dark curtain.
 */
@Composable
fun BottomFadeScrim(
    hasMiniPlayer: Boolean,
    modifier: Modifier = Modifier,
    scrimColor: Color = MaterialTheme.colorScheme.background,
) {
    val reduceAnimation = LocalReduceAnimation.current
    val inset = floatingBarInsets.asPaddingValues().calculateBottomPadding()
    val runHeight = if (hasMiniPlayer) 146.dp else 104.dp
    val targetHeight by animateDpAsState(
        targetValue = inset + runHeight,
        animationSpec = tween(durationMillis = if (reduceAnimation) 0 else 220),
        label = "bottom_fade_height",
    )
    val insetFraction = (inset / (inset + runHeight).coerceAtLeast(1.dp)).coerceIn(0.05f, 0.65f)
    val brush = remember(scrimColor, insetFraction) {
        val navStart = 1f - insetFraction
        Brush.verticalGradient(
            colorStops = Array(SCRIM_STOPS) { i ->
                val t = i / (SCRIM_STOPS - 1f)
                val alpha = if (t <= navStart) {
                    val u = (t / navStart.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                    EaseInCubic.transform(u) * 0.56f
                } else {
                    val v = ((t - navStart) / insetFraction).coerceIn(0f, 1f)
                    0.56f + 0.42f * v
                }
                t to scrimColor.copy(alpha = alpha)
            },
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(targetHeight)
            .background(brush),
    )
}

/**
 * Absorbs stray thumb taps in the narrow margins around the floating bottom bars so
 * users never accidentally tap feed cards peeking through the gaps.
 */
@Composable
fun FloatingBarsTapGuard(
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val inset = floatingBarInsets.asPaddingValues().calculateBottomPadding()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(inset + height)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    )
}

/**
 * Smooth single-pass exponential status-bar fade scrim for scrolling feeds.
 * Fades cleanly from top edge to 0% transparent before the `statusBars + 12.dp` header controls
 * so the Home/Explore/Mix/Library top action pills are never clipped or dimmed, at ~0 ms GPU cost.
 */
@Composable
fun TopFadeBlur(
    @Suppress("UNUSED_PARAMETER") hazeState: HazeState,
    @Suppress("UNUSED_PARAMETER") frostedGlassEnabled: Boolean,
    modifier: Modifier = Modifier,
    extraHeight: Dp = 10.dp,
) {
    val bg = MaterialTheme.colorScheme.background
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val totalHeight = statusTop + extraHeight
    val gradient = remember(bg) {
        Brush.verticalGradient(
            colorStops = Array(SCRIM_STOPS) { i ->
                val t = i / (SCRIM_STOPS - 1f)
                val alpha = if (t < 0.45f) {
                    0.96f - 0.10f * (t / 0.45f)
                } else {
                    val u = (t - 0.45f) / 0.55f
                    0.86f * (1f - EaseInCubic.transform(u))
                }
                t to bg.copy(alpha = alpha)
            },
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight)
            .background(gradient),
    )
}
