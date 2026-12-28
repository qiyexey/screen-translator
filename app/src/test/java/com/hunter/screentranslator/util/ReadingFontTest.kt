package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ReadingFontTest {
    private fun row(y: Int, h: Int, x: Int = 0) = RegionText("Text", x, y, x + 240, y + h)

    @Test fun oversizedCardOrFusedOcrRowsNeverTurnIntoBillboardText() {
        for (d in 1..4) {
            val card = row(0, 110 * d)
            for (size in listOf(null, 72 * d)) {
                val base = ReadingFont.sizes(listOf(card), listOf(size), listOf(ReadingRole.HEADING),
                    d.toFloat(), true, emptySet(), emptySet())
                assertEquals(16 * d, base.single())
            }
            val base = ReadingFont.sizes(listOf(card), listOf(null), listOf(ReadingRole.BODY),
                d.toFloat(), false, emptySet(), emptySet())
            assertEquals(16 * d, base.single())
        }
    }

    @Test fun trustNearbyBodySizeAndExcludeOtherColumnsAndControls() {
        val rows = listOf(row(0, 20), row(27, 80), row(116, 20), row(18, 20, 280), row(148, 44))
        val sizes = ReadingFont.sizes(rows, listOf(14, null, 15, 11, 12),
            List(5) { ReadingRole.BODY }, 1f, false, emptySet(), setOf(rows.last()))
        assertEquals(listOf(14, 14, 15, 11, 12), sizes)
    }

    @Test fun realTitlesKeepHierarchyAndTheLineHeightStillLimitsFallback() {
        val rows = listOf(row(0, 40), row(50, 24), row(90, 50), row(146, 15))
        val roles = listOf(ReadingRole.HEADING, ReadingRole.BODY, ReadingRole.BUTTON, ReadingRole.MESSAGE)
        val sizes = ReadingFont.sizes(rows, listOf(25, 15, null, null), roles, 1f, false,
            setOf(rows.first()), setOf(rows[2]))
        assertEquals(listOf(25, 15, 16, 12), sizes)
    }
}
