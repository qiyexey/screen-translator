package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ReadingDeltaTest {
    private fun frame(vararg edits: Int, lang: String = "auto", height: Int = 1901) =
        ReadingDelta.capture(17, height, lang) { top, rows, pixels ->
            pixels.fill(0)
            for (y in edits) if (y in top until top + rows) pixels[(y - top) * 17 + 16] = 1
        }

    @Test fun cropIncludesWholeOverlappingLinesAndPreservesOthers() {
        val first = frame()
        val next = frame(644)
        val ranges = next.changes(first, listOf(555..619, 540..559, 702..724, 1010..1060))
        assertEquals(listOf(540..724), ranges)
        assertFalse(next.unchanged(first, 640, 651))
        assertTrue(next.unchanged(first, 1010, 1060))
    }

    @Test fun firstFrameLanguageResizeAndScrollUseFullScan() {
        val first = frame()
        assertNull(first.changes(null, emptyList()))
        assertNull(frame(lang = "ja").changes(first, emptyList()))
        assertNull(frame(height = 1900).changes(first, emptyList()))
        assertNull(frame(*(0..1899 step 32).toList().toIntArray()).changes(first, emptyList()))
    }

    @Test fun identicalFramesSkipOcrAndDistantChangesStaySeparate() {
        val first = frame()
        assertEquals(emptyList<IntRange>(), frame().changes(first, emptyList()))
        assertEquals(listOf(0..63, 1856..1900), frame(0, 1900).changes(first, emptyList()))
        assertEquals(listOf(288..479), frame(320, 437).changes(first, emptyList()))
    }
}
