package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class GameTextImageTest {
    @Test fun pixelFontsUseIntegerRecoveryOnlyForSmallHighContrastPalettes() {
        fun image(width: Int, height: Int) = IntArray(width * height) { if (it % 15 == 0) -1 else 0 }
        assertEquals(3, GameTextImage.pixelScale(image(320, 64), 320, 64))
        assertEquals(2, GameTextImage.pixelScale(image(800, 160), 800, 160))
        assertEquals(1, GameTextImage.pixelScale(image(960, 241), 960, 241))
        assertEquals(1, GameTextImage.pixelScale(IntArray(4096) { it % 256 * 0x010101 }, 64, 64))
        assertEquals(1, GameTextImage.pixelScale(IntArray(4096) { if (it == 5) -1 else 0 }, 64, 64))
    }

    @Test fun outlinedStrokesIsolatedButSceneBoundaryIsLeftAlone() {
        val image = IntArray(80 * 32) { 0xff888888.toInt() }
        for (x in 10..60 step 10) for (y in 6..25) {
            val i = y * 80 + x
            image[i - 1] = 0xff111111.toInt()
            image[i] = -1
            image[i + 1] = 0xff111111.toInt()
        }
        assertTrue(GameTextImage.isolateOutlined(image, 80))
        assertEquals(0xff000000.toInt(), image[810])
        assertEquals(-1, image[809])
        assertEquals(-1, image[808])
        val sky = IntArray(80 * 32) { if (it % 80 < 10) -1 else 0 }
        val original = sky.copyOf()
        assertFalse(GameTextImage.isolateOutlined(sky, 80))
        assertArrayEquals(original, sky)
    }

    @Test fun enlargesSmallCropsWithoutShrinkingLargeOnes() {
        assertEquals(2f, GameTextImage.scale(720, 100, false))
        assertEquals(1f, GameTextImage.scale(800, 300, false))
        assertEquals(2f, GameTextImage.scale(800, 300, true))
        assertEquals(1f, GameTextImage.scale(2400, 320, true))
        val scale = GameTextImage.scale(1200, 450, true)
        assertTrue(scale > 1f && 1200 * 450 * scale * scale <= 1_200_001f)
    }

    @Test fun lowContrastLightTextBecomesDarkOnWhite() {
        val input = IntArray(100) { if (it < 85) 0xff333333.toInt() else 0xff606060.toInt() }
        assertTrue(GameTextImage.enhance(input))
        assertEquals(-1, input.first())
        assertEquals(0xff000000.toInt(), input.last())
    }

    @Test fun darkInkDoesNotInvertAndBlankFramesAreSkipped() {
        val input = IntArray(100) { if (it < 85) 0xffeeeeee.toInt() else 0xff646464.toInt() }
        assertTrue(GameTextImage.enhance(input))
        assertEquals(-1, input.first())
        assertEquals(0xff000000.toInt(), input.last())
        assertFalse(GameTextImage.enhance(IntArray(500) { if (it == 0) -1 else 0 }))
    }
}
