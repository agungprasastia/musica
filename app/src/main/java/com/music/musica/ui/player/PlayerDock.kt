package com.music.musica.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

/**
 * Coordinates continuous cross-layout artwork flight between the MiniPlayer cover and the
 * expanded [NowPlayingSheet] cover without requiring shared-element recompositions.
 *
 * All dynamic coordinates and travel fractions are read strictly in layout/draw phases.
 * [coversMiniArt] is backed by [derivedStateOf] so the MiniPlayer cover flips visibility at most
 * twice per open/close gesture (zero per-frame invalidation of the floating glass bar behind).
 */
@Stable
class PlayerDock {
    private var miniArt: LayoutCoordinates? = null
    private var miniArtCorner: Dp = 6.dp

    /** Current sheet vertical offset below fully open (`0f` = open, `sheetTravel` = closed). */
    var sheetOffset: (() -> Float)? by mutableStateOf(null)

    /** Full travel distance in pixels from open (`0f`) to closed (`sheetTravel`). */
    var sheetTravel by mutableFloatStateOf(0f)

    /** True while [NowPlayingSheet] is mounted and actively participating in artwork docking. */
    var attached by mutableStateOf(false)
        internal set

    fun reportMiniArt(coordinates: LayoutCoordinates, corner: Dp = 6.dp) {
        miniArt = coordinates
        miniArtCorner = corner
    }

    fun releaseMiniArt(coordinates: LayoutCoordinates) {
        if (miniArt === coordinates) {
            miniArt = null
        }
    }

    fun hasMiniArt(): Boolean = miniArt?.isAttached == true

    /**
     * Maps both corners of the MiniPlayer artwork through all parent transforms (including press
     * scale or bar fold scale) into root coordinates shared with [NowPlayingSheet].
     */
    fun miniArtInRoot(): Rect? {
        val coords = miniArt?.takeIf { it.isAttached } ?: return null
        val size = coords.size.toSize()
        if (size.width <= 0f || size.height <= 0f) return null
        val topLeft = coords.localToRoot(Offset.Zero)
        val bottomRight = coords.localToRoot(Offset(size.width, size.height))
        if (bottomRight.x <= topLeft.x || bottomRight.y <= topLeft.y) return null
        return Rect(topLeft, bottomRight)
    }

    fun miniArtCorner(): Dp = miniArtCorner

    fun offset(): Float? = sheetOffset?.invoke()?.takeUnless { it.isNaN() }

    /** `0f` closed on MiniPlayer, `1f` fully expanded. */
    fun openFraction(): Float {
        val travel = sheetTravel
        val off = offset() ?: return 0f
        if (travel <= 0f) return 0f
        return (1f - off / travel).coerceIn(0f, 1f)
    }

    /**
     * True while the flying artwork covers the MiniPlayer thumbnail slot so we never double-draw
     * the thumbnail during open/close flight.
     */
    val coversMiniArt: Boolean
        get() = coversMiniArtState.value

    private val coversMiniArtState = derivedStateOf { attached && openFraction() > 0.002f }
}

/** Root-scoped [PlayerDock] connecting [com.music.musica.ui.components.MiniPlayer] and [NowPlayingSheet]. */
val LocalPlayerDock = staticCompositionLocalOf<PlayerDock?> { null }
