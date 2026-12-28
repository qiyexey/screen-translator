package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class OverlayInkTest {
    private val paper = 0xfffff4d7.toInt()
    private val navy = 0xff152439.toInt()
    private val blue = 0xff1554ac.toInt()
    private val light = 0xffe0f5ff.toInt()

    @Test fun tintedPaperAndBlueLink() {
        val ink = OverlayInk.sample(201, 41) { x, y ->
            if (y in 6..34 && x % 30 == 0) blue else paper
        }
        assertEquals(OverlayInk(paper, blue), ink)
    }

    @Test fun nightModeAndBrightText() {
        val ink = OverlayInk.sample(21, 9) { x, y ->
            if (x % 3 == 1 && y in 2..7) light else navy
        }
        assertEquals(OverlayInk(navy, light), ink)
    }

    @Test fun ignoreBorderAndSingleOutlier() {
        val ink = OverlayInk.sample(21, 9) { x, y ->
            if (y == 0 || x == 20 || x == 3 && y == 6) navy else paper
        }
        assertEquals(paper, ink.start)
        assertEquals(paper, ink.end)
        assertEquals(0xff000000.toInt(), ink.text)
    }

    @Test fun horizontalAndVerticalRamps() {
        val horizontal = OverlayInk.sample(21, 9) { x, _ -> navy + x * 0x020201 }
        val vertical = OverlayInk.sample(21, 9) { _, y -> navy + y * 0x040404 }
        assertNotEquals(horizontal.start, horizontal.end)
        assertFalse(horizontal.vertical)
        assertNotEquals(vertical.start, vertical.end)
        assertTrue(vertical.vertical)
    }

    @Test fun mixedLightAndDarkUsesSolidReadableFill() {
        val ink = OverlayInk.sample(21, 9) { x, _ -> -16777216 + (x * 255 / 20) * 0x010101 }
        assertEquals(ink.start, ink.end)
        assertTrue(OverlayInk.contrast(ink.start, ink.text) >= 4.5)
    }

    @Test fun alphaCorrectionStrengthensGrayWithoutChangingBackground() {
        val gray = OverlayInk(-1, 0xff737373.toInt())
        assertEquals(gray, gray.forOpacity(1f))
        val improved = gray.forOpacity(0.8f)
        assertEquals(gray.start, improved.start)
        assertTrue(OverlayInk.contrast(-1, improved.text) > OverlayInk.contrast(-1, gray.text))
    }

    @Test fun lightAndDarkProjectionSuppressUnderlyingStrokes() {
        for ((paper, ink) in listOf(-1 to -16777216, -16777216 to -1)) {
            val pixels = intArrayOf(paper, ink)
            OverlayInk(paper, ink).compensate(pixels, 2, 0.8f)
            fun output(i: Int, source: Int) = ((pixels[i] and 255) * 4 + (source and 255)) / 5
            // At 80% opacity an uncorrected original black/white stroke differs by 51.
            assertTrue(kotlin.math.abs(output(0, paper) - output(1, ink)) <= 6)
        }
    }

    @Test fun projectionFeathersThePaperWithoutHardBorders() {
        val pixels = IntArray(30 * 12) { -1 }
        pixels[96] = -16777216
        OverlayInk(-1, -16777216).compensate(pixels, 30, 0.8f)
        assertEquals(-1, pixels.first())
        assertEquals(-1, pixels.last())
        assertTrue((pixels[31] and 255) > (pixels[95] and 255))
    }

    @Test fun coloredWarningDoesNotTintTheEntireTranslucentStrip() {
        val bg = 0xffe9f7f8.toInt()
        val fg = 0xffe26922.toInt()
        val pixels = IntArray(120 * 24) { if (it % 8 == 0) fg else bg }
        OverlayInk(bg, fg).compensate(pixels, 120, .8f)
        fun composite(i: Int, src: Int, shift: Int) =
            (4 * (pixels[i] ushr shift and 255) + (src ushr shift and 255)) / 5
        val center = 120 * 12 + 48
        for (shift in listOf(16, 8, 0)) {
            assertTrue(kotlin.math.abs(composite(center, fg, shift) - composite(center + 1, bg, shift)) <= 2)
        }
        assertTrue(composite(center, fg, 0) - composite(center, fg, 16) in 13..17)
    }

    @Test fun replacementColorMustNotChangeThePaperOrTheOppositeMargin() {
        for ((bg, fg) in listOf(0xff150f0f.toInt() to -1, 0xffe9f7f8.toInt() to 0xffed7322.toInt())) {
            val a = IntArray(220 * 42) { if (it % 220 in 30..75 && it / 220 in 10..30) fg else bg }
            val b = a.copyOf()
            OverlayInk(bg, -1).compensate(a, 220, .8f)
            OverlayInk(bg, -16777216).compensate(b, 220, .8f)
            assertArrayEquals(a, b)
            assertEquals(bg, a[20 * 220 + 174])
        }
    }

    @Test fun unobstructedMidtoneGradientCanBeRecoveredWithinRoundingError() {
        val ink = OverlayInk(0xff456980.toInt(), -1, 0xff90afc2.toInt())
        val pixels = IntArray(100 * 20) { if (it % 7 == 0) -1 else -16777216 }
        val original = pixels.copyOf()
        ink.compensate(pixels, 100, .8f)
        for (i in pixels.indices) {
            val expected = OverlayInk.blend(ink.start, ink.end, i % 100, 99)
            val shown = OverlayInk.blend(original[i], pixels[i], 204, 255)
            assertTrue(OverlayInk.distance(expected, shown) <= 1)
        }
    }

    @Test fun projectionKeepsGradientDirectionAndOpaquePixels() {
        for (vertical in listOf(false, true)) {
            val ink = OverlayInk(navy, light, blue, vertical)
            val pixels = IntArray(6)
            ink.compensate(pixels, 3, 1f)
            assertEquals(navy, pixels.first())
            assertEquals(blue, pixels.last())
            assertEquals(if (vertical) navy else blue, pixels[2])
        }
    }

    @Test fun compressionNoiseDoesNotRepaintButThemeChangesDo() {
        assertTrue(OverlayInk(navy, light).similar(OverlayInk(navy + 0x030405, light)))
        assertFalse(OverlayInk(navy, light).similar(OverlayInk(light, navy)))
    }

    @Test fun randomTexturesStayLegibleAndSamplingIsBounded() {
        val random = Random(17)
        repeat(160) {
            var reads = 0
            val ink = OverlayInk.sample(3000, 6000) { x, y ->
                assertTrue(x in 0..2999 && y in 0..5999)
                reads++
                random.nextInt()
            }
            assertTrue(reads <= 200)
            for (bg in listOf(ink.start, ink.end)) assertTrue(OverlayInk.contrast(bg, ink.text) >= 4.5)
        }
        assertEquals(OverlayInk.fallback, OverlayInk.sample(0, 1) { _, _ -> error("invalid read") })
    }

    @Test fun blankSpaceStopsAtFirstRuleOrIcon() {
        val strip = IntArray(120) { paper }
        val ink = OverlayInk(paper, navy)
        assertEquals(30, ink.clearColumns(strip, 30))
        strip[2 * 30 + 12] = navy
        assertEquals(12, ink.clearColumns(strip, 30))
        assertEquals(0, ink.copy(end = light).clearColumns(strip, 30))
    }

    @Test fun shortTranslationCoversOriginalAndLongOneStopsAtNeighbours() {
        val box = LabelBounds(10, 15, 90, 45)
        val neighbors = listOf(LabelBounds(114, 20, 180, 50), LabelBounds(96, 55, 160, 80))
        assertEquals(box, box.fit(200, 200, 45, 32, neighbors))
        assertEquals(LabelBounds(10, 15, 114, 55), box.fit(200, 200, 240, 32, neighbors))
    }

    @Test fun expansionStopsAtViewportAndFourLines() {
        val box = LabelBounds(0, 0, 45, 20)
        assertEquals(LabelBounds(0, 0, 80, 80), box.fit(80, 200, 800, 20, emptyList()))
        assertEquals(LabelBounds(0, 0, 80, 38), box.fit(80, 38, 180, 20, emptyList()))
    }
}
