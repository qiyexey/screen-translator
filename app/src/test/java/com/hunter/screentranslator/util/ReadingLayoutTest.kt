package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ReadingLayoutTest {
    private fun line(text: String, y: Int) = RegionText(text, 10, y, 110, y + 30)

    @Test fun scrollKeepsHeaderAndMovesOnlyMatchingRows() {
        val old = listOf(line("Header", 0), line("First", 40), line("Next", 70))
        val next = listOf(line("Header", 0), line("Next", 45), line("New", 75))
        assertEquals(mapOf(0 to 0, 1 to 2), retainedRows(old, next, true))
        assertEquals(mapOf(0 to 0), retainedRows(old, next, false))
    }

    @Test fun editedLineLeavesUnchangedNeighborsAlone() {
        val old = listOf(line("North", 0), line("East", 40), line("South", 80))
        val next = old.toMutableList().apply { set(1, line("West", 40)) }
        assertEquals(mapOf(0 to 0, 2 to 2), retainedRows(old, next, false))
    }

    @Test fun ambiguityResizeAndLargeJumpAreNotTracked() {
        val old = listOf(line("A", 30), line("A", 70), line("B", 100), line("C", 140))
        val next = listOf(line("A", 20), line("B", 30), line("C", 135).copy(right = 80))
        assertTrue(retainedRows(old, next, true).isEmpty())
    }

    private val ink = OverlayInk(-1, 0xff000000.toInt())
    private fun measure(stroke: Int) = SourceType.measure(200, 180, ink) { y ->
        IntArray(200) { x ->
            if ((y in 45..74 || y in 103..132) && x in 20..160 && (x - 20) % 15 < stroke) ink.text else ink.start
        }
    }

    @Test fun glyphSizeIgnoresContainerPaddingAndTracksWeightAndSpacing() {
        val normal = requireNotNull(measure(3))
        assertEquals(35, normal.size)
        assertEquals(20, normal.inset)
        assertFalse(normal.bold)
        assertTrue(normal.spacing > 1.3f)
        assertTrue(requireNotNull(measure(6)).bold)
    }

    @Test fun blankAndGradientUseFallback() {
        assertNull(SourceType.measure(100, 60, ink) { IntArray(100) { -1 } })
        assertNull(SourceType.measure(100, 60, ink.copy(end = 0xff555555.toInt())) { error("gradient") })
    }
}
