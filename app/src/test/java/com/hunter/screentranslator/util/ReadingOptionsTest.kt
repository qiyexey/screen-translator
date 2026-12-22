package com.hunter.screentranslator.util

import com.hunter.screentranslator.api.TranslationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingOptionsTest {
    private val box = ReadingArea(10, 20, 90, 80, 100, 100, false)
    private val inside = RegionText("inside", 10, 20, 90, 50)
    private val edge = RegionText("edge", 10, 55, 95, 68)
    private val outside = RegionText("outside", 0, 80, 100, 90)

    @Test fun selectionFiltersBeforeRequests() {
        val lines = listOf(inside, edge, outside)
        assertEquals(listOf(inside), ImmersivePage.select(lines, 100, 100, "zh", false, box))
        assertEquals(listOf(outside), ImmersivePage.select(lines, 100, 100, "zh", false, box.copy(exclude = true)))
        assertEquals(lines, ImmersivePage.select(lines, 100, 100, "zh", false))
    }

    @Test fun areaScalesAndRejectsStraddlingText() {
        assertTrue(box.allows(RegionText("test", 20, 60, 180, 240), 200, 300))
        assertFalse(box.allows(RegionText("test", 20, 59, 180, 240), 200, 300))
        assertFalse(box.allows(inside, 0, 0))
        assertFalse(box.copy(exclude = true).allows(edge, 100, 100))
    }

    @Test fun styleRoundTripAndSafeDefaults() {
        val style = ReadingStyle(125, 120, 85, Paper.NIGHT, true)
        assertEquals(style, ReadingStyle.parse(style.encode()))
        assertEquals(ReadingStyle(), ReadingStyle.parse(null))
        assertEquals(ReadingStyle(75, 150, 40), ReadingStyle.parse("-4|900|0|OLD|bad"))
    }

    @Test fun ruleUpgradeKeepsPreviousLanguages() {
        assertEquals(AppRule(Scene.READ, "en", "ja"), AppRule.parse("READ|en|ja"))
        val updated = AppRule(Scene.READ, "en", "ja", TranslationEngine.HYMT_LOCAL.key)
        assertEquals(updated, AppRule.parse(updated.encode()))
        assertEquals("", AppRule.parse("READ|en|ja|unknown").engine)
    }
}
