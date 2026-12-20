package com.hunter.screentranslator.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingModeTest {
    private val now = 100_000_000L
    private val first = ReadingHistory().dropped(now)
    private val repeated = first.dropped(now + 1000)

    @Test fun newInstallStartsWithNodes() {
        assertEquals(ReadingMode.SMART, ReadingMode.parse(null))
        assertEquals(ReadingMode.SMART, ReadingMode.parse("obsolete"))
        assertEquals(ReadingMode.STANDARD, ReadingHistory().resolve(ReadingMode.SMART, false, now))
    }

    @Test fun oldNamesAndManualOverridesSurvive() {
        for (mode in listOf(ReadingMode.STANDARD, ReadingMode.COMPAT, ReadingMode.OCR)) {
            assertEquals(mode, ReadingMode.parse(mode.name))
            assertEquals(mode, repeated.resolve(mode, false, now + 2000))
            assertEquals(mode, repeated.resolve(mode, true, now + 2000))
        }
    }

    @Test fun singleDropFallsBackUntilReconnected() {
        assertEquals(ReadingMode.OCR, first.resolve(ReadingMode.SMART, false, now + 1))
        assertEquals(ReadingMode.STANDARD, first.resolve(ReadingMode.SMART, true, now + 1))
    }

    @Test fun twoDropsInDayRememberOcrEvenAfterReconnect() {
        assertEquals(ReadingMode.OCR, repeated.resolve(ReadingMode.SMART, true, now * 3))
        assertEquals(ReadingMode.OCR, first.dropped(now + 86_400_000L).resolve(ReadingMode.SMART, true, now * 2))
    }

    @Test fun oldOrFutureTimestampDoesNotCountTwice() {
        for (time in listOf(now + 86_400_001L, now - 1)) {
            assertEquals(ReadingMode.STANDARD, first.resolve(ReadingMode.SMART, false, time))
            assertEquals(ReadingMode.STANDARD, first.dropped(time).resolve(ReadingMode.SMART, true, time))
        }
    }
}
