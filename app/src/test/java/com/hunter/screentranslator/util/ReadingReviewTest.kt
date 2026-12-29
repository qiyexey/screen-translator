package com.hunter.screentranslator.util

import com.hunter.screentranslator.util.ReadingReview.Read
import org.junit.Assert.*
import org.junit.Test

class ReadingReviewTest {
    @Test fun onlyReadCompactGroupsOfMenuButtons() {
        val left = RegionText("編成", 60, 304, 122, 332)
        val right = RegionText("クエスト", 430, 304, 528, 332)
        val high = RegionText("ガチャ", 350, 273, 418, 301)
        assertNull(ScreenOcr.buttonBand(listOf(left), 600, 1200))
        assertNull(ScreenOcr.buttonBand(listOf(left, right.copy(top=508,bottom=536)), 600, 1200))
        val band = requireNotNull(ScreenOcr.buttonBand(listOf(left, right, high), 600, 1200))
        assertTrue(273 in band && 331 in band && 410 !in band)
    }

    @Test fun prioritizeDoubtfulRowsOnly() {
        assertEquals(0, ReadingReview.priority("Clear text", .98f, 14))
        assertEquals(0, ReadingReview.priority("Clear text", 0f, 28))
        assertEquals(0, ReadingReview.priority("2026", .4f, 13))
        assertEquals(0, ReadingReview.priority("https://example.net", .4f, 15))
        assertTrue(ReadingReview.priority("Light text", .5f, 22) > 0)
        assertTrue(ReadingReview.priority("字幕AB", 0f, 17) > 0)
        assertTrue(ReadingReview.priority("ス□ート", .99f, 33) > 0)
    }

    @Test fun scriptRouting() {
        assertEquals("en", ReadingReview.alternate("New Year", "ja"))
        assertEquals("ja", ReadingReview.alternate("始めよう", "zh"))
        assertEquals("zh", ReadingReview.alternate("商店", "ja"))
        assertEquals("ko", ReadingReview.alternate("시작", "ja"))
        assertNull(ReadingReview.alternate("メニュー", "ja"))
    }

    @Test fun rejectSingleSpeculativeRewriteAndProtectNumbers() {
        val first = Read("Damage 125", .5f)
        val other = Read("Damage 128", .99f)
        assertEquals(first, ReadingReview.choose(first, other, other))
        assertEquals(first, ReadingReview.choose(first, null, Read("Damaga 125", .95f)))
        assertEquals(first, ReadingReview.choose(first, Read("New dialog 125", .96f), null))
        assertEquals(first, ReadingReview.choose(first, null, null))
        val price = Read("Cost 1.25", .4f)
        val missingPoint = Read("Cost 125", .99f)
        assertEquals(price, ReadingReview.choose(price, missingPoint, missingPoint))
    }

    @Test fun agreementCanRepairAnUncertainGlyph() {
        val first = Read("HeIlo there", .6f)
        val better = Read("Hello there", .7f)
        assertEquals(better, ReadingReview.choose(first, better, better))
        assertEquals(first, ReadingReview.choose(first, better, first))
        assertEquals(better, ReadingReview.choose(Read("He□lo there", 0f), null, better))
        assertEquals(first.copy(confidence=.98f), ReadingReview.choose(first.copy(confidence=.98f), better, better))
    }

    @Test fun previousIndependentReadsBreakTiesOnlyOnCompatibleText() {
        val old = Read("Level six", 0f)
        val fresh = Read("LeveI six", 0f)
        assertTrue(ReadingReview.preferPrevious(old, fresh, 2))
        assertFalse(ReadingReview.preferPrevious(old, fresh, 1))
        assertFalse(ReadingReview.preferPrevious(old, Read("Enter dungeon", .3f), 3))
        assertFalse(ReadingReview.preferPrevious(Read("Stage 1", .99f), Read("Stage 2", .2f), 3))
    }

    @Test fun localContrastRecoversBothPolarities() {
        for (bg in listOf(50, 150)) {
            val pixels = IntArray(400) { (if (it < 40) 200 - bg else bg) * 0x010101 }
            ReadingReview.enhance(pixels, 20)
            assertEquals(255, pixels.last() and 255)
            assertEquals(0, pixels.first() and 255)
        }
    }

    @Test fun localChangeVetoesHistoryButUnrelatedAnimationDoesNot() {
        fun capture(x: Int, lang: String = "ja") = ReadingDelta.capture(128, 90, lang) { _, _, p ->
            p.fill(0)
            if (x >= 0) p[x + 128 * 8] = 1
        }
        val box = RegionText("Confirm", 8, 4, 52, 28)
        val old = capture(-1)
        assertTrue(capture(110).sameLabel(old, box))
        assertFalse(capture(22).sameLabel(old, box))
        assertFalse(capture(-1,"en").sameLabel(old, box))
        assertFalse(old.sameLabel(null, box))
    }
}
