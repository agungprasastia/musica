package com.music.musica.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer

/**
 * Enables Apple Music-style vibrant compositing (`BlendMode.Plus`) on Now Playing chrome
 * (artist credits, timestamps, inactive slider rails, and bottom dock glyphs) so album hues
 * glow organically through controls instead of looking muddy gray.
 */
internal val LocalPlayerVibrancy = compositionLocalOf { false }

private const val VIBRANT_ALPHA_DROP = 0.14f

/**
 * Calibrated foreground white for secondary Now Playing labels: slightly lighter alpha when
 * [LocalPlayerVibrancy] is active so additive compositing lets the backdrop hue bleed cleanly.
 */
@Composable
@ReadOnlyComposable
internal fun vibrantChromeWhite(alpha: Float): Color =
    Color.White.copy(alpha = (if (LocalPlayerVibrancy.current) alpha - VIBRANT_ALPHA_DROP else alpha).coerceIn(0.18f, 1f))

/**
 * Renders content additively (`BlendMode.Plus`) over the artwork backdrop, matching iOS
 * `plusLighter` vibrancy for artist captions, timestamps, scrubber rail, and secondary glyphs
 * in a single GPU pass without `ColorDodge` framebuffer readbacks.
 */
internal fun Modifier.additiveChrome(enabled: Boolean): Modifier =
    if (!enabled) {
        this
    } else {
        drawWithCache {
            val layer = obtainGraphicsLayer().apply {
                blendMode = BlendMode.Plus
            }
            onDrawWithContent {
                layer.record { this@onDrawWithContent.drawContent() }
                drawLayer(layer)
            }
        }
    }
