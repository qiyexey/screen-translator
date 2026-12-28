package com.hunter.screentranslator.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class ReadingMotionTest {
    @Test fun slowBackgroundChangesDoNotBlinkTheWholeDisplay() = runBlocking {
        val masks = listOf(RegionText("", 0, 20, 96, 32))
        val guard = CoverMotion(scene(0xffffff), masks, 0)
        var inspected = 0
        for (step in 1..8) {
            val now = step * 1200L
            val frame = scene(0xffffff, if (step % 2 == 1) 0xffffff else 0)
            assertFalse(guard.shouldHide(frame, now) { error("not stable") })
            assertFalse(guard.shouldHide(null, now + 700) {
                inspected++
                assertTrue(guard.uncovered(it))
                assertTrue(it.left == 32 && it.right == 59 && it.top == 55 && it.bottom == 67)
                false
            })
            assertFalse(guard.shouldHide(frame, now + 800) { error("repeated scan") })
        }
        assertTrue(inspected == 8)
        assertFalse(guard.uncovered(RegionText("overlay", 20, 25, 40, 45)))
    }

    @Test fun newTextInsideOrOutsideAndScrollingStillRefresh() = runBlocking {
        val mask = listOf(RegionText("", 0, 20, 96, 32))
        val guard = CoverMotion(scene(0xffffff), mask, 0)
        assertFalse(guard.shouldHide(scene(0xffffff, 0xffffff), 1000) { false })
        assertTrue(guard.shouldHide(null, 1800) { true })
        val changed = CoverMotion(scene(0xffffff), mask, 0)
        assertFalse(changed.shouldHide(scene(), 800) { false })
        assertTrue(changed.shouldHide(null, 1600) { error("covered text must be read cleanly") })
        val scroll = CoverMotion(scene(), mask, 0)
        assertTrue(scroll.shouldHide(scene(0xffffff, 0, 0xffffff), 900) { error("scroll") })
    }

    private fun scene(title: Int = 0, effect: Int = 0, footer: Int = 0) =
        ReadingProbe.sample(96, 160) { y ->
            IntArray(96) { x ->
                when {
                    y in 20..32 -> title
                    y in 55..66 && x in 32..58 -> effect
                    y in 126..135 -> footer
                    else -> 0
                }
            }
        }

    @Test fun fullDisplayCaptureToleratesOverlaySettlingAndBlinkingEffects() {
        val mask = listOf(RegionText("", 0, 20, 96, 32))
        val visible = scene(title = 0xffffff)
        assertTrue(scene().differs(visible, inside = mask))
        assertFalse(scene().differs(scene(effect = 0xffffff), inside = mask))
        val guard = CoverMotion(scene(title = 0x888888), mask, 0)
        assertFalse(guard.refresh(visible, 150))
        for (i in 1..25) {
            val effect = if (i % 2 == 0) 0 else 0xffffff
            assertFalse(guard.refresh(scene(0xffffff, effect), 500L + i * 300L))
        }
        assertFalse(guard.refresh(visible, 8300))
        assertFalse(guard.refresh(null, 10000))
    }

    @Test fun fullDisplayCaptureConfirmsLocalEditEvenWhenFramesStop() {
        val guard = CoverMotion(scene(), emptyList(), 0)
        assertFalse(guard.refresh(scene(effect = 0xffffff), 750))
        assertFalse(guard.refresh(null, 1200))
        assertTrue(guard.refresh(null, 1450))
        assertTrue(CoverMotion(scene(), emptyList(), 0).refresh(scene(0xffffff, 0, 0xffffff), 85))
        assertTrue(CoverMotion(scene(), emptyList(), 0).refresh(frame(), 90))
    }

    @Test fun animationAlreadyPresentAtPublicationCanReturnToOriginal() {
        val mask = listOf(RegionText("", 0, 20, 96, 32))
        val animated = scene(0xffffff, 0xffffff)
        val guard = CoverMotion(animated, mask, 0)
        assertFalse(guard.refresh(animated, 0))
        assertFalse(guard.refresh(scene(0xffffff, 0x777777), 300))
        assertFalse(guard.refresh(scene(0xffffff), 600))
        assertFalse(guard.refresh(animated, 900))
        assertFalse(guard.refresh(null, 1800))
    }

    @Test fun sparseChangesAroundMultipleLabelsDoNotCancelPublication() {
        val masks = listOf(RegionText("", 0, 20, 96, 32))
        val motion = ReadingMotion()
        motion.observe(scene(), 0)
        fun edges(withLabel: Boolean) = ReadingProbe.sample(96, 160) { y ->
            IntArray(96) { x ->
                if ((withLabel && y in 20..32) ||
                    (x in 10..13 && (y in 42..45 || y in 127..130))) 0xffffff else 0
            }
        }
        for (withLabel in listOf(true, false)) {
            val visible = edges(withLabel)
            assertTrue(scene().differs(visible, masks))
            assertFalse(motion.movedOutside(visible, masks))
            val guard = CoverMotion(visible, masks, 0)
            for (t in 100L..10000L step 200L) assertFalse(guard.refresh(visible, t))
        }
        assertTrue(motion.movedOutside(scene(effect = 0xffffff, footer = 0xffffff), masks))
    }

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
        assertFalse(motion.movedOutside(frame(25), masks))
        assertTrue(motion.movedOutside(ReadingProbe.sample(80, 130) { IntArray(80) }, masks))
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

    @Test fun shortWordChangeTriggersScanButTallCaretDoesNot() {
        fun strip(columns: IntRange, rows: IntRange) = ReadingProbe.sample(960, 1920) { y ->
            IntArray(960) { if (it in columns && y in rows) 0xffffff else 0 }
        }
        val blank = strip(IntRange.EMPTY, IntRange.EMPTY)
        assertTrue(blank.differs(strip(110..159, 900..923)))
        assertFalse(blank.differs(strip(115..116, 800..1100)))
    }

    @Test fun ignoresBlinkingCursorButDetectsResize() {
        val blank = ReadingProbe.sample(80, 130) { IntArray(80) }
        val cursor = ReadingProbe.sample(80, 130) { y -> IntArray(80) { if (it == 6 && y in 20..30) 0xffffff else 0 } }
        assertFalse(blank.differs(cursor))
        assertTrue(frame().differs(frame(width = 81)))
    }
}
