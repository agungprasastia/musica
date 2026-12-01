package com.music.musica.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSupported
import androidx.compose.ui.graphics.layer.drawLayer

/**
 * Enables Apple Music-style vibrant compositing (`BlendMode.Plus` / `BlendMode.ColorDodge`) on
 * Now Playing chrome (artist credits, timestamps, inactive slider rails, and bottom dock glyphs)
 * so album hues glow organically through controls instead of looking muddy gray.
 */
internal val LocalPlayerVibrancy = compositionLocalOf { false }

private const val VIBRANT_ALPHA_DROP = 0.14f
private const val VIBRANT_DODGE_FLOOR = 0.12f
internal val VibrantDodgeInk = Color(0xFF999999).copy(alpha = 0.84f)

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
 * `plusLighter` vibrancy for artist captions, timestamps, and secondary glyphs.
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

/**
 * Color-dodges neutral gray chrome over the backdrop (`BlendMode.ColorDodge`) with a subtle
 * `BlendMode.Plus` floor so controls never vanish over pure-black album covers. Falls back to
 * [additiveChrome] on older GPUs where `ColorDodge` is unsupported.
 */
internal fun Modifier.vibrantChrome(enabled: Boolean): Modifier =
    if (!enabled || !BlendMode.ColorDodge.isSupported()) {
        additiveChrome(enabled)
    } else {
        drawWithCache {
            val floor = obtainGraphicsLayer().apply {
                blendMode = BlendMode.Plus
                alpha = VIBRANT_DODGE_FLOOR
            }
            val dodge = obtainGraphicsLayer().apply {
                blendMode = BlendMode.ColorDodge
            }
            onDrawWithContent {
                floor.record { this@onDrawWithContent.drawContent() }
                dodge.record { this@onDrawWithContent.drawContent() }
                drawLayer(floor)
                drawLayer(dodge)
            }
        }
    }
