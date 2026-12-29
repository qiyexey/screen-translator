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

    @Test fun oppositeCentreJitterAndOneSidedDetectionPreserveTheSeam() {
        val upper = RegionText("Jump", 20, 981, 140, 1021)
        val lower = upper.copy(top = 978, bottom = 1018)
        fun join(a: List<RegionText>, b: List<RegionText>) = OcrEngine.joinTiles(a, b, 1000, 125)
        assertEquals(listOf(upper), join(listOf(upper), emptyList()))
        assertEquals(listOf(lower), join(emptyList(), listOf(lower)))
        assertEquals(1, join(listOf(upper), listOf(lower)).size)
        assertEquals(1, join(listOf(lower), listOf(upper)).size)
        assertTrue(join(listOf(upper.copy(top = 1100, bottom = 1125)), emptyList()).isEmpty())
    }

    @Test fun smallOcrPaddingDoesNotRemoveAnAdjacentRowOrButton() {
        val first = RegionText("Start", 20, 140, 180, 172)
        val next = RegionText("Next", 20, 170, 180, 202)
        val right = RegionText("End", 178, 140, 240, 172)
        val rows = listOf(next, right, first)
        fun read(boxes: List<RegionText>) = ImmersivePage.select(ScreenOcr.separate(boxes), 360, 800, "zh", true)
        val result = read(rows)
        assertEquals(setOf("Start", "Next", "End"), result.map { it.text }.toSet())
        assertEquals(1, read(listOf(first, first.copy(top = 141))).size)
        assertEquals(1, read(listOf(first, first.copy(left = 35, right = 140))).size)
    }

    @Test fun oneTransientFailureRecoversButCancellationIsNotRetried() = kotlinx.coroutines.runBlocking {
        var count = 0
        val text = ScreenOcr.retryRead { if (++count == 1) error("busy") else "go" }
        assertEquals("go", text)
        assertEquals(2, count)
        val attempt = runCatching {
            ScreenOcr.retryRead<Unit> { count++; throw kotlinx.coroutines.CancellationException() }
        }
        assertTrue(attempt.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(3, count)
    }
}
