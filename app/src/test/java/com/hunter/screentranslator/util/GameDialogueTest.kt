package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class GameDialogueTest {
    private val dialogue = GameDialogue()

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
