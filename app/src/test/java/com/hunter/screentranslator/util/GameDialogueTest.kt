package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class GameDialogueTest {
    private val dialogue = GameDialogue()

    @Test fun ordersHorizontalBandsAndPreservesDistinctChoicesAndVerticalWriting() {
        val left = GameDialogue.Row("Open", 1, 4, 81, 24)
        val right = GameDialogue.Row("Open", 120, 0, 200, 20)
        val next = GameDialogue.Row("Leave", 1, 28, 81, 48)
        assertEquals(listOf("Open", "Open", "Leave"),
            GameDialogue.ordered(listOf(next, right, left, left.copy(left = 3))))
        val vertical = GameDialogue.Row("魔法使い", 92, 0, 112, 82)
        assertEquals(listOf("魔法使い", "Open"), GameDialogue.ordered(listOf(vertical, left)))
    }

    @Test fun transientBlankDoesNotErasePage() {
        val page = listOf("Continue")
        assertNull(dialogue.observe(emptyList(), 0, page))
        assertTrue(dialogue.waiting)
        assertEquals(page, dialogue.observe(page, 300, page))
        assertNull(dialogue.observe(emptyList(), 500, page))
        assertEquals(emptyList<String>(), dialogue.confirmUnchanged())
    }

    @Test fun changingChoicesAreNotStableJustBecauseTheyHaveEqualLength() {
        assertNull(dialogue.observe(listOf("Take 3"), 0))
        assertNull(dialogue.observe(listOf("Take 5"), 900))
        assertNull(dialogue.observe(listOf("Take 8"), 1800))
        assertNull(dialogue.observe(listOf("Drop 8"), 2700))
    }

    @Test fun cleanHudAndFalseCjkSpacingWithoutRewritingNamesOrAmounts() {
        assertEquals(listOf("魔法使い", "New York", "아이 템", "第３章", "HP Potion"),
            GameDialogue.clean(listOf("ＨＰ：１０／２３", "魔 法　使 い ►", "New York", "아이 템", "第３章", "HP Potion")))
    }

    @Test fun identicalCropCanConfirmOnceWithoutAnotherRecognition() {
        assertNull(dialogue.confirmUnchanged())
        assertNull(dialogue.observe(listOf("HP 50", "「行こう！」▼"), 0))
        assertEquals(180L, dialogue.confirmationDelay)
        assertEquals(listOf("「行こう！」"), dialogue.confirmUnchanged())
        assertNull(dialogue.confirmUnchanged())
        assertNull(dialogue.observe(listOf("Wait for"), 500))
        assertEquals(300L, dialogue.confirmationDelay)
        dialogue.reset()
        assertNull(dialogue.confirmUnchanged())
    }

    @Test fun alternatingSingleGlyphNoiseResolvesOnThirdFrame() {
        assertNull(dialogue.observe(listOf("魔法使い"), 0))
        assertNull(dialogue.observe(listOf("魔法便い"), 300))
        assertEquals(listOf("魔法使い"), dialogue.observe(listOf("魔法使い"), 600))
    }

    @Test fun numbersAndDifferentLinesAreNotVotedTogether() {
        for (change in listOf("Find 4 keys", "Open a door", "Find 3 keys now")) {
            dialogue.reset()
            assertNull(dialogue.observe(listOf("Find 3 keys"), 0))
            assertNull(dialogue.observe(listOf(change), 300))
            assertNull(dialogue.observe(listOf("Find 3 keys"), 600))
        }
    }

    @Test fun existingTranslationSkipsConfirmationOnBackgroundAnimation() {
        val shown = listOf("Look up!")
        assertEquals(shown, dialogue.observe(listOf("Look up! ▼"), 0, shown))
        assertFalse(dialogue.waiting)
        assertNull(dialogue.observe(listOf("Look up! Now!"), 400, shown))
    }

    @Test fun clusteredChangesCatchShortWordsWithoutTriggeringOnSpeckles() {
        val n = FrameSignature.N
        val reference = IntArray(n * n)
        val next = reference.copyOf()
        for (i in listOf(0, 1, n - 1, n * 9, n * 11)) next[i] = 55
        assertFalse(FrameSignature.localDialogueChange(next, reference))
        next[n] = 55
        assertEquals(0, FrameSignature.diff(next, reference))
        assertTrue(FrameSignature.localDialogueChange(next, reference))
        next[n] = 8
        assertFalse(FrameSignature.localDialogueChange(next, reference))
    }

    @Test fun typewriterWaitsForFullLine() {
        assertNull(dialogue.observe(listOf("Are"), 0))
        assertNull(dialogue.observe(listOf("Are you"), 350))
        assertNull(dialogue.observe(listOf("Are you ready?"), 700))
        assertTrue(dialogue.waiting)
        assertEquals(listOf("Are you ready?"), dialogue.observe(listOf("Are you ready? ▼"), 1050))
        assertFalse(dialogue.waiting)
    }

    @Test fun ignoreStatsWithoutRemovingNumbersInsideDialogue() {
        val lines = listOf("HP 73/100", "LV. 7", "2,300", "金币：200", "Find 3 keys", "第2章")
        assertNull(dialogue.observe(lines, 0))
        assertEquals(listOf("Find 3 keys", "第2章"), dialogue.observe(lines, 350))
    }

    @Test fun emptyFrameDiscardsPendingDialogue() {
        assertNull(dialogue.observe(listOf("Hello"), 0))
        assertEquals(emptyList<String>(), dialogue.observe(listOf("MP 10", "▼"), 400))
        assertNull(dialogue.observe(listOf("Hello"), 800))
    }

    @Test fun equalLengthOcrNoiseCannotBlockForever() {
        assertNull(dialogue.observe(listOf("魔法使い"), 0))
        assertNull(dialogue.observe(listOf("魔法便い"), 900))
        assertEquals(listOf("魔法使い"), dialogue.observe(listOf("魔法使い"), 1800))
    }

    @Test fun resetAndContinuedTypingRestartTimeout() {
        assertNull(dialogue.observe(listOf("You"), 0))
        assertNull(dialogue.observe(listOf("You are here"), 2000))
        dialogue.reset()
        assertFalse(dialogue.waiting)
        assertNull(dialogue.observe(listOf("You are here"), 2600))
    }
}
