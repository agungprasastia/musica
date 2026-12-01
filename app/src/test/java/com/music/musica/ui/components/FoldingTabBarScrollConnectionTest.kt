package com.music.musica.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldingTabBarScrollConnectionTest {

    @Test
    fun scrollDownPastThresholdCollapsesAndScrollUpExpands() {
        val conn = FoldingTabBarScrollConnection(scrollThresholdPx = 100f)
        assertFalse(conn.isInline)

        // Small downward scroll stays expanded and consumes nothing
        assertEquals(Offset.Zero, conn.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput))
        assertFalse(conn.isInline)

        // Cumulative scroll crosses -100px -> folds inline
        assertEquals(Offset.Zero, conn.onPreScroll(Offset(0f, -50f), NestedScrollSource.UserInput))
        assertTrue(conn.isInline)

        // Small upward jitter stays inline
        assertEquals(Offset.Zero, conn.onPreScroll(Offset(0f, 40f), NestedScrollSource.UserInput))
        assertTrue(conn.isInline)

        // Reversal resets accumulator, so subsequent upward scroll needs full threshold
        conn.onPreScroll(Offset(0f, -20f), NestedScrollSource.UserInput)
        conn.onPreScroll(Offset(0f, 80f), NestedScrollSource.UserInput)
        assertTrue(conn.isInline)

        // Crossing +100px expands back
        conn.onPreScroll(Offset(0f, 25f), NestedScrollSource.UserInput)
        assertFalse(conn.isInline)
    }

    @Test
    fun disablingFoldingAutoExpandsAndIgnoresScroll() {
        val conn = FoldingTabBarScrollConnection(scrollThresholdPx = 50f)
        conn.onPreScroll(Offset(0f, -80f), NestedScrollSource.UserInput)
        assertTrue(conn.isInline)

        conn.foldingEnabled = false
        assertFalse(conn.isInline)

        conn.onPreScroll(Offset(0f, -200f), NestedScrollSource.UserInput)
        assertFalse(conn.isInline)
    }

    @Test
    fun manualExpandAndCollapseWorkCleanly() {
        val conn = FoldingTabBarScrollConnection(scrollThresholdPx = 50f)
        conn.collapse()
        assertTrue(conn.isInline)
        conn.expand()
        assertFalse(conn.isInline)
    }
}
