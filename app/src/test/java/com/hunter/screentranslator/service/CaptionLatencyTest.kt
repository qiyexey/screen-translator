package com.hunter.screentranslator.service

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import com.hunter.screentranslator.util.SubtitleTrack
import com.hunter.screentranslator.api.GameRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy

class CaptionLatencyTest {
    @Test fun stoppingCancelsDeferredDialogue() = runBlocking {
        val t = CaptionTiming()
        val session = Job()
        val display = CaptionDisplay(CoroutineScope(coroutineContext + session), t)
        t.received(1000)
        t.received(1600)
        display.submit(1600, 600, { 400L }, { 2000L }) { fail("painted after stop") }
        assertTrue(display.waiting)
        session.cancelAndJoin()
        assertFalse(display.waiting)
    }

    @Test fun overdueResultCannotRewindDialogue() = runBlocking {
        val t = CaptionTiming()
        val shown = mutableListOf<Long>()
        coroutineScope {
            val display = CaptionDisplay(this, t)
            t.received(1000)
            t.received(1600)
            display.submit(1600, 600, { 400L }, { 2000L }) { shown.add(1600L) }
            delay(260)
            display.submit(1000, 600, { 1260L }, { 2260L }) { shown.add(1000L) }
        }
        assertEquals(listOf(1600L), shown)
    }

    @Test fun readingHoldDoesNotBlockTranslationOrReplayOlderResults() = runBlocking {
        val t = CaptionTiming()
        val display = CaptionDisplay(this, t)
        val shown = mutableListOf<Long>()
        val done = CompletableDeferred<Unit>()
        withTimeout(2500) {
            flowOf(1000L, 1600L, 2300L, 3000L).translateCaptions { end, _ ->
                t.received(end)
                display.submit(end, 600, { 300L }, { 3500L }) {
                    shown.add(end)
                    if (end == 3000L) done.complete(Unit)
                }
            }
            assertEquals(listOf(1000L), shown)
            display.submit(1600, 600, { 500L }, { 3600L }) { fail("late result") }
            done.await()
            assertEquals(listOf(1000L, 1600L, 2300L, 3000L), shown)
        }
    }

    @Test fun briefResponseReorderingKeepsBothSpeakers() = runBlocking {
        val t = CaptionTiming()
        val shown = mutableListOf<Long>()
        coroutineScope {
            val display = CaptionDisplay(this, t)
            t.received(1000)
            t.received(1600)
            display.submit(1600, 600, { 400L }, { 2000L }) { shown.add(1600L) }
            delay(40)
            display.submit(1000, 600, { 1040L }, { 2040L }) { shown.add(1000L) }
        }
        assertEquals(listOf(1000L, 1600L), shown)
    }

    @Test fun nextPreviewDoesNotDiscardPendingTranslation() {
        val t = CaptionTiming()
        t.received(1000)
        assertTrue(t.preview(1000, 300, 1300))
        t.received(1700)
        assertFalse(t.preview(1700, 1000, 2700))
        assertEquals(1100L, t.duration(1000, 1000, 1900, 2900))
        assertTrue(t.duration(1700, 700, 1300, 3000) > 0)
        assertEquals(0L, t.duration(1000, 1000, 2100, 3100))
    }

    @Test fun slowRequestsExposeSourceAndHoldIsBounded() {
        val t = CaptionTiming()
        t.response(320)
        assertEquals(400L, t.previewDelay(5000, false))
        t.response(1800)
        assertEquals(200L, t.previewDelay(5000, false))
        t.received(1000)
        t.received(1700)
        assertEquals(601L, t.previewWait(1700, 1000))
        assertTrue(t.preview(1700, 1601, 3301))
        assertEquals(0L, t.duration(1000, 1000, 2301, 3301))
        assertTrue(t.duration(1700, 700, 1650, 3350) > 0)
        assertEquals(600L, t.hold(3450, 1000))
        assertEquals(0L, t.hold(3450, 2200))
    }

    @Test fun reorderedResponsesNeverReplaceANewerLineButExportBoth() = runBlocking {
        val track = SubtitleTrack()
        val screen = mutableListOf<String>()
        val timing = CaptionTiming()
        val secondDone = CompletableDeferred<Unit>()
        withTimeout(3000) {
            flowOf(1000L, 2000L).translateCaptions { end, secondary ->
                timing.received(end)
                val cue = track.add(end - 1000L, end, "pending")!!
                if (!secondary) secondDone.await()
                val translated = "translation $end"
                track.complete(cue, translated)
                if (timing.duration(end, 1000, 100, 2500) > 0) screen.add(translated)
                if (secondary) secondDone.complete(Unit)
            }
        }
        assertEquals(listOf("translation 2000"), screen)
        assertEquals("1\n00:00:00,000 --> 00:00:01,000\ntranslation 1000\n\n" +
            "2\n00:00:01,000 --> 00:00:02,000\ntranslation 2000", track.export())
        val pending = track.add(2000, 3000, "late")!!
        track.clear()
        track.complete(pending, "should not reappear")
        assertEquals("", track.export())
    }

    @Test fun stalePreviewsAndExpiredTranslationsAreSuppressed() {
        val clock = CaptionTiming()
        clock.received(1000)
        assertTrue(clock.preview(1000, 400, 1400))
        assertEquals(2450L, clock.duration(1000, 1500, 700, 1700))
        clock.received(1900)
        assertFalse(clock.preview(1900, 300, 2200))
        clock.received(3100)
        assertFalse(clock.preview(1900, 1500, 3400))
        assertEquals(0L, clock.duration(1900, 900, 2400, 4300))
        assertEquals(0L, clock.duration(3100, 1200, 5100, 8200))
    }

    @Test fun twoSlotsStayBoundedAndDrainBeforeReturning() = runBlocking {
        val inUse = mutableSetOf<Boolean>()
        val finished = mutableListOf<Int>()
        var peak = 0
        (0..9).asFlow().translateCaptions { id, lane ->
            assertTrue(inUse.add(lane))
            peak = maxOf(peak, inUse.size)
            delay(if (id == 0) 50L else 5L)
            inUse.remove(lane)
            finished.add(id)
        }
        assertEquals(2, peak)
        assertEquals((0..9).toList(), finished.sorted())
    }

    @Test fun cancelledSessionCannotPublishLateAnswers() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val visible = mutableListOf<Int>()
        val session = launch {
            flowOf(1, 2, 3).translateCaptions { line, _ ->
                started.complete(Unit)
                captionRequest(false, 5000) { delay(3000) }
                visible.add(line)
            }
        }
        started.await()
        session.cancelAndJoin()
        assertTrue(visible.isEmpty())
    }

    @Test fun timeoutAbortsBlockingCallAndOtherLaneSurvives() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(MockResponse().setBody("ok"))
            val client = OkHttpClient.Builder().addInterceptor(GameRequest.interceptor).build()
            val req = Request.Builder().url(server.url("/test")).build()
            val result = withTimeout(3500) {
                captionRequest(false, 700) {
                    client.newCall(req).execute().use { it.body?.string() }
                }
            }
            assertNull(result)
            assertEquals(1, server.requestCount)
            assertEquals("ok", captionRequest(true, 2000) {
                assertTrue(GameRequest.secondaryCaptionOnThisThread())
                client.newCall(req).execute().use { it.body?.string() }
            })
        }
    }

    @Test fun replay() = runBlocking {
        // Fixed audio clock. Six recognized phrases 100 ms apart, scaled for JVM tests.
        for (cost in listOf(30L, 165L)) {
            repeat(3) { pass ->
                val latencies = mutableListOf<Long>()
                val start = System.nanoTime()
                fun now() = (System.nanoTime() - start) / 1_000_000
                val lines = flow {
                    repeat(6) {
                        val due = 100L * it
                        delay((due - now()).coerceAtLeast(0))
                        emit(due)
                    }
                }.buffer(0)
                lines.translateCaptions { due, _ ->
                    delay(cost)
                    latencies.add(now() - due)
                }
                assertEquals(6, latencies.size)
                println("caption cost=$cost run=$pass median=${latencies.sorted()[2]} max=${latencies.maxOrNull()} n=${latencies.size}")
            }
        }
    }
}
