package com.music.musica.ui.motion

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.View
import kotlin.math.roundToInt

private const val MIN_SMOOTH_REFRESH_HZ = 50f
private const val MAX_SMOOTH_REFRESH_HZ = 240f
private const val DEFAULT_REFRESH_HZ = 60f

/**
 * Selects the highest reasonable display refresh rate in `50..240 Hz` so smooth
 * animations, synced lyrics sweeps, and spring physics run at full panel cadence.
 */
internal fun resolvePreferredRefreshRate(
    supportedRates: List<Float>,
    fallbackRate: Float = DEFAULT_REFRESH_HZ,
): Float {
    val best = supportedRates
        .asSequence()
        .filter { it.isFinite() && it in MIN_SMOOTH_REFRESH_HZ..MAX_SMOOTH_REFRESH_HZ }
        .maxOrNull()
    if (best != null) return best.roundToInt().toFloat()
    val safeFallback = if (fallbackRate.isFinite() && fallbackRate in MIN_SMOOTH_REFRESH_HZ..MAX_SMOOTH_REFRESH_HZ) {
        fallbackRate
    } else {
        DEFAULT_REFRESH_HZ
    }
    return safeFallback.roundToInt().toFloat()
}

/**
 * Resolves the display's peak supported refresh rate without forcing a resolution change.
 */
internal fun Display?.peakSmoothRefreshRate(): Float {
    val rates = this?.supportedModes?.map { it.refreshRate }.orEmpty()
    val current = this?.refreshRate ?: DEFAULT_REFRESH_HZ
    return resolvePreferredRefreshRate(rates, current)
}

/**
 * Requests peak panel refresh rate (90/120Hz+) when motion is enabled and restores system
 * defaults when Reduce Animation is active. On Android 15+, opts the Compose view out of
 * Adaptive Refresh Rate (ARR) balanced power throttling so subtle lyric/spring frames never
 * drop down to 60Hz mid-gesture.
 */
fun Activity.applySmoothRefreshRate(
    composeView: View,
    enabled: Boolean,
) {
    val display = composeView.display ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        this.display
    } else {
        null
    }
    val peakRate = display.peakSmoothRefreshRate()
    val attrs = window.attributes
    val targetPreferred = if (enabled) peakRate else 0f
    if (attrs.preferredRefreshRate != targetPreferred) {
        attrs.preferredRefreshRate = targetPreferred
        window.attributes = attrs
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        window.setFrameRatePowerSavingsBalanced(!enabled)
        composeView.requestedFrameRate = if (enabled) {
            peakRate
        } else {
            View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
    }
}
