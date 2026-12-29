package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class DarkTextPanelTest {
    @Test fun highlightedParagraphIsNotSplitByWhiteFeedOrBlueSelection() {
        val bands = listOf(80, 98, 130, 148, 166, 184, 216, 234)
        val panels = DarkTextPanel.detect(480, 740) { y ->
            val text = bands.any { y in it until it + 10 }
            IntArray(480) { x ->
                when {
                    x !in 50..449 || y !in 70..260 -> -1
                    text && x in 70..431 && x % 10 < 5 -> 0xffeeeeee.toInt()
                    y in 125..199 -> 0xff354964.toInt()
                    else -> 0xff000000.toInt()
                }
            }
        }
        val panel = panels.single()
        assertEquals(bands.size, panel.bands.size)
        val header = RegionText("Title", 30, 14, 150, 30)
        val english = bands.map { RegionText("Text on black", 70, it, 430, it + 10) }
        assertTrue(panel.missing(listOf(header)))
        val lines = panel.supplement(listOf(header, english.first()), english + header)
        assertEquals(listOf(header) + english, lines)
        assertFalse(panel.missing(lines))
        assertEquals(-1, DarkTextPanel.invert(0xff354964.toInt()))
        assertEquals(0xff000000.toInt(), DarkTextPanel.invert(-1))
    }

    @Test fun blankOrUnstructuredDarkImagesNeverRequestAnotherRead() {
        assertTrue(DarkTextPanel.detect(320, 260) { IntArray(320) }.isEmpty())
        assertTrue(DarkTextPanel.detect(320, 260) { y ->
            IntArray(320) { x -> if ((x + y) % 3 == 0) -1 else 0 }
        }.isEmpty())
    }
}
