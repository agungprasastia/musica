package com.music.musica.ui.components.backdrop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Shared offscreen [GraphicsLayer] capturing the live underlying UI once per frame so floating
 * optical Liquid Glass surfaces (MiniPlayer, FloatingGlassNavBar, GlassSelectionPill) can sample
 * and refract it without redundant scene re-rendering.
 */
@Stable
class AppBackdropLayer(
    val graphicsLayer: GraphicsLayer,
) {
    var coordinates: LayoutCoordinates? = null
        internal set

    var hasRecorded by mutableStateOf(false)
        internal set
}

@Composable
fun rememberAppBackdropLayer(): AppBackdropLayer {
    val graphicsLayer = rememberGraphicsLayer()
    return remember(graphicsLayer) { AppBackdropLayer(graphicsLayer) }
}

/** Root page backdrop provided by MusicaAppRoot for optical Liquid Glass surfaces. */
val LocalAppBackdrop = staticCompositionLocalOf<AppBackdropLayer?> { null }

/**
 * Optional secondary export target populated by a floating glass bar (its blurred/tinted glass
 * without rim or shadow) so a raised [com.music.musica.ui.components.GlassSelectionPill] can
 * refract the bar surface cleanly in a single pass.
 */
internal val LocalGlassExport = compositionLocalOf<AppBackdropLayer?> { null }

/** User preference disabling AGSL refraction shaders in favor of lighter 0.25x frosted blur. */
val LocalGlassPerformanceMode = staticCompositionLocalOf { false }

/**
 * Records this composable into [backdrop] with an opaque [opaqueFloorColor] base so optical
 * downscaled refraction never produces dark alpha-premultiplication fringes along translucent edges.
 */
fun Modifier.recordAppBackdrop(
    backdrop: AppBackdropLayer,
    enabled: Boolean,
    opaqueFloorColor: Color,
): Modifier {
    if (!enabled) return this
    return this
        .onGloballyPositioned { coords ->
            backdrop.coordinates = coords
        }
        .drawWithContent {
            if (size.width >= 1f && size.height >= 1f) {
                backdrop.graphicsLayer.record {
                    if (opaqueFloorColor.alpha > 0f) {
                        drawRect(color = opaqueFloorColor)
                    }
                    this@drawWithContent.drawContent()
                }
                backdrop.hasRecorded = true
                drawLayer(backdrop.graphicsLayer)
            } else {
                drawContent()
            }
        }
}
