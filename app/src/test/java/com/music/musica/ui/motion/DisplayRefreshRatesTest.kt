package com.music.musica.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayRefreshRatesTest {

    @Test
    fun selectsHighestValidPanelRefreshRate() {
        val rate = resolvePreferredRefreshRate(
            supportedRates = listOf(60f, 90f, 120f, 144.01f),
            fallbackRate = 60f,
        )
        assertEquals(144f, rate, 0.01f)
    }

    @Test
    fun filtersOutUnreasonableRatesAndFallsBackCleanly() {
        val rate = resolvePreferredRefreshRate(
            supportedRates = listOf(10f, 24f, 480f, Float.NaN, Float.POSITIVE_INFINITY),
            fallbackRate = 90f,
        )
        assertEquals(90f, rate, 0.01f)

        val defaultFallback = resolvePreferredRefreshRate(
            supportedRates = emptyList(),
            fallbackRate = -1f,
        )
        assertEquals(60f, defaultFallback, 0.01f)
    }
}
