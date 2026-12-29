package com.hunter.screentranslator.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Reading31Test {
    private val card = RegionText("id", 100, 120, 260, 360)
    private val story = RegionText("story", 300, 120, 480, 360)
    private val text = RegionText("サマー", 122, 310, 202, 339)
    private val native = RegionText("News", 310, 314, 424, 342)

    @Test fun imagesAreClippedToSelectionAndNeverReadInputs() {
        val only = ReadingArea(150, 80, 490, 361, 540, 820, false)
        val candidates = listOf(card, text, story, RegionText("", 2, 2, 8, 8))
        assertEquals(listOf(card.copy(left = 150)),
            HybridReading.regions(candidates, listOf(native), 540, 820, only))
        assertTrue(HybridReading.regions(listOf(card), emptyList(), 540, 820, only.copy(exclude = true)).isEmpty())
    }

    @Test fun nativeTextAndUntranslatedLabelsWinAndImageBoundsStayUncovered() {
        val reserved = RegionText("設定", 150, 170, 208, 204)
        val candidates = listOf(text, text, native.copy(text = "ニュース"), reserved.copy(text = "Settings"),
            text.copy(left = 80), text.copy(text = "Settings", top = 520, bottom = 546))
        val added = HybridReading.additions(listOf(card,story), listOf(reserved), listOf(native),
            candidates, 540, 820, "zh", true, null, true)
        assertEquals(listOf(text), added)
        assertTrue(HybridReading.additions(listOf(card), emptyList(), List(64) { native },
            candidates, 540, 820, "zh", false, null, true).isEmpty())
    }

    @Test fun shadedBackgroundKeepsTwoAxesAndErasesLetters() {
        val clean = IntArray(160 * 48) { i ->
            val x = i % 160
            val y = i / 160
            val a = OverlayInk.blend(0xff183048.toInt(), 0xff374868.toInt(), x, 159)
            val b = OverlayInk.blend(0xff254c63.toInt(), 0xff465e78.toInt(), x, 159)
            OverlayInk.blend(a, b, y, 47)
        }
        val draw = clean.copyOf()
        for (y in 10..36) for (x in 25..134) if (x % 10 < 3) draw[y * 160 + x] = -1
        val ink = OverlayInk(clean[0], -1, clean.last())
        val restored = requireNotNull(ReadingBlend.shaded(draw, 160, ink))
        assertTrue(restored.indices.all { OverlayInk.distance(clean[it], restored[it]) <= 6 })
        assertNull(ReadingBlend.shaded(draw, 160, ink.copy(text = -16777216)))
        assertNull(ReadingBlend.shaded(IntArray(draw.size) { if (it % 2 == 0) -1 else clean[it] }, 160, ink))
    }

    @Test fun detectTwoSidedStrokeButNotPlainWhiteOnBlue() {
        val blue = 0xff3878a0.toInt()
        val border = 0xff12243d.toInt()
        val ink = OverlayInk(blue, -1)
        fun pixels(edge: Int) = IntArray(120 * 36) {
            when (it % 12) { 4, 5, 6 -> -1; 1, 2, 3, 7, 8, 9 -> edge; else -> blue }
        }
        assertEquals(border, ReadingBlend.outline(pixels(border), 120, ink))
        assertNull(ReadingBlend.outline(pixels(blue), 120, ink))
    }

    @Test fun patchExpandsAcrossTouchingBoxesAndRespectsArea() {
        val change = RegionText("", 160, 322, 186, 345)
        val adjacent = text.copy(left = 201, right = 238)
        val patch = requireNotNull(ReadingPatch.plan(change, 540, 820, listOf(adjacent, text),
            emptyList(), null))
        assertTrue(patch.box.left < text.left && patch.box.right > adjacent.right)
        assertFalse(patch.affects(native))
        assertNull(ReadingPatch.plan(change, 540, 820, listOf(text), emptyList(),
            ReadingArea(120, 320, 190, 350, 540, 820, true)))
        assertNull(ReadingPatch.plan(RegionText("", 0, 0, 540, 800), 540, 820, emptyList(), emptyList(), null))
    }

    @Test fun dialogueReplacementKeepsOtherChipsAndScrollForcesFullRescan() = runBlocking {
        val first = RegionText("", 10, 30, 70, 52)
        val second = RegionText("", 73, 99, 116, 118)
        fun scene(change: Boolean, scroll: Boolean = false) = ReadingProbe.sample(144, 180) { y ->
            IntArray(144) { x -> if (scroll || (change && x in 25..55 && y in 32..49)) -1 else 0 }
        }
        val motion = CoverMotion(scene(false), listOf(first, second), 0)
        assertFalse(motion.shouldHide(scene(true), 900) { false })
        assertTrue(motion.shouldHide(null, 1700) { false })
        val patch = requireNotNull(motion.patch(144, 180, emptyList(), null))
        assertEquals(setOf(6), motion.retainedIndices(patch, linkedSetOf(2, 6)))
        assertTrue(motion.shouldHide(scene(true, true), 1900) { false })
        assertNull(motion.patch(144, 180, emptyList(), null))
    }

    @Test fun sameBoundsNewCaptionOnlyRefreshesOnePicture() {
        val cards = listOf(card, story)
        val original = HybridReading.samples(cards) { _, _ -> 0x232323 }
        val noise = HybridReading.samples(cards) { _, _ -> 0x272324 }
        val next = HybridReading.samples(cards) { x, y ->
            if (x in 120..220 && y in 312..337) 0xffffff else 0x232323
        }
        assertTrue(original.changes(noise, cards).isEmpty())
        val dirty = original.changes(next, cards)
        assertEquals(listOf(card), dirty)
        val other = native.copy(text = "News photo")
        assertEquals(listOf(other), HybridReading.unchanged(listOf(native, text, other), listOf(native), dirty))
    }

    @Test fun restoreCurvedHighlightAndRejectArt() {
        val clean = IntArray(160 * 56) { i ->
            val light = 56 - kotlin.math.abs(28 - i / 160) * 2
            0xff113048.toInt() + light * 0x010101
        }
        val ink = OverlayInk(clean.first(), -1)
        val letters = clean.copyOf()
        for (y in 14..42) for (x in 26..133) if (x % 9 < 3) letters[y * 160 + x] = -1
        assertArrayEquals(clean, ReadingBlend.glossy(letters, 160, ink))
        assertNull(ReadingBlend.glossy(clean, 160, ink))
        letters.fill(-1, 160 * 16 + 10, 160 * 16 + 147)
        assertNull(ReadingBlend.glossy(letters, 160, ink))
    }

    @Test fun distantCaretDoesNotMakeDialogueRefreshHideOtherLabels() = runBlocking {
        val upper = RegionText("", 12, 15, 84, 46)
        val lower = RegionText("", 14, 224, 78, 246)
        fun frame(active: Boolean) = ReadingProbe.sample(96, 260) { y ->
            IntArray(96) { x ->
                if (active && (x == 91 && y in 20..42 || x in 20..71 && y in 226..243)) -1 else 0
            }
        }
        val guard = CoverMotion(frame(false), listOf(upper, lower), 0)
        assertFalse(guard.shouldHide(frame(true), 800) { false })
        assertTrue(guard.shouldHide(null, 1600) { false })
        val patch = requireNotNull(guard.patch(96, 260, emptyList(), null))
        assertEquals(setOf(4), guard.retainedIndices(patch, linkedSetOf(4, 8)))
    }

    @Test fun peekRejectsOriginalAndFramesThatCrossTheGesture() {
        val peek = ReadingPeek()
        val before = peek.revision
        assertTrue(peek.ready(50))
        peek.set(true, 60)
        assertFalse(peek.ready(6000))
        val during = peek.revision
        peek.set(false, 6000)
        assertFalse(peek.ready(6179))
        assertFalse(peek.ready(6200, before))
        assertFalse(peek.ready(6200, during))
        assertTrue(peek.ready(6200))
    }
}
