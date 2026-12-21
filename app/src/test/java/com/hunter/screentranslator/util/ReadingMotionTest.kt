package com.hunter.screentranslator.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingMotionTest {
    private fun frame(offset: Int = 0, width: Int = 80) =
        ReadingProbe.sample(width, 130) { y ->
            IntArray(width) { if (y in 30 + offset..39 + offset) 0 else 0xffffff }
        }

    @Test fun scrollWaitsForLastChangeAndRejectsLateResults() {
        val motion = ReadingMotion()
        for (t in 0L..1000L step 100L) {
            assertTrue(motion.observe(frame((t / 100).toInt()), t))
            assertFalse(motion.ready(t))
        }
        assertFalse(motion.observe(null, 1200))
        assertFalse(motion.ready(1299))
        assertTrue(motion.ready(1300))
        assertTrue(motion.observe(frame(20), 2000))
        assertFalse(motion.ready(2000))
    }

    @Test fun visibleOverlayDoesNotTriggerRepeatedOcr() {
        val motion = ReadingMotion()
        motion.observe(frame(), 0)
        val masks = listOf(RegionText("", 0, 30, 80, 49))
        assertFalse(motion.movedOutside(frame(10), masks))
        assertTrue(motion.movedOutside(frame(25), masks))
        assertTrue(motion.published(frame(10)))
        assertFalse(motion.observe(frame(10), 5000))
        assertFalse(motion.ready(10000))
        motion.awaitOriginal()
        assertFalse(motion.ready(20000))
        assertTrue(motion.observe(frame(), 20100))
        assertTrue(motion.ready(20400))
    }

    @Test fun staticSingleAppCaptureNeedsNoDuplicateFrame() {
        val motion = ReadingMotion()
        motion.observe(frame(), 0)
        assertFalse(motion.published(null))
        assertFalse(motion.observe(null, 5000))
        assertFalse(motion.ready(5000))
        assertTrue(motion.observe(frame(4), 5100))
        assertTrue(motion.ready(5400))
    }

    @Test fun ignoresBlinkingCursorButDetectsResize() {
        val blank = ReadingProbe.sample(80, 130) { IntArray(80) }
        val cursor = ReadingProbe.sample(80, 130) { y -> IntArray(80) { if (it == 6 && y in 20..30) 0xffffff else 0 } }
        assertFalse(blank.differs(cursor))
        assertTrue(frame().differs(frame(width = 81)))
    }
}
