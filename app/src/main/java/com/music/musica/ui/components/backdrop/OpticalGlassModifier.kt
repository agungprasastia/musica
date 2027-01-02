package com.music.musica.ui.components.backdrop

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.musica.ui.components.LocalLiquidGlassEnabled
import com.music.musica.ui.components.LocalReduceAnimation
import com.music.musica.ui.components.frostedGlass
import com.music.musica.ui.components.lightweightGlass
import com.music.musica.ui.components.rememberGlassRimBrush
import com.music.musica.ui.components.rememberGlassSheenBrush
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt

/** Optical calibration preset for [opticalLiquidGlass]. */
enum class OpticalGlassVariant {
    /** Crystal-clear floating chrome (Nav Bar, MiniPlayer, Folded Orbs): shallow 5.5dp blur + strong 36dp convex pull. */
    CHROME,
    /** Apple HIG Regular Liquid Glass for detached overlays (Sheets, Dialogs, Popovers, Snackbars, Held Menus): 12dp blur + deeper legibility tint. */
    OVERLAY,
}

/** Rendering tier selected for a floating Liquid Glass surface on the current device/settings. */
enum class GlassRenderTier {
    OPTICAL_AGSL,
    FROST_RENDER_EFFECT,
    LIGHTWEIGHT_GLASS,
    HAZE_FALLBACK,
    SOLID,
}

fun isOpticalGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU

fun isRenderEffectGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    sdkInt >= Build.VERSION_CODES.S

internal fun resolveGlassRenderTier(
    frostedEnabled: Boolean,
    performanceMode: Boolean,
    hasBackdrop: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): GlassRenderTier = when {
    !frostedEnabled || !isRenderEffectGlassSupported(sdkInt) -> GlassRenderTier.SOLID
    performanceMode -> GlassRenderTier.LIGHTWEIGHT_GLASS
    hasBackdrop && isOpticalGlassSupported(sdkInt) -> GlassRenderTier.OPTICAL_AGSL
    hasBackdrop -> GlassRenderTier.FROST_RENDER_EFFECT
    else -> GlassRenderTier.HAZE_FALLBACK
}

/**
 * Decides whether the root screen scaffold needs a live Haze offscreen capture in addition to
 * [AppBackdropLayer]. On API 31+ phones, floating chrome samples [AppBackdropLayer] directly
 * (or uses zero-blur [lightweightGlass] in Performance Mode), so Haze recording is only needed
 * when a modal overlay, snackbar, or non-performance wide rail is visible — eliminating redundant
 * full-screen offscreen passes on every scroll frame.
 */
internal fun shouldActivateRootHazeSource(
    appHazeSourceActive: Boolean,
    renderEffectSupported: Boolean,
    showWideRail: Boolean,
    hasModalOverlay: Boolean,
    hasActiveSnackbar: Boolean,
    performanceMode: Boolean = false,
): Boolean = appHazeSourceActive && renderEffectSupported && (
    (showWideRail && !performanceMode) ||
        hasModalOverlay ||
        hasActiveSnackbar
    )

/** Per-modifier draw-phase cache avoiding per-frame RenderEffect, Path, and uniform churn. */
private class OpticalGlassRenderCache {
    var effectW: Int = -1
    var effectH: Int = -1
    var effectBlurPx: Float = Float.NaN
    var effectTl: Float = Float.NaN
    var effectTr: Float = Float.NaN
    var effectBr: Float = Float.NaN
    var effectBl: Float = Float.NaN
    var effectRefrHeight: Float = Float.NaN
    var effectRefrAmount: Float = Float.NaN
    var cachedEffect: ComposeRenderEffect? = null

    var pathW: Float = Float.NaN
    var pathH: Float = Float.NaN
    var pathDir: LayoutDirection? = null
    val clipPath: Path = Path()

    var hlW: Float = Float.NaN
    var hlH: Float = Float.NaN
    var hlTl: Float = Float.NaN
    var hlTr: Float = Float.NaN
    var hlBr: Float = Float.NaN
    var hlBl: Float = Float.NaN
    var hlColorArgb: Int = 0
    var hlValid: Boolean = false

    fun matchesEffect(
        w: Int,
        h: Int,
        blurPx: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        refrHeight: Float,
        refrAmount: Float,
    ): Boolean = cachedEffect != null &&
        effectW == w &&
        effectH == h &&
        effectBlurPx == blurPx &&
        effectTl == tl &&
        effectTr == tr &&
        effectBr == br &&
        effectBl == bl &&
        effectRefrHeight == refrHeight &&
        effectRefrAmount == refrAmount

    fun recordEffect(
        w: Int,
        h: Int,
        blurPx: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        refrHeight: Float,
        refrAmount: Float,
        effect: ComposeRenderEffect,
    ) {
        effectW = w
        effectH = h
        effectBlurPx = blurPx
        effectTl = tl
        effectTr = tr
        effectBr = br
        effectBl = bl
        effectRefrHeight = refrHeight
        effectRefrAmount = refrAmount
        cachedEffect = effect
    }

    fun matchesHighlight(
        w: Float,
        h: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        colorArgb: Int,
    ): Boolean = hlValid &&
        hlW == w &&
        hlH == h &&
        hlTl == tl &&
        hlTr == tr &&
        hlBr == br &&
        hlBl == bl &&
        hlColorArgb == colorArgb

    fun recordHighlight(
        w: Float,
        h: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        colorArgb: Int,
    ) {
        hlW = w
        hlH = h
        hlTl = tl
        hlTr = tr
        hlBr = br
        hlBl = bl
        hlColorArgb = colorArgb
        hlValid = true
    }
}

// Calibrated for crystal-clear Apple iOS 26 Liquid Glass at 90 Hz (~10 ms GPU on Adreno 610):
// 0.50x lens scale (25% pixels) + shallow 5.5dp vibrancy blur + strong inward convex lens
// refraction (24dp bevel height, 36dp pull) + 7-band corner prism + additive BlendMode.Plus rim.
private const val OPTICAL_SCALE = 0.50f
private const val OVERLAY_OPTICAL_SCALE = 0.45f
private const val FROST_SCALE = 0.30f
private const val OPTICAL_BLUR_DP = 5.5f
private const val OVERLAY_OPTICAL_BLUR_DP = 12f
private const val FROST_BLUR_DP = 9f
private const val LENS_HEIGHT_DP = 24f
private const val OVERLAY_LENS_HEIGHT_DP = 22f
private const val LENS_AMOUNT_DP = 36f
private const val OVERLAY_LENS_AMOUNT_DP = 28f
private const val HIGHLIGHT_ANGLE_RAD = (PI / 4.0).toFloat()

/**
 * Kyant0-inspired tactile press feedback for floating glass controls: tracks the exact press
 * position and illuminates an additive `BlendMode.Plus` radial catchlight + subtle spring swell
 * (`1.028x`). Zero GPU cost while idle (`progress <= 0.001f`).
 */
@Composable
internal fun Modifier.interactiveGlassPress(
    enabled: Boolean,
    interactionSource: InteractionSource?,
    isDark: Boolean,
): Modifier {
    val reduceAnimation = LocalReduceAnimation.current
    val trackPress = enabled && interactionSource != null && !reduceAnimation
    if (!trackPress) return this

    val pressProgress = remember { Animatable(0f) }
    var pressOffset by remember { mutableStateOf(Offset.Unspecified) }
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    pressOffset = interaction.pressPosition
                    launch {
                        pressProgress.animateTo(
                            1f,
                            spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
                        )
                    }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    launch {
                        pressProgress.animateTo(
                            0f,
                            spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                }
            }
        }
    }

    val glowShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33Shaders.createInteractiveGlowShader()
        } else {
            null
        }
    }
    val glowBrush = remember(glowShader) {
        if (glowShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ShaderBrush(glowShader)
        } else {
            null
        }
    }

    return this
        .graphicsLayer {
            val p = pressProgress.value
            if (p > 0.001f) {
                val s = 1f + 0.028f * p
                scaleX = s
                scaleY = s
            }
        }
        .drawWithContent {
            val p = pressProgress.value
            if (p > 0.001f) {
                drawRect(
                    color = Color.White.copy(alpha = (if (isDark) 0.08f else 0.12f) * p),
                    blendMode = BlendMode.Plus,
                )
                if (
                    glowShader != null &&
                    glowBrush != null &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    val center = if (pressOffset != Offset.Unspecified) {
                        Offset(
                            pressOffset.x.coerceIn(0f, size.width),
                            pressOffset.y.coerceIn(0f, size.height),
                        )
                    } else {
                        Offset(size.width * 0.5f, size.height * 0.5f)
                    }
                    Api33Shaders.updateInteractiveGlowUniforms(
                        shader = glowShader,
                        centerX = center.x,
                        centerY = center.y,
                        radius = size.minDimension * 1.45f,
                        colorArgb = Color.White.copy(alpha = (if (isDark) 0.20f else 0.26f) * p).toArgb(),
                    )
                    drawRect(brush = glowBrush, blendMode = BlendMode.Plus)
                }
            }
            drawContent()
        }
}

/**
 * Adaptive zero-dependency iOS 26 optical Liquid Glass modifier:
 * - API 33+ (default): downscaled live [AppBackdropLayer] sample -> vibrancy boost ->
 *   hardware Gaussian blur -> single-pass AGSL convex rounded-rect lens refraction
 *   with 7-band spectral corner dispersion -> additive `BlendMode.Plus` directional specular rim
 *   -> optional touch-tracking radial catchlight + spring press swell.
 * - API 31–32 (default): `0.30x` frosted RenderEffect blur (`9.dp`) with vibrancy boost.
 * - API 31+ (`glassPerformanceMode`): zero-blur translucent [lightweightGlass] skipping root
 *   offscreen capture and per-frame shaders.
 * - API 31+ standalone without [LocalAppBackdrop]: Haze 2.3.0 [frostedGlass] pipeline.
 * - API 26–30 or disabled: crisp solid theme surface with specular hairline rim.
 */
@Composable
fun Modifier.opticalLiquidGlass(
    shape: CornerBasedShape,
    hazeState: HazeState,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    onDarkBackdrop: Boolean = false,
    exportTo: AppBackdropLayer? = null,
    interactive: Boolean = false,
    interactionSource: InteractionSource? = null,
    variant: OpticalGlassVariant = OpticalGlassVariant.CHROME,
    motionInvalidator: (() -> Unit)? = null,
): Modifier {
    val backdrop = LocalAppBackdrop.current
    val performanceMode = LocalGlassPerformanceMode.current
    val tier = resolveGlassRenderTier(
        frostedEnabled = enabled,
        performanceMode = performanceMode,
        hasBackdrop = backdrop != null,
        sdkInt = Build.VERSION.SDK_INT,
    )

    if (tier == GlassRenderTier.LIGHTWEIGHT_GLASS) {
        return lightweightGlass(
            shape = shape,
            enabled = true,
            onDarkBackdrop = onDarkBackdrop,
            floatingChrome = true,
        )
    }

    if (tier == GlassRenderTier.HAZE_FALLBACK || tier == GlassRenderTier.SOLID) {
        return frostedGlass(
            hazeState = hazeState,
            shape = shape,
            enabled = tier == GlassRenderTier.HAZE_FALLBACK,
            onDarkBackdrop = onDarkBackdrop,
        )
    }

    val isOverlay = variant == OpticalGlassVariant.OVERLAY
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val surfaceTint = when {
        isOverlay && isDark -> Color(0xFF121218).copy(alpha = 0.48f)
        isOverlay -> Color(0xFFFAFAFE).copy(alpha = 0.58f)
        onDarkBackdrop -> Color(0xFF14141C).copy(alpha = 0.28f)
        isDark -> Color(0xFF121218).copy(alpha = 0.24f)
        else -> Color(0xFFFAFAFE).copy(alpha = 0.26f)
    }
    val rimColor = when {
        isOverlay && isDark -> Color.White.copy(alpha = 0.44f)
        isOverlay -> Color.White.copy(alpha = 0.80f)
        isDark -> Color.White.copy(alpha = 0.50f)
        else -> Color.White.copy(alpha = 0.85f)
    }
    val rimFallbackBrush = rememberGlassRimBrush(isDark)
    val sheenBrush = rememberGlassSheenBrush(isDark, subtle = true)

    val surfaceLayer = rememberGraphicsLayer()
    var selfCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            selfCoords = null
        }
    }
    DisposableEffect(exportTo) {
        if (exportTo != null) {
            exportTo.coordinates = selfCoords?.takeIf { it.isAttached }
        }
        onDispose {
            exportTo?.clearRecordingState()
        }
    }

    val dispersionShader = remember(tier) {
        if (tier == GlassRenderTier.OPTICAL_AGSL && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33Shaders.createDispersionShader()
        } else {
            null
        }
    }
    val highlightShader = remember(tier) {
        if (tier == GlassRenderTier.OPTICAL_AGSL && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33Shaders.createHighlightShader()
        } else {
            null
        }
    }
    val highlightBrush = remember(highlightShader) {
        if (highlightShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ShaderBrush(highlightShader)
        } else {
            null
        }
    }
    val vibrancyMatrix = remember(isOverlay) {
        ColorMatrix().apply { setSaturation(if (isOverlay) 1.38f else 1.55f) }
    }
    val vibrancyFilter = remember(vibrancyMatrix) {
        ColorMatrixColorFilter(vibrancyMatrix)
    }
    val renderCache = remember(surfaceLayer, tier, shape, dispersionShader, highlightShader, vibrancyFilter) {
        OpticalGlassRenderCache()
    }

    val scale = when {
        tier != GlassRenderTier.OPTICAL_AGSL -> FROST_SCALE
        isOverlay -> OVERLAY_OPTICAL_SCALE
        else -> OPTICAL_SCALE
    }
    val blurDp = when {
        tier != GlassRenderTier.OPTICAL_AGSL -> FROST_BLUR_DP
        isOverlay -> OVERLAY_OPTICAL_BLUR_DP
        else -> OPTICAL_BLUR_DP
    }
    val lensHeightDp = if (isOverlay) OVERLAY_LENS_HEIGHT_DP else LENS_HEIGHT_DP
    val lensAmountDp = if (isOverlay) OVERLAY_LENS_AMOUNT_DP else LENS_AMOUNT_DP

    return this
        .onGloballyPositioned { coords ->
            selfCoords = coords
            if (exportTo != null) {
                exportTo.coordinates = coords
            }
        }
        .clip(shape)
        .drawBehind {
            // Subscribe draw phase to animated ancestor graphicsLayer transforms (e.g. sheet slide/drag,
            // dialog spring) so localInBackdrop re-samples live coordinates during enter/drag/exit
            // and stops redrawing automatically once settled.
            motionInvalidator?.invoke()
            val bg = backdrop
            val bgCoords = bg?.coordinates
            val myCoords = selfCoords
            val canSample = bg != null &&
                bg.hasRecorded &&
                bgCoords != null &&
                bgCoords.isAttached &&
                myCoords != null &&
                myCoords.isAttached &&
                size.width >= 2f &&
                size.height >= 2f

            if (!canSample) {
                drawRect(color = surfaceTint)
                drawRect(brush = sheenBrush)
                return@drawBehind
            }

            // Transform into backdrop's local space so ancestor scaling (e.g. NowPlaying opening)
            // never misaligns the refracted sample window.
            val localInBackdrop = runCatching {
                bgCoords.localPositionOf(myCoords, Offset.Zero)
            }.getOrElse {
                val myRoot = myCoords.positionInRoot()
                val bgRoot = bgCoords.positionInRoot()
                Offset(myRoot.x - bgRoot.x, myRoot.y - bgRoot.y)
            }
            val dx = localInBackdrop.x
            val dy = localInBackdrop.y

            val scaledW = (size.width * scale).roundToInt().coerceAtLeast(1)
            val scaledH = (size.height * scale).roundToInt().coerceAtLeast(1)
            val scaledSize = Size(scaledW.toFloat(), scaledH.toFloat())

            surfaceLayer.record(size = IntSize(scaledW, scaledH)) {
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero) {
                    translate(left = -dx, top = -dy) {
                        drawLayer(bg.graphicsLayer)
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val blurPx = (blurDp.dp.toPx() * scale).coerceAtLeast(0.5f)
                val useDispersion = tier == GlassRenderTier.OPTICAL_AGSL &&
                    dispersionShader != null &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                val tl: Float
                val tr: Float
                val br: Float
                val bl: Float
                val refrHeight: Float
                val refrAmount: Float
                if (useDispersion) {
                    val maxR = minOf(scaledSize.width, scaledSize.height) * 0.5f
                    tl = shape.topStart.toPx(scaledSize, this).coerceIn(0f, maxR)
                    tr = shape.topEnd.toPx(scaledSize, this).coerceIn(0f, maxR)
                    br = shape.bottomEnd.toPx(scaledSize, this).coerceIn(0f, maxR)
                    bl = shape.bottomStart.toPx(scaledSize, this).coerceIn(0f, maxR)
                    refrHeight = (lensHeightDp.dp.toPx() * scale).coerceAtMost(maxR)
                    refrAmount = lensAmountDp.dp.toPx() * scale
                } else {
                    tl = 0f
                    tr = 0f
                    br = 0f
                    bl = 0f
                    refrHeight = 0f
                    refrAmount = 0f
                }

                if (!renderCache.matchesEffect(scaledW, scaledH, blurPx, tl, tr, br, bl, refrHeight, refrAmount)) {
                    val baseEffect = Api31Effects.blurWithVibrancy(blurPx, vibrancyFilter)
                    val finalEffect = if (useDispersion) {
                        Api33Shaders.chainDispersion(
                            shader = dispersionShader,
                            input = baseEffect,
                            width = scaledSize.width,
                            height = scaledSize.height,
                            tl = tl,
                            tr = tr,
                            br = br,
                            bl = bl,
                            refractionHeight = refrHeight,
                            refractionAmount = refrAmount,
                        )
                    } else {
                        baseEffect
                    }
                    val composeEffect = finalEffect.asComposeRenderEffect()
                    renderCache.recordEffect(scaledW, scaledH, blurPx, tl, tr, br, bl, refrHeight, refrAmount, composeEffect)
                    surfaceLayer.renderEffect = composeEffect
                }
            }

            fun ensureClipPath(): Path {
                if (
                    renderCache.pathW != size.width ||
                    renderCache.pathH != size.height ||
                    renderCache.pathDir != layoutDirection
                ) {
                    renderCache.clipPath.rewind()
                    renderCache.clipPath.addOutline(shape.createOutline(size, layoutDirection, this))
                    renderCache.pathW = size.width
                    renderCache.pathH = size.height
                    renderCache.pathDir = layoutDirection
                }
                return renderCache.clipPath
            }

            if (exportTo != null) {
                val clip = ensureClipPath()
                exportTo.graphicsLayer.record {
                    clipPath(clip) {
                        scale(scaleX = 1f / scale, scaleY = 1f / scale, pivot = Offset.Zero) {
                            drawLayer(surfaceLayer)
                        }
                        drawRect(color = surfaceTint)
                        drawRect(brush = sheenBrush)
                    }
                }
                if (!exportTo.hasRecorded) exportTo.hasRecorded = true
                drawLayer(exportTo.graphicsLayer)
            } else {
                scale(scaleX = 1f / scale, scaleY = 1f / scale, pivot = Offset.Zero) {
                    drawLayer(surfaceLayer)
                }
                drawRect(color = surfaceTint)
                drawRect(brush = sheenBrush)
            }

            // Additive directional specular catchlight rim along the curved glass bevel
            if (
                highlightShader != null &&
                highlightBrush != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            ) {
                val maxR = minOf(size.width, size.height) * 0.5f
                val tl = shape.topStart.toPx(size, this).coerceIn(0f, maxR)
                val tr = shape.topEnd.toPx(size, this).coerceIn(0f, maxR)
                val br = shape.bottomEnd.toPx(size, this).coerceIn(0f, maxR)
                val bl = shape.bottomStart.toPx(size, this).coerceIn(0f, maxR)
                val rimColorArgb = rimColor.toArgb()
                if (!renderCache.matchesHighlight(size.width, size.height, tl, tr, br, bl, rimColorArgb)) {
                    Api33Shaders.updateHighlightUniforms(
                        shader = highlightShader,
                        width = size.width,
                        height = size.height,
                        tl = tl,
                        tr = tr,
                        br = br,
                        bl = bl,
                        colorArgb = rimColorArgb,
                    )
                    renderCache.recordHighlight(size.width, size.height, tl, tr, br, bl, rimColorArgb)
                }
                drawPath(
                    path = ensureClipPath(),
                    brush = highlightBrush,
                    style = Stroke(width = 1.4.dp.toPx()),
                    blendMode = BlendMode.Plus,
                )
            }
        }
        .interactiveGlassPress(
            enabled = interactive,
            interactionSource = interactionSource,
            isDark = isDark,
        )
        .then(
            if (tier == GlassRenderTier.OPTICAL_AGSL) {
                Modifier.border(0.6.dp, Color.White.copy(alpha = if (isDark) 0.18f else 0.62f), shape)
            } else {
                Modifier.border(0.85.dp, rimFallbackBrush, shape)
            },
        )
}

@RequiresApi(Build.VERSION_CODES.S)
internal object Api31Effects {
    fun blurWithVibrancy(blurPx: Float, colorFilter: ColorMatrixColorFilter): AndroidRenderEffect {
        val vibrancy = AndroidRenderEffect.createColorFilterEffect(colorFilter)
        return AndroidRenderEffect.createBlurEffect(
            blurPx,
            blurPx,
            vibrancy,
            Shader.TileMode.CLAMP,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object Api33Shaders {
    fun createDispersionShader(): RuntimeShader =
        RuntimeShader(BackdropShaders.ROUNDED_RECT_DISPERSION_AGSL)

    fun createHighlightShader(): RuntimeShader =
        RuntimeShader(BackdropShaders.DIRECTIONAL_HIGHLIGHT_AGSL)

    fun createInteractiveGlowShader(): RuntimeShader =
        RuntimeShader(BackdropShaders.INTERACTIVE_GLOW_AGSL)

    fun chainDispersion(
        shader: RuntimeShader,
        input: AndroidRenderEffect?,
        width: Float,
        height: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        refractionHeight: Float,
        refractionAmount: Float,
        depthEffect: Float = 1f,
        chromaticAberration: Float = 1f,
    ): AndroidRenderEffect {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("offset", 0f, 0f)
        shader.setFloatUniform("cornerRadii", tl, tr, br, bl)
        shader.setFloatUniform("refractionHeight", refractionHeight)
        // Negative pull matches a convex glass meniscus: bends edge rays inward across live artwork
        // instead of sampling clamped border pixels outside the capsule.
        shader.setFloatUniform("refractionAmount", -refractionAmount)
        shader.setFloatUniform("depthEffect", depthEffect)
        shader.setFloatUniform("chromaticAberration", chromaticAberration)
        val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        return if (input != null) {
            AndroidRenderEffect.createChainEffect(lensEffect, input)
        } else {
            lensEffect
        }
    }

    fun updateHighlightUniforms(
        shader: RuntimeShader,
        width: Float,
        height: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        colorArgb: Int,
        angle: Float = HIGHLIGHT_ANGLE_RAD,
        falloff: Float = 1.0f,
    ) {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("cornerRadii", tl, tr, br, bl)
        shader.setColorUniform("color", colorArgb)
        shader.setFloatUniform("angle", angle)
        shader.setFloatUniform("falloff", falloff)
    }

    fun updateInteractiveGlowUniforms(
        shader: RuntimeShader,
        centerX: Float,
        centerY: Float,
        radius: Float,
        colorArgb: Int,
    ) {
        shader.setColorUniform("color", colorArgb)
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("position", centerX, centerY)
    }
}
