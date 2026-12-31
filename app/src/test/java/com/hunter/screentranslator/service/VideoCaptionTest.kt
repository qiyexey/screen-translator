package com.hunter.screentranslator.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class VideoCaptionTest {
    @Test fun shortReplySurvivesButClickDoesNot() {
        val clips = mutableListOf<Int>()
        val split = AudioSegmenter.captions(16000, true) { clips.add(it.size / 32) }
        split.feed(loud, loud.size)
        repeat(31) { split.feed(quiet, quiet.size) }
        repeat(5) { split.feed(loud, loud.size) }
        repeat(30) { split.feed(quiet, quiet.size) }
        assertEquals(listOf(520), clips)
    }

    @Test fun hardLimitRewindsToPauseAndKeepsEverySample() {
        val pieces = mutableListOf<ByteArray>()
        val split = AudioSegmenter.captions(16000, true) { pieces.add(it) }
        val input = List(35) { loud } + List(4) { quiet } + List(21) { loud }
        input.forEach { split.feed(it, it.size) }
        assertEquals(160L, split.trailingSilenceMs)
        assertEquals(840 * 32, split.retainedBytes)
        split.flush()
        assertEquals(0, split.retainedBytes)
        assertEquals(listOf(1560, 840), pieces.map { it.size / 32 })
        assertArrayEquals(input.reduce { a, b -> a + b }, pieces[0] + pieces[1])
    }

    @Test fun mediumPauseEndsPhraseBeforeNextWords() {
        val emitted = mutableListOf<Int>()
        val split = AudioSegmenter.captions(16000, true) { emitted.add(it.size / 32) }
        repeat(35) { split.feed(loud, loud.size) }
        repeat(6) { split.feed(quiet, quiet.size) }
        repeat(19) { split.feed(loud, loud.size) }
        split.flush()
        assertEquals(listOf(1640, 760), emitted)
    }

    private val loud = ByteArray(1280) { if (it % 2 == 0) 0 else 12 }
    private val quiet = ByteArray(1280)

    @Test fun localSpeechUsesShortPauseAndPreservesTail() {
        val emitted = mutableListOf<Int>()
        val local = AudioSegmenter.captions(16000, true) { emitted.add(it.size / 32) }
        repeat(12) { local.feed(loud, loud.size) }
        repeat(7) { local.feed(quiet, quiet.size) }
        assertTrue(emitted.isEmpty())
        local.feed(quiet, quiet.size)
        assertEquals(320L, local.trailingSilenceMs)
        repeat(6) { local.feed(loud, loud.size) }
        local.flush()
        assertEquals(0L, local.trailingSilenceMs)
        assertEquals(listOf(800, 240), emitted)
    }

    @Test fun continuousLocalSpeechHasShorterFirstWindow() {
        for (fast in listOf(true, false)) {
            val emitted = mutableListOf<Int>()
            val split = AudioSegmenter.captions(16000, fast) { emitted.add(it.size / 32) }
            repeat(113) { split.feed(loud, loud.size) }
            assertEquals(listOf(if (fast) 2400 else 4520), emitted)
        }
    }

    @Test fun naturalBreakWinsBeforeHardLimit() {
        val emitted = mutableListOf<Int>()
        val split = AudioSegmenter.captions(16000, true) { emitted.add(it.size / 32) }
        repeat(42) { split.feed(loud, loud.size) }
        repeat(4) { split.feed(quiet, quiet.size) }
        assertEquals(listOf(1840), emitted)
    }

    @Test fun nextRecognitionCanStartWhileFirstTranslationWaits() = runBlocking {
        val queue = CaptionQueue<Int> { fail("unexpected drop") }
        queue.offer(1)
        queue.finish(2)
        val second = CompletableDeferred<Unit>()
        val rendered = mutableListOf<Int>()
        withTimeout(3000) {
            queue.pipeline { id ->
                if (id == 2) second.complete(Unit)
                id
            }.collect { id ->
                if (id == 1) second.await()
                rendered.add(id)
            }
        }
        assertEquals(listOf(1, 2), rendered)
    }
}
