package com.hunter.screentranslator.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelThemeTest {
    @Test fun automaticFallsBackToSystemAndManualWins() {
        assertEquals(PanelTheme.PAGE, PanelTheme.parse(null))
        assertEquals(PanelTheme.PAGE, PanelTheme.parse("old"))
        assertFalse(PanelTheme.PAGE.isDark(false, true))
        assertTrue(PanelTheme.PAGE.isDark(true, false))
        assertTrue(PanelTheme.PAGE.isDark(null, true))
        assertFalse(PanelTheme.PAGE.isDark(null, false))
        assertFalse(PanelTheme.SYSTEM.isDark(true, false))
        assertTrue(PanelTheme.DARK.isDark(false, false))
        assertFalse(PanelTheme.LIGHT.isDark(true, true))
    }

    @Test fun textAndBallDoNotDominatePage() {
        val black = 0xff14151c.toInt()
        val white = 0xfffff7dd.toInt()
        assertEquals(false, PanelTheme.sample(220, 180) { x, y ->
            if (x in 70..150 && y in 50..130 || y == 10) black else white
        })
        assertEquals(true, PanelTheme.sample(220, 180) { x, _ -> if (x < 60) white else black })
        assertEquals(false, PanelTheme.sample(1, 1) { x, y ->
            assertEquals(0, x)
            assertEquals(0, y)
            white
        })
        assertNull(PanelTheme.sample(0, 5) { _, _ -> error("empty") })
        assertNull(PanelTheme.sample(30, 30) { _, _ -> 0 })
    }

    @Test fun foregroundsMeetContrastOnBothSurfaces() {
        for (palette in PanelColors.entries) {
            val accents = listOf(-1, 0xff000000.toInt(), 0xff2e7d32.toInt()).map(palette::accent)
            for (color in accents + listOf(palette.text, palette.secondary, palette.hint, palette.icon,
                palette.warning, palette.error)) {
                assertTrue("$palette $color", OverlayInk.contrast(palette.surface, color) >= 4.5)
            }
        }
    }
}
