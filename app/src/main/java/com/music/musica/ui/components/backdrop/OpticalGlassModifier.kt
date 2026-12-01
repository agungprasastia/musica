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
import androidx.compose.ui.unit.dp
import com.music.musica.ui.components.LocalLiquidGlassEnabled
import com.music.musica.ui.components.frostedGlass
import com.music.musica.ui.components.rememberGlassRimBrush
import com.music.musica.ui.components.rememberGlassSheenBrush
import dev.chrisbanes.haze.HazeState
import kotlin.math.PI
import kotlin.math.roundToInt

/** Rendering tier selected for a floating Liquid Glass surface on the current device/settings. */
enum class GlassRenderTier {
    OPTICAL_AGSL,
    FROST_RENDER_EFFECT,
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
    !frostedEnabled -> GlassRenderTier.SOLID
    hasBackdrop && !performanceMode && isOpticalGlassSupported(sdkInt) -> GlassRenderTier.OPTICAL_AGSL
    hasBackdrop && isRenderEffectGlassSupported(sdkInt) -> GlassRenderTier.FROST_RENDER_EFFECT
    else -> GlassRenderTier.HAZE_FALLBACK
}

private const val OPTICAL_SCALE = 0.33f
private const val FROST_SCALE = 0.25f
private const val OPTICAL_BLUR_DP = 8f
private const val FROST_BLUR_DP = 16f
private const val LENS_HEIGHT_DP = 22f
private const val LENS_AMOUNT_DP = 22f
private const val HIGHLIGHT_ANGLE_RAD = (PI / 4.0).toFloat()

/**
 * Adaptive optical Liquid Glass modifier:
 * - API 33+ (default): downscaled (`0.33x`) live backdrop capture -> vibrancy boost -> Gaussian
 *   blur (`8.dp`) -> AGSL rounded-rect refraction + 7-band chromatic dispersion + directional AGSL
 *   specular rim highlight.
 * - API 33+ (`glassPerformanceMode`) & API 31–32: lightweight downscaled (`0.25x`) frosted
 *   RenderEffect blur (`16.dp`) with vibrancy boost, skipping refraction shaders (~6% pixel cost).
 * - API 26–30 or standalone without [LocalAppBackdrop]: existing [frostedGlass] Haze pipeline.
 * - Disabled: crisp solid theme surface with specular hairline rim.
 */
@Composable
fun Modifier.opticalLiquidGlass(
    shape: CornerBasedShape,
    hazeState: HazeState,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    onDarkBackdrop: Boolean = false,
    exportTo: AppBackdropLayer? = LocalGlassExport.current,
): Modifier {
    val backdrop = LocalAppBackdrop.current
    val performanceMode = LocalGlassPerformanceMode.current
    val tier = resolveGlassRenderTier(
        frostedEnabled = enabled,
        performanceMode = performanceMode,
        hasBackdrop = backdrop != null,
    )

    if (tier == GlassRenderTier.HAZE_FALLBACK || tier == GlassRenderTier.SOLID) {
        return frostedGlass(
            hazeState = hazeState,
            shape = shape,
            enabled = enabled,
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
    val clipOutlinePath = remember { Path() }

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

            val myRoot = myCoords.positionInRoot()
            val bgRoot = bgCoords.positionInRoot()
            val dx = myRoot.x - bgRoot.x
            val dy = myRoot.y - bgRoot.y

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
                val baseEffect = Api31Effects.blurWithVibrancy(blurPx, vibrancyFilter)
                val finalEffect = if (
                    tier == GlassRenderTier.OPTICAL_AGSL &&
                    dispersionShader != null &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    val maxR = minOf(scaledSize.width, scaledSize.height) * 0.5f
                    val tl = shape.topStart.toPx(scaledSize, this).coerceIn(0f, maxR)
                    val tr = shape.topEnd.toPx(scaledSize, this).coerceIn(0f, maxR)
                    val br = shape.bottomEnd.toPx(scaledSize, this).coerceIn(0f, maxR)
                    val bl = shape.bottomStart.toPx(scaledSize, this).coerceIn(0f, maxR)
                    Api33Shaders.chainDispersion(
                        shader = dispersionShader,
                        input = baseEffect,
                        width = scaledSize.width,
                        height = scaledSize.height,
                        radii = floatArrayOf(tl, tr, br, bl),
                        refractionHeight = (LENS_HEIGHT_DP.dp.toPx() * scale).coerceAtMost(maxR),
                        refractionAmount = LENS_AMOUNT_DP.dp.toPx() * scale,
                    )
                } else {
                    baseEffect
                }
                surfaceLayer.renderEffect = finalEffect.asComposeRenderEffect()
            }

            val drawGlassPass: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit = {
                clipOutlinePath.rewind()
                clipOutlinePath.addOutline(shape.createOutline(size, layoutDirection, this))
                clipPath(clipOutlinePath) {
                    scale(scaleX = 1f / scale, scaleY = 1f / scale, pivot = Offset.Zero) {
                        drawLayer(surfaceLayer)
                    }
                    drawRect(color = surfaceTint)
                    drawRect(brush = sheenBrush)
                }
            }

            if (exportTo != null) {
                exportTo.graphicsLayer.record {
                    drawGlassPass()
                }
                exportTo.hasRecorded = true
                drawLayer(exportTo.graphicsLayer)
            } else {
                drawGlassPass()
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
                Api33Shaders.updateHighlightUniforms(
                    shader = highlightShader,
                    width = size.width,
                    height = size.height,
                    radii = floatArrayOf(tl, tr, br, bl),
                    colorArgb = rimColor.toArgb(),
                )
                clipOutlinePath.rewind()
                clipOutlinePath.addOutline(shape.createOutline(size, layoutDirection, this))
                drawPath(
                    path = clipOutlinePath,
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
        radii: FloatArray,
        refractionHeight: Float,
        refractionAmount: Float,
        depthEffect: Float = 1f,
        chromaticAberration: Float = 1f,
    ): AndroidRenderEffect {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("offset", 0f, 0f)
        shader.setFloatUniform("cornerRadii", radii[0], radii[1], radii[2], radii[3])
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
        radii: FloatArray,
        colorArgb: Int,
        angle: Float = HIGHLIGHT_ANGLE_RAD,
        falloff: Float = 1.6f,
    ) {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("cornerRadii", radii[0], radii[1], radii[2], radii[3])
        shader.setColorUniform("color", colorArgb)
        shader.setFloatUniform("angle", angle)
        shader.setFloatUniform("falloff", falloff)
    }
}
