package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class GamePipelineTest {
    @Test fun repairsOnlySuspiciousPositionsAndPreservesSpacingAndNumbers() {
        val q = GameOcrQuality
        assertEquals("第3章  魔法使い", q.choose("第3章  魔法□い", "第3章 魔法使い"))
        assertEquals("今日は晴天です", q.choose("今日はI天です", "今日は晴天です"))
        assertEquals("The castle", q.choose("The ca�tle", "The castle"))
        assertEquals(0, q.penalty("HP Potion 2"))
        assertEquals(0, q.penalty("魔法のMP回復薬"))
        for (retry in listOf("第4章 魔法使い", "第3章 魔法使いへ", "第3章 魔物使い", "第3章 魔法1い", "")) {
            assertEquals("第3章 魔法□い", q.choose("第3章 魔法□い", retry))
        }
    }

    @Test fun threeReadingsPreferAnIntactWordWithoutVotingOnNumbers() {
        val dialogue = GameDialogue()
        val bad = listOf("第3章 魔法□い")
        val intact = listOf("第3章 魔法使い")
        assertNull(dialogue.observe(bad, 0))
        assertNull(dialogue.observe(intact, 200))
        // Dialogue normalization removes inter-glyph OCR spaces before comparing frames.
        assertEquals(listOf("第3章魔法使い"), dialogue.observe(bad, 400))
        assertNull(dialogue.observe(bad, 600))
        assertNull(dialogue.observe(listOf("第4章 魔法使い"), 800))
        assertNull(dialogue.observe(bad, 1000))
    }

    @Test fun speedUpAfterDialogueButRespectTypingAndManualIntervals() {
        val p = GamePace()
        assertEquals(400L, p.delayMs(400, null, false))
        p.changed()
        assertEquals(220L, p.delayMs(400, null, false))
        assertEquals(125L, p.delayMs(400, 180, false))
        assertEquals(300L, p.delayMs(400, 300, false))
        assertEquals(400L, p.delayMs(400, null, true))
        assertEquals(900L, p.delayMs(900, null, false))
        repeat(15) { p.idle() }
        assertEquals(650L, p.delayMs(400, null, false))
        p.reset()
        assertEquals(400L, p.delayMs(400, null, false))
    }

    @Test fun localReuseRequiresSameSourceAndPreviousTurns() {
        val memory = GameMemory()
        val context = listOf("A" to "甲")
        memory.remember("Right", context, "右边")
        assertEquals("右边", memory.cached("Right", context))
        assertNull(memory.cached("Right", emptyList()))
        assertNull(memory.cached("right", context))
        repeat(32) { memory.remember("B$it", context, "乙") }
        assertNull(memory.cached("Right", context))
        memory.clear()
        assertNull(memory.cached("B31", context))
    }

    @Test fun sampleOriginalInkOnBothDarkAndLightBoxes() {
        val row = GameDialogue.Row("行こう", 20, 10, 80, 30)
        for ((bg, ink) in listOf(0x102039 to 0xffdfaf, 0xfff2dd to 0x3c271d)) {
            val colors = IntArray(2000) { if (it % 6 == 0) ink else bg }
            val style = GameAppearance.sample(colors, row, 100, 100)
            assertEquals(bg, style.background)
            assertEquals(ink, style.ink)
            assertTrue(style.centered)
            assertEquals(.2f, style.lineFraction)
        }
    }

    @Test fun lowContrastFallsBackToLegibleInk() {
        val row = GameDialogue.Row("Test", 2, 8, 55, 26)
        val muted = IntArray(1000) { if (it % 4 == 0) 0x838389 else 0x717173 }
        val style = GameAppearance.sample(muted, row, 100, 100)
        assertFalse(style.centered)
        assertTrue(GameAppearance.contrast(style.background, style.ink) >= 4.5)
    }
}
