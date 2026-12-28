package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ScreenOcrTest {
    @Test fun autoRespectsSourceAndScriptOverrides() {
        assertEquals("ja", ScreenOcr.model("auto", "zh", 0))
        assertEquals("auto", ScreenOcr.model("auto", "en", 0))
        assertEquals("zh", ScreenOcr.model("auto", "zh", 1))
        assertEquals("ko", ScreenOcr.model("auto", "zh", 3))
        assertEquals("en", ScreenOcr.model("en", "zh", 2))
    }

    @Test fun shortKanjiNeedIndependentJapaneseEvidence() {
        val words = listOf("編成", "設定", "商店", "道具", "クエスト", "サイドストーリー")
        val boxes = words.mapIndexed { i, s -> RegionText(s, 0, i * 40, 180, i * 40 + 30) }
        fun read(n: Int, jp: Boolean) = ImmersivePage.select(boxes.take(n), 400, 660, "zh", true,
            japaneseOcr = jp).map { it.text }
        assertEquals(listOf("クエスト"), read(5, true))
        assertEquals(words.takeLast(2), read(6, false))
        assertEquals(words.take(2) + words.takeLast(2), read(6, true))
    }

    @Test fun neutralStrokeSeparatedFromCyanGlow() {
        assertEquals(-0x1000000, ScreenOcr.lightInk(0xf5f5f5, 125))
        assertEquals(-1, ScreenOcr.lightInk(0x54ecff, 125))
    }

    @Test fun splitOneMergedLabelButNeverJoinTwoButtons() {
        val a = RegionText("クエスト", 10, 40, 140, 75)
        val b = RegionText("サイドストーリー", 170, 40, 380, 75)
        val fused = a.copy(text = a.text + ">" + b.text, right = b.right)
        assertEquals(listOf(a, b), ScreenOcr.merge(listOf(fused), listOf(a, b)))
        assertEquals(listOf(a, b), ScreenOcr.merge(listOf(a, b), listOf(fused)))
    }
}
