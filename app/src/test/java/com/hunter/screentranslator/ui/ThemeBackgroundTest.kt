package com.hunter.screentranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeBackgroundTest {
    @Test fun noSavedChoiceUsesRiver() {
        assertEquals(70 to BackgroundPreset.RIVER.key, backgroundHeader(null))
    }

    @Test fun explicitChoicesSurviveRestart() {
        assertEquals(null, backgroundHeader(backgroundBytes(null, 0).inputStream()))
        for (key in 0..3) {
            assertEquals(35 to key, backgroundHeader(backgroundBytes(35, key).inputStream()))
        }
    }

    @Test fun transparencyIsInverseOfOpacity() {
        assertEquals(255, backgroundAlpha(0))
        assertEquals(128, backgroundAlpha(50))
        assertEquals(0, backgroundAlpha(100))
        assertTrue((1..100).all { backgroundAlpha(it) < backgroundAlpha(it - 1) })
    }

    @Test fun clampsInvalidPercentages() {
        assertEquals(255, backgroundAlpha(-1))
        assertEquals(0, backgroundAlpha(101))
    }

    @Test fun downscalesWithoutStretchingOrEnlarging() {
        assertEquals(1024 to 2048, backgroundSize(3000, 6000))
        assertEquals(2048 to 1536, backgroundSize(4096, 3072))
        assertEquals(600 to 800, backgroundSize(600, 800))
        assertEquals(1 to 2048, backgroundSize(1, Int.MAX_VALUE))
    }
}
