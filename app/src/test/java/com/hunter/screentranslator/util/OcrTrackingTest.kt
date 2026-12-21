package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class OcrTrackingTest {
    private val box = RegionText("word", 30, 80, 200, 110)
    private fun frame(vararg positions: Int) = ReadingProbe.columns(300, 500) { x ->
        IntArray(500) { y ->
            if (x in 30..199 && positions.any { t -> y in t until t + 30 &&
                    (x * 17 + (y - t) * (x + 3)) % 37 < 12 }) 0 else 0xffffff
        }
    }

    @Test fun movementIsRelativeToTheOriginalPatch() {
        val base = frame(80)
        assertEquals(-17, base.follow(frame(63), box, 300, 500, 0))
        assertEquals(-61, base.follow(frame(19), box, 300, 500, -17))
        assertEquals(0, base.follow(base, box, 300, 500, -17))
    }

    @Test fun localChangePreservesOnlyUnmodifiedRows() {
        val base = frame(80, 250)
        val next = frame(80)
        assertTrue(base.differs(next))
        assertEquals(0, base.follow(next, box, 300, 500, 0))
        assertNull(base.follow(next, box.copy(top = 250, bottom = 280), 300, 500, 0))
    }

    @Test fun duplicateOrMissingOrDistantMatchesAreRejected() {
        val base = frame(80)
        assertNull(base.follow(frame(40, 120), box, 300, 500, 0))
        assertNull(base.follow(frame(), box, 300, 500, 0))
        assertNull(base.follow(frame(240), box, 300, 500, 0))
    }

    @Test fun zoomPassCannotRewriteNumbersOrReplaceWholeLabels() {
        assertFalse(OcrEngine.preferRefined("第36页 Chapter 7", "第38页 Chapter 7"))
        assertFalse(OcrEngine.preferRefined("第36页 Chapter 7", "第36页 Example 7"))
        assertTrue(OcrEngine.preferRefined("第36页 Chapter 7 天见", "第36页 Chapter 7 明天见"))
    }
}
