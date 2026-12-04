package com.music.musica.ui.components.backdrop

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import com.music.musica.ui.components.frostedGlass
import com.music.musica.ui.components.lightweightGlass
import com.music.musica.ui.components.rememberGlassRimBrush
import com.music.musica.ui.components.rememberGlassSheenBrush
import dev.chrisbanes.haze.HazeState
import kotlin.math.PI
import kotlin.math.roundToInt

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
 * [AppBackdropLayer]. On API 31+ phones, floating chrome and [com.music.musica.ui.components.TopFadeBlur]
 * sample [AppBackdropLayer] directly (or use zero-blur [lightweightGlass] in Performance Mode), so
 * Haze recording is only needed when a modal overlay, snackbar, or non-performance wide rail is
 * visible — eliminating redundant full-screen offscreen passes on every scroll frame.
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

private const val OPTICAL_SCALE = 0.33f
private const val FROST_SCALE = 0.25f
private const val OPTICAL_BLUR_DP = 8f
private const val FROST_BLUR_DP = 10f
private const val LENS_HEIGHT_DP = 22f
private const val LENS_AMOUNT_DP = 22f
private const val HIGHLIGHT_ANGLE_RAD = (PI / 4.0).toFloat()

/**
 * Adaptive optical Liquid Glass modifier:
 * - API 33+ (default): downscaled (`0.33x`) live backdrop capture -> vibrancy boost -> Gaussian
 *   blur (`8.dp`) -> AGSL rounded-rect refraction + 7-band chromatic dispersion + directional AGSL
 *   specular rim highlight.
 * - API 31–32 (default): downscaled (`0.25x`) frosted RenderEffect blur (`10.dp`) with vibrancy boost.
 * - API 31+ (`glassPerformanceMode`): zero-blur translucent [lightweightGlass] (smoked fill + top
 *   sheen + specular rim) skipping full-screen backdrop capture and per-frame RenderEffect blur.
 * - API 31+ standalone without [LocalAppBackdrop]: existing [frostedGlass] Haze pipeline.
 * - API 26–30 or disabled: crisp solid theme surface with specular hairline rim (no empty-source Haze).
 */
@Composable
fun Modifier.opticalLiquidGlass(
    shape: CornerBasedShape,
    hazeState: HazeState,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    onDarkBackdrop: Boolean = false,
    exportTo: AppBackdropLayer? = null,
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

    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val surfaceTint = when {
        onDarkBackdrop -> Color(0xFF14141A).copy(alpha = 0.44f)
        isDark -> Color(0xFF121216).copy(alpha = 0.42f)
        else -> Color(0xFFFAFAFD).copy(alpha = 0.44f)
    }
    val rimColor = if (isDark) Color.White.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.86f)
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
    val vibrancyMatrix = remember {
        ColorMatrix().apply { setSaturation(1.48f) }
    }
    val vibrancyFilter = remember(vibrancyMatrix) {
        ColorMatrixColorFilter(vibrancyMatrix)
    }
    val renderCache = remember(surfaceLayer, tier, shape, dispersionShader, highlightShader, vibrancyFilter) {
        OpticalGlassRenderCache()
    }

    val scale = if (tier == GlassRenderTier.OPTICAL_AGSL) OPTICAL_SCALE else FROST_SCALE
    val blurDp = if (tier == GlassRenderTier.OPTICAL_AGSL) OPTICAL_BLUR_DP else FROST_BLUR_DP

    return this
        .onGloballyPositioned { coords ->
            selfCoords = coords
            if (exportTo != null) {
                exportTo.coordinates = coords
            }
        }
        .clip(shape)
        .drawBehind {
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
                    refrHeight = (LENS_HEIGHT_DP.dp.toPx() * scale).coerceAtMost(maxR)
                    refrAmount = LENS_AMOUNT_DP.dp.toPx() * scale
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
                // Host modifier already applies .clip(shape); avoid redundant stencil path clip.
                scale(scaleX = 1f / scale, scaleY = 1f / scale, pivot = Offset.Zero) {
                    drawLayer(surfaceLayer)
                }
                drawRect(color = surfaceTint)
                drawRect(brush = sheenBrush)
            }

            // Directional specular rim highlight along curved glass edge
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
                    style = Stroke(width = 1.25.dp.toPx()),
                )
            }
        }
        .then(
            if (tier == GlassRenderTier.OPTICAL_AGSL) {
                Modifier.border(0.5.dp, Color.White.copy(alpha = if (isDark) 0.14f else 0.55f), shape)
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
        shader.setFloatUniform("refractionAmount", refractionAmount)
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
        falloff: Float = 1.6f,
    ) {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("cornerRadii", tl, tr, br, bl)
        shader.setColorUniform("color", colorArgb)
        shader.setFloatUniform("angle", angle)
        shader.setFloatUniform("falloff", falloff)
    }
}
