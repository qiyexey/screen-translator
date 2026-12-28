package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ComicLayoutTest {
    private fun group(vararg lines: RegionText, divider: Int = -1) =
        ComicLayout.group(lines.toList(), 200, 180) { x, y ->
            check(x in 0..199 && y in 0..179)
            if (x == divider) 0 else -1
        }

    @Test fun verticalColumnsReadRightToLeftEvenWithStaggeredTops() {
        val a = RegionText("です", 60, 10, 80, 70)
        val b = RegionText("元気", 89, 17, 109, 80)
        assertEquals("元気です", group(a, b).single().text)
        val split = group(a, b, divider = 85)
        assertEquals(2, split.size)
        assertTrue(split.first().right <= 85 && split.last().left > 85)
    }

    @Test fun fragmentsRunTopDownAndStayWithinImage() {
        val a = RegionText("山", 0, 0, 16, 16)
        val b = RegionText("川", 0, 18, 16, 34)
        val box = group(b, a).single()
        assertEquals("山川", box.text)
        assertEquals(0, box.left)
    }

    @Test fun horizontalDialogueKeepsSpacesAndIgnoresDistantCaption() {
        val a = RegionText("Hello", 35, 25, 110, 45)
        val b = RegionText("there!", 40, 49, 112, 69)
        val c = RegionText("Later", 35, 110, 120, 130)
        assertEquals(listOf("Hello there!", "Later"), group(c, b, a).map { it.text })
    }

    @Test fun blankSpaceIsSharedWithoutCrossingContoursOrAdjacentText() {
        val a = RegionText("Hello", 50, 20, 110, 80)
        val b = RegionText("Bye", 144, 24, 184, 84)
        val pair = listOf(a, b)
        fun fit(row: RegionText, width: Int = 250, clear: (Int, Int) -> Boolean = { _, _ -> true }) =
            ComicLayout.fitBubble(row, ComicLayout.room(row, pair, width, 180, 40), 40, false, clear)
        val left = fit(a)
        val right = fit(b)
        assertTrue(left.left < a.left && left.right > a.right)
        assertTrue(left.right < right.left)
        assertEquals(a.left + a.right, left.left + left.right)
        assertTrue(left.top < a.top && left.bottom > a.bottom)
        assertEquals(a.right, fit(a) { x, _ -> x != 115 }.right)
        assertEquals(a.right, fit(a, 110).right)
        assertEquals(a.top, fit(a) { _, y -> y != 17 }.top)
    }

    @Test fun diagonalBalloonsCannotGrowIntoEachOtherOrOverBorders() {
        val pair = listOf(RegionText("A", 30, 60, 90, 90), RegionText("B", 110, 110, 145, 175))
        val boxes = pair.map { row ->
            ComicLayout.fitBubble(row, ComicLayout.room(row, pair, 200, 200, 30), 30, false) { x, y ->
                assertTrue(x in 0..199 && y in 0..199)
                x != 25 || y != 95
            }
        }
        assertTrue(boxes[0].right < boxes[1].left || boxes[0].bottom < boxes[1].top)
        assertTrue(boxes[0].left > 25 || boxes[0].bottom <= 95)
    }

    @Test fun darkBalloonsAllowWhiteTextButRespectBrightDividers() {
        val rows = listOf(RegionText("Good", 25, 10, 110, 32), RegionText("night", 35, 41, 105, 62))
        val black = 0xff16171a.toInt()
        assertEquals("Good night", ComicLayout.group(rows, 140, 100) { _, _ -> black }.single().text)
        val split = ComicLayout.group(rows, 140, 100) { _, y -> if (y == 36) -1 else black }
        assertEquals(rows, split)
    }

    @Test fun pairedMarksAndDictionaryWordsStayTogether() {
        val phrase = "快看天空！"
        val cuts = BooleanArray(phrase.length + 1).apply { this[2] = true }
        assertEquals(listOf("快看","天空！"), ComicBreaks.wrap(phrase, 3, cuts))
        for (text in listOf("「真的准备好了吗？」","再等一会儿……好吗？","先别急着走，我们再等一会儿。")) {
            for (width in 2..8) {
                val lines = ComicBreaks.wrap(text, width, BooleanArray(text.length + 1)) ?: continue
                assertEquals(text, lines.joinToString(""))
                assertTrue(lines.none { it.length > width || it.first() in "」，。？！" || it.last() == '「' })
                assertFalse(lines.joinToString("|").contains("…|…"))
            }
        }
    }

    @Test fun nonCellTextUsesShapingEngine() {
        assertTrue(ComicBreaks.supported("きっと大丈夫！"))
        for (text in listOf("A组 7:30","مرحبا","🚢","一".repeat(97),"字\uFE00")) assertFalse(ComicBreaks.supported(text))
    }

    @Test fun modeSurvivesReopeningAndInvalidSettingsFallBack() {
        assertEquals("comic", ImageTranslateMode.normalize("comic"))
        assertEquals("overlay", ImageTranslateMode.normalize("unknown"))
    }
}
