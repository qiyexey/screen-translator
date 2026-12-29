package com.hunter.screentranslator.util

import com.hunter.screentranslator.service.CaptionQueue
import com.hunter.screentranslator.service.AudioSegmenter
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ReadingResilienceTest {
    @Test fun untranslatedSpeechIsRetainedAsOriginalInExport() {
        val track = SubtitleTrack()
        track.add(0, 750, captionText("Good morning", " ", false))
        track.add(800, 1400, captionText("Thanks", "谢谢", true))
        assertTrue(track.export().contains("【原文】Good morning"))
        assertTrue(track.export().endsWith("Thanks\n谢谢"))
        assertEquals("OK", captionText("OK", "OK", true))
    }

    @Test fun outageStopsFallbackCallsInsideOneParagraph() = runBlocking {
        val rows = List(7) { i -> RegionText("Line $i", 8, 50 + 24*i, 280, 72 + 24*i) }
        val plan = ReadingPlan.create(rows, 400, List(7) { 19 }, emptySet(), emptySet(),
            false, true, true, "scope")
        val calls = mutableListOf<String>()
        plan.render(rows.indices.toList(), ReadingCache(), { _, text ->
            calls.add(text)
            if (text.contains('\n')) Result.success("merged") else Result.failure(java.io.IOException())
        }, allowPanelRetry = true) { _, _ -> fail() }
        assertEquals(3, calls.size)
        assertEquals(7, plan.incomplete)
    }

    @Test fun completeFailureCanBeRetriedFromReadingPanel() = runBlocking {
        val row = RegionText("Hello", 8, 48, 180, 70)
        val plan = ReadingPlan.create(listOf(row), 400, listOf(18), emptySet(), emptySet(),
            false, true, true, "scope")
        val cache = ReadingCache()
        plan.render(listOf(0), cache, { _, _ -> Result.failure(java.io.IOException()) },
            allowPanelRetry = true) { _, _ -> fail() }
        assertEquals(1, plan.incomplete)
        cache.retryMissing = true
        plan.render(listOf(0), cache, { _, _ -> Result.success("你好") },
            allowPanelRetry = true) { _, s -> assertEquals("你好", s) }
        assertEquals(0, plan.incomplete)
    }

    @Test fun captureHandlesTwoDelayedOverlayFramesWithoutIgnoringNewContent() {
        fun frame(n: Int) = ReadingProbe.sample(96, 180) { y ->
            IntArray(96) { x ->
                if (x in 10..78 && (n >= 1 && y in 20..47 || n >= 2 && y in 80..105 ||
                        n >= 3 && y in 134..160)) -1 else 0
            }
        }
        val first = listOf(RegionText("", 6, 16, 82, 52))
        val second = listOf(RegionText("", 6, 75, 82, 110))
        val sameBatch = ReadingProgress(frame(0))
        sameBatch.record(first + second, 0)
        assertFalse(sameBatch.moved(frame(1), 95))
        assertFalse(sameBatch.moved(frame(2), 160))
        assertTrue(sameBatch.moved(frame(3), 175))
        val progress = ReadingProgress(frame(0))
        progress.record(first, 0)
        progress.record(second, 90)
        assertFalse(progress.moved(frame(1), 120))
        assertFalse(progress.moved(frame(2), 200))
        assertTrue(progress.moved(frame(3), 240))
        val single = ReadingProgress(frame(0))
        single.record(first, 0)
        single.record(second, 380)
        assertTrue(single.moved(frame(1), 460))
    }

    @Test fun retryOnlyResendsMissingContextLine() = runBlocking {
        val rows = listOf("First","Second","Third").mapIndexed { i, text ->
            RegionText(text, 8, 50 + 24*i, 280, 72 + 24*i)
        }
        val plan = ReadingPlan.create(rows, 400, listOf(19,19,19), emptySet(), emptySet(),
            false, true, true, "scope")
        val cache = ReadingCache()
        plan.render(rows.indices.toList(), cache, { _, s ->
            if (s == "Second") Result.failure(java.io.IOException())
            else Result.success(s.uppercase().replace("\n", " "))
        }) { _, _ -> }
        assertEquals(1, plan.incomplete)
        cache.returning = true
        plan.render(rows.indices.toList(), cache, { _, _ -> error("closing panel sent a request") }) { _, _ -> }
        assertEquals(1, plan.incomplete)
        cache.retryMissing = true
        val calls = mutableListOf<String>()
        plan.render(rows.indices.toList(), cache, { _, s -> calls.add(s); Result.success("SECOND") }) { _, _ -> }
        assertEquals(listOf("Second"), calls)
        assertEquals(0, plan.incomplete)
        assertFalse(cache.retryMissing)
    }

    @Test fun finalSpeechWaitsForQueueWithoutDroppingAnotherClip() = runBlocking {
        var dropped = 0
        val audio = CaptionQueue<Int> { dropped++ }
        (1..3).forEach(audio::offer)
        val flush = launch { audio.finish(4) }
        yield()
        assertTrue(flush.isActive)
        val values = mutableListOf<Int>()
        for (value in audio) values.add(value)
        flush.join()
        assertEquals(listOf(2, 3, 4), values)
        assertEquals(1, dropped)
    }

    @Test fun stopWithSpeechFlushesExactlyOnce() {
        val sizes = mutableListOf<Int>()
        val segmenter = AudioSegmenter { sizes.add(it.size) }
        val pcm = ByteArray(16000) { if (it % 2 == 0) 0 else 60 }
        segmenter.feed(pcm, pcm.size)
        segmenter.flush()
        segmenter.flush()
        assertEquals(listOf(16000), sizes)
    }

    @Test fun savedHistoryNeverCrowdsOutNewTranslations() {
        val list = MutableList(1050) { i ->
            HistoryStore.Item(i.toLong(), "original", "translated", "test", "zh", "test", 0, i >= 550)
        }
        HistoryStore.trimRecent(list)
        assertEquals(500, list.count { it.favorite })
        assertEquals((0L..499L).toList(), list.filterNot { it.favorite }.map { it.id })
    }

    @Test fun thousandPageTurnsBoundCacheAndKeepActivePage() {
        val pages = LinkedHashMap<Int, Int>(24, .75f, true)
        repeat(1000) { index ->
            pages[index] = if (index % 50 == 0) 200 else 8
            trimDocumentPages(pages, index, 20, 128) { it.toLong() }
            assertTrue(index in pages)
            assertTrue(pages.size <= 20 && (pages.size == 1 || pages.values.sum() <= 128))
        }
        pages[984]
        pages[1000] = 8
        trimDocumentPages(pages, 1000, 16, 128) { it.toLong() }
        assertTrue(984 in pages)
        assertFalse(985 in pages)
    }
}
