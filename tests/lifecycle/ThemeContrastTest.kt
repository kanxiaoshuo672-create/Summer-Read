package com.dsh.watchreader

import org.junit.Assert.assertTrue
import org.junit.Test

/** 五套主题的卡片层级与文字对比度门禁（Host JVM，无需 Android 运行时）。 */
class ThemeContrastTest {
    private fun channel(color: Int, shift: Int): Int = (color ushr shift) and 0xFF

    private fun luminance(color: Int): Double {
        fun linear(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(channel(color, 16)) +
            0.7152 * linear(channel(color, 8)) +
            0.0722 * linear(channel(color, 0))
    }

    private fun contrast(a: Int, b: Int): Double {
        val first = luminance(a)
        val second = luminance(b)
        return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
    }

    private fun composite(foreground: Int, background: Int, alpha: Int): Int {
        fun blend(shift: Int): Int {
            val f = channel(foreground, shift)
            val b = channel(background, shift)
            return Math.round(f * (alpha / 255f) + b * (1f - alpha / 255f))
        }
        return (blend(16) shl 16) or (blend(8) shl 8) or blend(0) or (0xFF shl 24)
    }

    @Test
    fun everyThemeSeparatesCardsFromBackground() {
        for (theme in 0..4) {
            val colors = ThemePalette.theme(theme)
            for (role in listOf(Ui.C_SURFACE_LOW, Ui.C_SURFACE, Ui.C_SURFACE_HIGH)) {
                val ratio = contrast(colors[Ui.C_BG], colors[role])
                assertTrue(
                    "theme=$theme role=$role ratio=$ratio",
                    ratio >= 1.18,
                )
            }
        }
    }

    @Test
    fun primaryAndSecondaryTextMeetAaOnCards() {
        for (theme in 0..4) {
            val colors = ThemePalette.theme(theme)
            for (card in listOf(Ui.C_SURFACE_LOW, Ui.C_SURFACE, Ui.C_SURFACE_HIGH)) {
                val primary = contrast(colors[Ui.C_ON_SURFACE], colors[card])
                val secondary = contrast(colors[Ui.C_ON_SURFACE_VARIANT], colors[card])
                assertTrue("theme=$theme primary=$primary", primary >= 4.5)
                assertTrue("theme=$theme secondary=$secondary", secondary >= 4.5)
            }
        }
    }

    @Test
    fun translucentSecondaryTextStillReadsOnEveryCard() {
        for (theme in 0..4) {
            val colors = ThemePalette.theme(theme)
            for (card in listOf(Ui.C_SURFACE_LOW, Ui.C_SURFACE, Ui.C_SURFACE_HIGH)) {
                val shown = composite(
                    colors[Ui.C_ON_SURFACE_VARIANT], colors[card],
                    ThemePalette.TEXT_SECONDARY_ALPHA,
                )
                val ratio = contrast(shown, colors[card])
                assertTrue("theme=$theme ratio=$ratio", ratio >= 4.5)
            }
        }
    }

    @Test
    fun progressTrackNoLongerDisappearsIntoTheCard() {
        for (theme in 0..4) {
            val colors = ThemePalette.theme(theme)
            for (card in listOf(Ui.C_SURFACE_LOW, Ui.C_SURFACE)) {
                val track = composite(colors[Ui.C_OUTLINE], colors[card], ThemePalette.OUTLINE_STRONG)
                val ratio = contrast(track, colors[card])
                assertTrue("theme=$theme ratio=$ratio", ratio >= 1.6)
            }
        }
    }
}
