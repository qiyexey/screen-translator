package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ReadingGeometryTest {
    @Test fun projectionRoundTripsAcrossInsetsScalesAndRotation() {
        val screens = listOf(720 to 1280, 1080 to 2400, 1256 to 2760, 1440 to 3200,
            1840 to 2208, 2048 to 2732, 2560 to 1600, 2160 to 3840)
        for ((w, h) in screens + screens.map { it.second to it.first }) {
            val display = ReadingDisplay(w, h)
            val scale = minOf(1.0, 2560.0 / maxOf(w,h), kotlin.math.sqrt(3000000.0 / w / h))
            val fw = (w * scale).toInt()
            val fh = (h * scale).toInt()
            for (bars in listOf(0, 48, 96, 148)) {
                val right = w - if (w > h) bars else 0
                val bottom = h - if (w > h) 0 else bars
                val source = RegionText("example", 50, bottom - 120, right - 50, bottom - 25)
                val area = display.selection(source, false)!!
                val frame = area.scaled(fw, fh)!!
                val projected = ImmersivePage.toScreen(frame, fw, fh, display.width, display.height)
                assertTrue(abs(source.top - projected.top) <= 3)
                assertTrue(abs(source.right - projected.right) <= 3)
                assertTrue(abs(source.bottom - projected.bottom) <= 3)
                val mask = display.mask(projected, fw, fh)
                assertTrue(mask.left <= frame.left && mask.right >= frame.right &&
                    mask.top <= frame.top && mask.bottom >= frame.bottom)
            }
        }
    }

    @Test fun selectionsRejectInvisibleRegions() {
        val d = ReadingDisplay(800, 1200)
        val s = d.selection(RegionText("", -50, 88, 850, 1220), true)!!
        assertEquals(ReadingArea(0, 88, 800, 1200, 800, 1200, true), s)
        assertNull(d.selection(RegionText("", -60, 0, -20, 300), false))
    }

    @Test fun iconInsetsMoveWithTheNodeUntilItsLayoutChanges() {
        val row = RegionText("Hello", 10, 300, 700, 414)
        val moved = row.copy(top = 100, bottom = 214)
        for (left in listOf(0, 92)) for (right in listOf(0, 106)) {
            val anchor = ReadingAnchor(row, left, right)
            assertEquals(moved.copy(left = 10 + left, right = 700 - right), anchor.follow(moved))
            assertNull(anchor.follow(moved.copy(left = 30)))
            assertNull(anchor.follow(moved.copy(bottom = 200)))
        }
    }

    @Test fun tinyLinesShareTheAvailableGapWithoutTouching() {
        val row = RegionText("small", 10, 12, 140, 22)
        val next = row.copy(top = 32, bottom = 42)
        val rows = listOf(row, next)
        assertEquals(4, ReadingFinePrint.room(row, rows, 128, 36))
        assertEquals(4, ReadingFinePrint.room(next, rows, 128, 36))
        assertEquals(0, ReadingFinePrint.room(row, listOf(row.copy(top = 11)), 128, 36))
        assertEquals(0, ReadingFinePrint.room(row, rows, 128, 10))
    }

    @Test fun finePrintStopsAtArtworkOrBackgroundChange() {
        for (paper in listOf(0xff192030.toInt(), -1)) {
            assertEquals(6, ReadingFinePrint.blankPadding(100, 6) { _, _, pixels -> pixels.fill(paper) })
            assertEquals(3, ReadingFinePrint.blankPadding(100, 10) { step, above, pixels ->
                pixels.fill(paper)
                if (step == 4 && above) pixels.fill(paper.inv(), 15, 24)
            })
        }
    }

    @Test fun rescanScalesSmallCropsButBoundsAllocation() {
        assertEquals(4, ReadingFinePrint.scale(480, 130))
        assertEquals(0, ReadingFinePrint.scale(4, 100))
        for (width in listOf(300, 600, 1080, 1440, 4096, 8192)) {
            val factor = ReadingFinePrint.scale(width, 450)
            assertTrue(factor * factor * width * 450 <= 3000000)
            assertTrue(factor * width <= 4096)
        }
    }
}
