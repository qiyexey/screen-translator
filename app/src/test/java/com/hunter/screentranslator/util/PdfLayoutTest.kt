package com.hunter.screentranslator.util

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfLayoutTest {
    @Test fun tableGutterSplitsCellsButPreservesSpaces() {
        val line = RegionText("North bank   South", 20, 20, 400, 40)
        val words = listOf(RegionText("North", 20, 20, 80, 40),
            RegionText("bank", 88, 21, 120, 39), RegionText("South", 340, 20, 400, 40))
        assertEquals(listOf(RegionText("North bank", 20, 20, 120, 40), words.last()),
            PdfLayout.columns(line, words))
        val punctuation = line.copy(text = "North bank:   South")
        assertEquals(listOf(punctuation), PdfLayout.columns(punctuation, words))
    }

    @Test fun matchSharedEdgesAndCenterHeadings() {
        val title = RegionText("title", 120, 50, 880, 100)
        val left = RegionText("left", 70, 240, 390, 260)
        val right = RegionText("right", 640, 240, 930, 260)
        val rows = listOf(title, left, right, left.copy(top = 268, bottom = 288, right = 315),
            right.copy(top = 268, bottom = 288, left = 820))
        assertEquals(PdfLayout.Anchor.CENTER, PdfLayout.anchor(title, rows, 1000))
        assertEquals(PdfLayout.Anchor.LEFT, PdfLayout.anchor(left, rows, 1000))
        assertEquals(PdfLayout.Anchor.RIGHT, PdfLayout.anchor(right, rows, 1000))
    }

    @Test fun shiftedBoxSnapsToPrintedBandWithoutRuleOrNeighbour() {
        val area = RegionText("", 100, 200, 200, 240)
        val pixels = IntArray(100 * 40) { -1 }
        for (y in 10..23) for (x in 9..86 step 3) pixels[y * 100 + x] = -0x1000000
        for (y in 30..39) for (x in 0..95 step 4) pixels[y * 100 + x] = -0x1000000
        for (x in 0..99) pixels[27 * 100 + x] = -0x1000000
        for (y in 0..39) pixels[y * 100 + 3] = -0x1000000
        val row = RegionText("text", 113, 214, 192, 232)
        assertEquals(RegionText("text", 108, 209, 186, 225), PdfLayout.snap(row, area, pixels, -1))
        pixels.fill(-1)
        assertEquals(row, PdfLayout.snap(row, area, pixels, -1))
    }

    @Test fun darkBackgroundAndClippedPageEdge() {
        val area = RegionText("", 0, 0, 64, 24)
        val pixels = IntArray(64 * 24) { -0x1000000 }
        for (y in 0..14) for (x in 0..62 step 2) pixels[y * 64 + x] = -1
        val row = RegionText("night", 0, 2, 60, 20)
        assertEquals(RegionText("night", 0, 0, 64, 16), PdfLayout.snap(row, area, pixels, -0x1000000))
    }
}
