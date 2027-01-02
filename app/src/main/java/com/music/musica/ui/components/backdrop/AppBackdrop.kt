package com.music.musica.ui.components.backdrop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo

/**
 * Shared offscreen [GraphicsLayer] capturing the live underlying UI once per frame so floating
 * optical Liquid Glass surfaces (MiniPlayer, FloatingGlassNavBar, Folded Orbs) can sample and
 * refract it without redundant scene re-rendering.
 */
@Stable
class AppBackdropLayer(
    val graphicsLayer: GraphicsLayer,
) {
    var coordinates: LayoutCoordinates? = null
        internal set

    // Snapshot-backed so optical glass readers automatically invalidate once the very first frame
    // finishes recording (and only written on state transition so subsequent frames incur zero churn).
    var hasRecorded: Boolean by mutableStateOf(false)
        internal set

    internal fun clearRecordingState() {
        coordinates = null
        if (hasRecorded) hasRecorded = false
    }
}

@Composable
fun rememberAppBackdropLayer(): AppBackdropLayer {
    val graphicsLayer = rememberGraphicsLayer()
    return remember(graphicsLayer) { AppBackdropLayer(graphicsLayer) }
}

/** Root page backdrop provided by MusicaAppRoot for optical Liquid Glass surfaces. */
val LocalAppBackdrop = staticCompositionLocalOf<AppBackdropLayer?> { null }

/** User preference disabling live backdrop capture & AGSL refraction shaders in favor of zero-blur lightweight glass. */
val LocalGlassPerformanceMode = staticCompositionLocalOf { false }

/**
 * Records this composable into [backdrop] with an opaque [opaqueFloorColor] base so optical
 * downscaled refraction never produces dark alpha-premultiplication fringes along translucent edges.
 * Automatically clears [AppBackdropLayer.coordinates] and [AppBackdropLayer.hasRecorded] on detach
 * or when [enabled] toggles to `false`.
 */
fun Modifier.recordAppBackdrop(
    backdrop: AppBackdropLayer,
    enabled: Boolean,
    opaqueFloorColor: Color,
): Modifier = this.then(AppBackdropRecorderElement(backdrop, enabled, opaqueFloorColor))

private data class AppBackdropRecorderElement(
    val backdrop: AppBackdropLayer,
    val enabled: Boolean,
    val opaqueFloorColor: Color,
) : ModifierNodeElement<AppBackdropRecorderNode>() {
    override fun create(): AppBackdropRecorderNode =
        AppBackdropRecorderNode(backdrop, enabled, opaqueFloorColor)

    override fun update(node: AppBackdropRecorderNode) {
        val changed = node.backdrop !== backdrop ||
            node.enabled != enabled ||
            node.opaqueFloorColor != opaqueFloorColor
        if (node.backdrop !== backdrop) {
            node.backdrop.clearRecordingState()
            node.backdrop = backdrop
        }
        node.enabled = enabled
        node.opaqueFloorColor = opaqueFloorColor
        if (enabled) {
            val cached = node.lastCoordinates?.takeIf { it.isAttached }
            if (cached != null) {
                node.backdrop.coordinates = cached
            }
        } else {
            node.backdrop.clearRecordingState()
        }
        if (changed) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "recordAppBackdrop"
        properties["enabled"] = enabled
        properties["opaqueFloorColor"] = opaqueFloorColor
    }
}

private class AppBackdropRecorderNode(
    var backdrop: AppBackdropLayer,
    var enabled: Boolean,
    var opaqueFloorColor: Color,
) : Modifier.Node(), GlobalPositionAwareModifierNode, DrawModifierNode {

    var lastCoordinates: LayoutCoordinates? = null

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        lastCoordinates = coordinates.takeIf { it.isAttached }
        if (enabled && coordinates.isAttached) {
            backdrop.coordinates = coordinates
        } else {
            backdrop.clearRecordingState()
        }
    }

    override fun ContentDrawScope.draw() {
        if (!enabled || size.width < 1f || size.height < 1f) {
            drawContent()
            return
        }
        backdrop.graphicsLayer.record {
            if (opaqueFloorColor.alpha > 0f) {
                drawRect(color = opaqueFloorColor)
            }
            this@draw.drawContent()
        }
        if (!backdrop.hasRecorded) {
            backdrop.hasRecorded = true
        }
        drawLayer(backdrop.graphicsLayer)
    }

    override fun onDetach() {
        lastCoordinates = null
        backdrop.clearRecordingState()
    }
}
