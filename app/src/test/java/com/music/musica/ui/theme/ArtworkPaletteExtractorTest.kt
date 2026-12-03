package com.music.musica.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPaletteExtractorTest {

    @Test
    fun derivePalette_guaranteesReadableContrastForExtremeSeedColors() {
        val seeds = listOf(Color.White, Color.Black, Color(0xFFFFEA00), Color(0xFF0014FF), Color(0xFFFA2D48))
        for (dark in listOf(true, false)) {
            for (seed in seeds) {
                val palette = ArtworkPaletteMath.derivePalette(seed, dark)
                val textContrast = ArtworkPaletteMath.contrastRatio(palette.onBackground, palette.background)
                assertTrue(
                    "Expected contrast >= 4.5 for seed=$seed dark=$dark, got $textContrast",
                    textContrast >= 4.5f,
                )
                assertEquals(4, palette.meshColors.size)
            }
        }
    }

    @Test
    fun derivePalette_preservesNeutralGrayscaleWithoutMaroonTint() {
        val grayscaleSeeds = listOf(Color.Black, Color.White, Color(0xFF7A7A7A), Color(0xFF222222))
        for (dark in listOf(true, false)) {
            for (seed in grayscaleSeeds) {
                val palette = ArtworkPaletteMath.derivePalette(seed, dark)
                val colorsToCheck = listOf(palette.background, palette.wash, palette.elevated, palette.accent) +
                    palette.meshColors
                for (c in colorsToCheck) {
                    val maxDiff = maxOf(
                        kotlin.math.abs(c.red - c.green),
                        kotlin.math.abs(c.green - c.blue),
                        kotlin.math.abs(c.red - c.blue),
                    )
                    assertTrue(
                        "Expected achromatic neutral color for seed=$seed dark=$dark, got $c (channel diff=$maxDiff)",
                        maxDiff < 0.01f,
                    )
                }
                assertTrue(
                    "Neutral accent must still meet 4.5:1 contrast",
                    ArtworkPaletteMath.contrastRatio(palette.accent, palette.background) >= 4.5f,
                )
            }
        }
    }
}
