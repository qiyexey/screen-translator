package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ReadingSurfaceTest {
    private val navy = 0xff153b72.toInt()
    private val ramp = OverlayInk(0xffdedede.toInt(), -16777216, 0xfffafafa.toInt())
    private fun paper(x: Int, y: Int) =
        OverlayInk.blend(ramp.start, ramp.end, x, 199) - (y % 9) * 0x010101

    private fun grid(stroke: Int) = IntArray(200 * 56) {
        val x = it % 200
        val y = it / 200
        if (y in 10..39 && x in 25..179 && (x - 25) % 16 < stroke) navy else paper(x, y)
    }

    @Test fun replacesStrokesWhileKeepingTextureAndForegroundHue() {
        val data = grid(4)
        val look = ReadingSurface.inspect(data, 200, ramp)
        assertEquals(navy, look.ink.text)
        val repaired = requireNotNull(look.paper)
        assertFalse(repaired.contains(navy))
        assertEquals(data[20 * 200 + 37], repaired[20 * 200 + 37])
        assertTrue(OverlayInk.distance(paper(26, 20), repaired[20 * 200 + 26]) <= 1)
        assertEquals(35, look.type?.size)
        assertEquals(25, look.type?.inset)
        assertEquals(500, look.type?.weight)
    }

    @Test fun matchesLightNormalAndBoldOnGradient() {
        for ((stroke, weight) in listOf(1 to 300, 3 to 400, 6 to 700)) {
            assertEquals(weight, ReadingSurface.inspect(grid(stroke), 200, ramp).type?.weight)
        }
    }

    @Test fun noTextOrDensePatternNeverBecomesAnImagePatch() {
        assertNull(ReadingSurface.inspect(grid(0), 200, ramp).paper)
        assertNull(ReadingSurface.inspect(IntArray(2000) { if (it % 2 == 0) navy else -1 }, 200, ramp).paper)
    }

    @Test fun fullWidthBlueHeaderKeepsTheBrightCenteredSourceInsteadOfBlackFallback() {
        val blue = 0xff4e94b4.toInt()
        val pixels = IntArray(560 * 42) {
            val x = it % 560
            val y = it / 560
            when {
                y == 0 || x == 0 -> -1
                y in 11..30 && x in 140 until 420 && x % 10 in 2..4 -> 0xffeaf4f8.toInt()
                else -> blue
            }
        }
        val base = OverlayInk(blue, -16777216)
        val result = ReadingSurface.inspect(pixels, 560, base, immersive = true)
        val type = requireNotNull(result.type)
        assertEquals(23, type.size)
        assertTrue(type.centered)
        assertEquals(-1, result.ink.text)
        assertEquals(blue, result.ink.start)
        assertEquals(base, ReadingSurface.inspect(pixels, 560, base).ink)
    }

    @Test fun leftAlignedWarningKeepsItsHueWithExtraContrast() {
        val paper = 0xffe8f7f8.toInt()
        val orange = 0xffe87637.toInt()
        val data = IntArray(450 * 26) { i ->
            if (i / 450 in 5..20 && i % 450 in 4..317 && i % 9 < 3) orange else paper
        }
        val result = ReadingSurface.inspect(data, 450, OverlayInk(paper, -16777216), immersive = true)
        assertFalse(requireNotNull(result.type).centered)
        assertTrue(OverlayInk.contrast(paper, result.ink.text) >= 4.5)
        assertTrue((result.ink.text shr 16 and 255) > (result.ink.text shr 8 and 255))
        val tinted = OverlayInk(0xffeaf2e8.toInt(), -16777216)
        val corrected = ReadingSurface.inspect(data, 450, tinted, immersive = true)
        assertEquals(paper, corrected.ink.start)
        assertEquals(paper, corrected.ink.end)
    }

    @Test fun centeredGeometryAloneDoesNotCenterTheBrowserTitle() {
        val pixels = IntArray(460 * 58) { i ->
            if (i / 460 in 17..38 && i % 460 in 2..250 && i % 10 < 4) -1 else -16777216
        }
        val result = ReadingSurface.inspect(pixels, 460, OverlayInk(-16777216, -1), immersive = true)
        assertFalse(requireNotNull(result.type).centered)
    }

    @Test fun compensationUsesRestoredPaperInsteadOfFlatteningIt() {
        val data = grid(4)
        val look = ReadingSurface.inspect(data, 200, ramp)
        val paper = requireNotNull(look.paper)
        look.ink.compensate(data, 200, 1f, paper)
        assertArrayEquals(paper, data)
    }
}
