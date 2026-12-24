package com.hunter.screentranslator.overlay

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class CaptionLayoutTest {
    @Test fun respectsReadingSizeAndManualScale() {
        assertEquals(13..23, CaptionLayout.sizes(1f))
        assertEquals(10..14, CaptionLayout.sizes(.6f))
        assertEquals(23..41, CaptionLayout.sizes(1.8f))
    }

    @Test fun variableHeightLinesStayTogetherWithoutLosingAnyText() {
        val y = intArrayOf(0, 24, 52, 75, 105, 132)
        assertEquals(listOf(0..1, 2..3, 4..4), CaptionLayout.pages(5, 53) { y[it] })
        for (room in 0..140) {
            val pages = CaptionLayout.pages(5, room) { y[it] }
            assertEquals((0..4).toList(), pages.flatMap { it.toList() })
            assertTrue(pages.all { it.first == it.last || y[it.last + 1] - y[it.first] <= room })
        }
        assertEquals(3500L, CaptionLayout.dwellMs(3))
        assertEquals(12000L, CaptionLayout.dwellMs(200))
    }

    @Test fun allThemesHaveReadableContrastEvenOverOppositeBackgroundAtDefaultOpacity() {
        fun luminance(rgb: Int, opacity: Double, bg: Double): Double {
            fun channel(shift: Int): Double {
                val v = (rgb shr shift and 255) / 255.0 * opacity + bg * (1 - opacity)
                return if (v < .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
            }
            return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
        }
        for (style in CaptionStyle.entries) {
            assertEquals(235, style.colors(.15f, true).first() ushr 24)
            assertEquals(38, style.colors(.15f, false).first() ushr 24)
            val ink = luminance(style.ink, 1.0, 0.0)
            for (color in style.colors(.95f, false)) {
                val bg = luminance(color, (color ushr 24) / 255.0, if (ink > .5) 1.0 else 0.0)
                assertTrue(style.name, (maxOf(bg, ink) + .05) / (minOf(bg, ink) + .05) >= 7.0)
            }
        }
    }
}
