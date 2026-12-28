package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ReadingColorTest {
    private val blue = 0xff4e94b4.toInt()
    private val paper = 0xffe9f7f8.toInt()
    private val dark = 0xff182538.toInt()

    @Test fun changingInkDoesNotTintUnmarkedPaperEvenWithoutFontMetrics() {
        for (alpha in listOf(.6f, .8f, 1f)) {
            val pixels = IntArray(160 * 18) { paper }
            OverlayInk(paper, 0xffb45020.toInt()).compensate(pixels, 160, alpha)
            assertTrue(pixels.all { it == paper })
        }
    }

    @Test fun whiteStrokesOnAdjacentGrayLevelsDoNotFlipAtTheContrastThreshold() {
        for (level in 108..140) {
            val gray = -16777216 or (level * 0x010101)
            assertEquals(-1, OverlayInk(gray, -1).forOpacity(.8f).text)
        }
    }

    @Test fun darkThemeColoredTextStaysColoredWhenItNeedsMoreContrast() {
        val purple = 0xff985ec6.toInt()
        val pixels = IntArray(260 * 32) {
            if (it / 260 in 6..25 && it % 260 in 10..195 && it % 7 < 3) purple else dark
        }
        val look = ReadingSurface.inspect(pixels, 260, OverlayInk(dark, -1), immersive = true)
        assertNotNull(look.type)
        for (alpha in listOf(1f, .8f)) {
            val text = look.ink.forOpacity(alpha).text
            assertTrue((text and 255) > (text shr 16 and 255))
            assertTrue((text shr 16 and 255) > (text shr 8 and 255))
            val visible = OverlayInk.blend(dark, text, (alpha * 255).toInt(), 255)
            assertTrue(OverlayInk.contrast(visible, dark) >= 4.5)
        }
    }

    @Test fun shortHeadingCanHaveClearInkEvenWhenTooSmallToMeasure() {
        val pixels = IntArray(140 * 14) {
            if (it / 140 in 4..9 && it % 140 in 24..108 && it % 6 < 2) -1 else blue
        }
        val look = ReadingSurface.inspect(pixels, 140, OverlayInk(blue, -16777216), immersive = true)
        assertNull(look.type)
        assertEquals(-1, look.ink.text)
        assertEquals(-1, look.ink.forOpacity(.8f).text)
    }

    @Test fun dialogueRecognizesWhiteOnBlueAndColoredWarnings() {
        val row = GameDialogue.Row("Test", 10, 10, 90, 30)
        fun sample(bg: Int, fg: Int) = GameAppearance.sample(
            IntArray(2000) { if (it % 6 == 0) fg else bg }, row, 100, 100)
        assertEquals(0xffffff, sample(blue, -1).ink)
        val warning = sample(paper, 0xffe87637.toInt())
        assertTrue((warning.ink shr 16 and 255) > (warning.ink shr 8 and 255))
        assertTrue(GameAppearance.contrast(warning.background, warning.ink) >= 4.5)
    }

    @Test fun equalLuminanceRecolorInvalidatesOldOverlayButCompressionNoiseDoesNot() {
        // Both backgrounds have the same 3:6:1 grayscale value.
        fun frame(color: Int) = ReadingProbe.columns(192, 150) { x ->
            IntArray(150) { y -> if (y in 48..85 && x in 20..170) color else paper }
        }
        val a = frame(0x4080c0)
        val b = frame(0xc040c0)
        val box = RegionText("Test", 20, 48, 170, 86)
        assertTrue(a.differs(b))
        assertNull(a.follow(b, box, 192, 150, 0))
        assertFalse(a.differs(b, listOf(box)))
        assertFalse(a.differs(frame(0x4582bd)))
    }

    @Test fun quickOverlaysPreserveBlueRampsAndColorButIgnoreBorders() {
        val top = 0xff376887.toInt()
        fun sample(fg: Int, ramp: Boolean) = OverlayInk.sample(21, 9, matchSource = true) { x, y ->
            if (y in 2..6 && x in 4..16 && x % 3 == 1) fg
            else if (ramp) OverlayInk.blend(top, blue, y, 8) else paper
        }
        val header = sample(-1, true)
        assertTrue(header.vertical)
        assertEquals(top, header.start)
        assertEquals(blue, header.end)
        assertEquals(-1, header.text)
        assertTrue(header.needsShadow)
        val orange = sample(0xffed7d34.toInt(), false)
        assertTrue((orange.text shr 16 and 255) > (orange.text shr 8 and 255))
        assertTrue(OverlayInk.contrast(orange.start, orange.text) >= 4.5)
        val bordered = OverlayInk.sample(21, 9, matchSource = true) { x, y ->
            if (x == 0 || y == 0 || x == 14 && y == 4) -1 else blue
        }
        assertEquals(OverlayInk(blue, -16777216), bordered)
    }

    @Test fun roundedEndsDoNotCreateAnExtraLineWhenSamplingDrifts() {
        val width = 1200
        val height = 90
        for (shift in -4..4) {
            val pixels = IntArray(width * height) { i ->
                val x = i % width
                val y = i / width
                when {
                    y <= 2 + shift || y >= 87 + shift -> paper
                    y < 17 + shift && (x < 19 - shift || x >= width - 19 - shift) -> paper
                    y in 24 + shift..65 + shift && x in 320..879 && x % 20 < 6 -> -1
                    else -> blue
                }
            }
            val base = OverlayInk.sample(width, height, matchSource = true) { x, y -> pixels[y * width + x] }
            val look = ReadingSurface.inspect(pixels, width, base, immersive = true)
            assertTrue("shift=$shift", look.type?.centered == true)
            assertEquals(48, look.type?.size)
            assertEquals(-1, look.ink.text)
            assertEquals(paper, requireNotNull(look.paper)[0])
        }
    }

    @Test fun denseColoredAntialiasingDoesNotBiasThePaperEstimate() {
        val ink = OverlayInk.sample(21, 9, matchSource = true) { x, y ->
            when {
                (x + y) % 4 == 0 -> paper
                (x + y) % 4 == 1 -> 0xffe9f1e7.toInt()
                (x + y) % 4 == 2 -> 0xffecf2e9.toInt()
                else -> 0xffeb803e.toInt()
            }
        }
        assertEquals(paper, ink.start)
        assertEquals(paper, ink.end)
        assertTrue((ink.text shr 16 and 255) > (ink.text shr 8 and 255))
    }

    @Test fun textInTopRowIsNotAGradient() {
        val ink = OverlayInk.sample(21, 9, matchSource = true) { x, y ->
            if (y != 0) paper else when (x % 3) {
                0 -> 0xffffa075.toInt()
                1 -> 0xffe0f7e7.toInt()
                else -> 0xffecdfef.toInt()
            }
        }
        assertEquals(paper, ink.start)
        assertEquals(paper, ink.end)
    }

    @Test fun twoPixelGapBetweenSmallTextLinesDoesNotDoubleTheMeasuredSize() {
        for (lines in 2..3) {
            val height = 18 * lines + 4
            val data = IntArray(520 * height) {
                val y = it / 520
                if (y in 3 until height - 3 && (y - 3) % 18 < 16 && it % 520 in 20..425 && it % 11 < 3)
                    dark else paper
            }
            val look = ReadingSurface.inspect(data, 520, OverlayInk(paper, dark), immersive = true)
            assertEquals(18, look.type?.size)
            assertFalse(requireNotNull(look.type).centered)
        }
    }

    @Test fun colorsRemainReadableWhenTheQuickGridIsAmbiguous() {
        val random = kotlin.random.Random(131)
        repeat(75) {
            var reads = 0
            val look = OverlayInk.sample(2400, 1300, matchSource = true) { _, _ ->
                reads++
                random.nextInt()
            }
            assertTrue(reads <= 200)
            for (bg in listOf(look.start, look.end)) assertTrue(OverlayInk.contrast(bg, look.text) >= 4.5)
        }
        val gray = OverlayInk(0xfffff0b7.toInt(), -16777216).withSourceInk(0xff939393.toInt()).text
        assertEquals(gray and 255, gray shr 16 and 255)
    }

    @Test fun dialogueKeepsLayoutAcrossRecolorAndIgnoresTinyChanges() {
        val original = GameAppearance(0x172838, 0xfef0ba, false, .21f)
        val noise = GameAppearance(0x182a39, 0xfff5be, true, .23f)
        assertSame(original, original.recolor(noise))
        val light = GameAppearance(0xe9f7f8, 0x183255, true, .28f)
        assertEquals(original.copy(background = light.background, ink = light.ink), original.recolor(light))
        val row = GameDialogue.Row("Test", 10, 10, 90, 30)
        val striped = IntArray(32000) { if (it % 4 == 1) original.ink else original.background }
        val sample = GameAppearance.sample(striped, row, 100, 100)
        assertEquals(original.ink, sample.ink)
        assertEquals(original.background, sample.background)
    }

    @Test fun projectionDoesNotOverflowOrLeaveAColoredEdgeAtLowerOpacity() {
        for (alpha in listOf(.2f, .4f, .6f, .8f)) {
            val data = IntArray(240 * 40) { if (it % 240 in 22..39 && it / 240 in 6..30) -16777216 else paper }
            val other = data.copyOf()
            OverlayInk(paper, -16777216).compensate(data, 240, alpha)
            OverlayInk(paper, blue).compensate(other, 240, alpha)
            assertArrayEquals(data, other)
            assertEquals(paper, data[20 * 240 + 200])
            assertTrue(data.all { it ushr 24 == 255 })
            assertTrue((data[20 * 240 + 40] and 255) >= (data[20 * 240 + 40] shr 16 and 255))
        }
    }
}
