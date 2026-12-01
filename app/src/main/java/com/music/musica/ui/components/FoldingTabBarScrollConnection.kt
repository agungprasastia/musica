package com.music.musica.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Passive [NestedScrollConnection] driving iOS 26's scroll-folding bottom chrome:
 * scrolling down past [scrollThresholdPx] folds the 5-tab bar into the compact inline cluster
 * (`[Active Tab Orb] [Inline MiniPlayer] [Search Orb]`), and scrolling up past [scrollThresholdPx]
 * expands it back — without ever consuming scroll deltas from lists.
 */
@Stable
class FoldingTabBarScrollConnection(
    private val scrollThresholdPx: Float,
    initialInline: Boolean = false,
) : NestedScrollConnection {
    var isInline by mutableStateOf(initialInline)
        private set

    /** Disables folding when on wide navigation rail, without a MiniPlayer, or under Reduce Animation. */
    var foldingEnabled: Boolean = true
        set(value) {
            field = value
            if (!value && isInline) {
                expand()
            }
        }

    private var accumulatedScroll = 0f

    fun expand() {
        isInline = false
        accumulatedScroll = 0f
    }

    fun collapse() {
        if (!foldingEnabled) return
        isInline = true
        accumulatedScroll = 0f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (!foldingEnabled || scrollThresholdPx <= 0f) return Offset.Zero
        val dy = available.y
        if (dy == 0f) return Offset.Zero

        // Reset accumulation on direction reversal so tiny jitters never falsely flip state.
        if ((accumulatedScroll > 0f && dy < 0f) || (accumulatedScroll < 0f && dy > 0f)) {
            accumulatedScroll = 0f
        }
        accumulatedScroll += dy

        if (accumulatedScroll <= -scrollThresholdPx && !isInline) {
            isInline = true
            accumulatedScroll = 0f
        } else if (accumulatedScroll >= scrollThresholdPx && isInline) {
            isInline = false
            accumulatedScroll = 0f
        }
        return Offset.Zero
    }
}

@Composable
fun rememberFoldingTabBarScrollConnection(
    scrollThreshold: Dp = 50.dp,
    initialInline: Boolean = false,
): FoldingTabBarScrollConnection {
    val thresholdPx = with(LocalDensity.current) { scrollThreshold.toPx() }
    return remember(thresholdPx) {
        FoldingTabBarScrollConnection(
            scrollThresholdPx = thresholdPx,
            initialInline = initialInline,
        )
    }
}
