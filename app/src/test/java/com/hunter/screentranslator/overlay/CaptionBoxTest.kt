package com.hunter.screentranslator.overlay

import org.junit.Assert.*
import org.junit.Test

class CaptionBoxTest {
    private val box = CaptionBox(200, 100, 400, 200)
    private fun transform(a: Contacts, b: Contacts) = box.transform(a, b, 800, 600, 96, 48)

    @Test fun scaleFollowsFingersAndPreservesFocalPoint() {
        val start = Contacts(300f, 150f, 100f)
        assertEquals(CaptionBox(150, 75, 600, 300), transform(start, start.copy(span = 150f)))
        assertEquals(CaptionBox(260, 145, 200, 100), transform(start, Contacts(310f, 170f, 50f)))
        assertEquals(box, transform(start, start))
    }

    @Test fun extremePinchesCannotLoseThePanel() {
        val start = Contacts(400f, 200f, 200f)
        assertEquals(CaptionBox(352, 176, 96, 48), transform(start, start.copy(span = 1f)))
        assertEquals(CaptionBox(0, 200, 800, 400), transform(start, Contacts(900f, 700f, 1000f)))
        for (i in 1..500) {
            val result = transform(start, Contacts(i * 2f, i.toFloat(), i.toFloat()))
            assertEquals(result, result.fit(800, 600))
            assertTrue(result.width >= 96 && result.height >= 48)
        }
    }

    @Test fun liftingOneFingerDoesNotJumpOrChangeScale() {
        val resized = transform(Contacts(400f, 200f, 100f), Contacts(400f, 200f, 150f))
        val remaining = Contacts(475f, 200f)
        assertEquals(resized, resized.transform(remaining, remaining, 800, 600, 96, 48))
        assertEquals(resized.copy(x = resized.x + 10),
            resized.transform(remaining, remaining.copy(x = 485f), 800, 600, 96, 48))
        assertEquals(CaptionBox(0, 400, 400, 200), transform(Contacts(300f, 150f), Contacts(-10f, 1050f)))
    }

    @Test fun toolbarAvoidsSelectedTextAndStaysOnScreen() {
        val source = CaptionBox(605, 230, 180, 200)
        for (width in listOf(232, 278)) {
            val bar = box.dock(width, 44, 3, 800, 600, source)
            assertFalse(bar.overlaps(source))
            assertFalse(bar.overlaps(box))
            assertEquals(bar, bar.fit(800, 600))
        }
        val tiny = box.dock(232, 44, 3, 144, 100, source)
        assertEquals(tiny, tiny.fit(144, 100))
    }
}
