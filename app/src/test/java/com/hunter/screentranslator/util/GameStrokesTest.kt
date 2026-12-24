package com.hunter.screentranslator.util

import com.hunter.screentranslator.util.GameStrokes.Change
import org.junit.Assert.*
import org.junit.Test

class GameStrokesTest {
    private val w = 1001
    private val h = 121
    private fun page(background: Int = 21): IntArray {
        val image = IntArray(w * h) { background * 0x010101 }
        for (x in 30..300 step 8) for (y in 40..60) image[y * w + x] = -1
        return image
    }
    private fun sample(image: IntArray) = GameStrokes.sample(image, w, h)!!

    @Test fun singleThinStrokeIsVisibleAtAllTileOffsets() {
        val original = sample(page())
        for (x in 480..495) for (y in 48..63) {
            val image = page()
            for (i in 0..11) image[(y + i) * w + x] = -1
            assertEquals("offset $x $y", Change.GLYPH, sample(image).compare(original))
        }
    }

    @Test fun brightnessChangeKeepsEdgesButIsolatedNoiseIsNotAGlyph() {
        val old = sample(page())
        assertEquals(Change.SAME_EDGES, sample(page(75)).compare(old))
        val speck = page()
        speck[55 * w + 601] = -1
        assertEquals(Change.UNCERTAIN, sample(speck).compare(old))
        assertEquals(Change.UNCERTAIN, sample(IntArray(w*h)).compare(sample(IntArray(w*h))))
    }

    @Test fun smoothBackgroundIsRecheckedAndNewTextBreaksThroughImmediately() {
        val guard = GameStrokes.BackgroundGuard()
        val scans = (0L until 30L).count { guard.shouldRead(true, Change.SAME_EDGES, it * 400, 400) }
        assertEquals(10, scans)
        assertFalse(guard.shouldRead(true, Change.SAME_EDGES, 12000, 400))
        assertTrue(guard.pending)
        assertTrue(guard.shouldRead(false, Change.GLYPH, 12400, 400))
        assertFalse(guard.pending)
        assertTrue(guard.shouldRead(true, Change.SAME_EDGES, 12800, 1000))
        assertTrue(guard.shouldRead(true, null, 13200, 400))
    }

    @Test fun skipsLargeBuffersAndRejectsSizeMismatch() {
        assertNull(GameStrokes.sample(IntArray(1_200_001), 1201, 1000))
        assertNull(GameStrokes.sample(IntArray(10), 100, 100))
        assertEquals(Change.UNCERTAIN, sample(page()).compare(GameStrokes.sample(page(), w - 1, h)))
    }
}
