package com.hunter.screentranslator.util

import com.hunter.screentranslator.api.Adaptive
import com.hunter.screentranslator.api.Translator
import com.hunter.screentranslator.service.AudioSegmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ExperienceTest {
    @Test fun appRuleRoundTrip() {
        for (scene in Scene.entries) {
            val rule = AppRule(scene, "zh-TW", "ja")
            assertEquals(rule, AppRule.parse(rule.encode()))
        }
    }

    @Test fun unknownSettingsDoNotEnableAutomaticTranslation() {
        assertEquals(AppRule(), AppRule.parse(null))
        assertEquals(AppRule(), AppRule.parse("NEW|fr|en"))
        assertEquals(AppRule(Scene.MANUAL), AppRule.parse("MANUAL|bad|bad"))
    }

    @Test fun timestampAndMultilineText() {
        val track = SubtitleTrack()
        track.add(3612345, 3615555, "hello\n\n你好")
        assertEquals("1\n01:00:12,345 --> 01:00:15,555\nhello\n你好", track.export())
        track.clear()
        assertEquals("", track.export())
    }

    @Test fun exportedIntervalsNeverRunBackwards() {
        val track = SubtitleTrack()
        track.add(-10, 200, "a")
        track.add(100, 150, "b")
        assertTrue(track.export().contains("00:00:00,200 --> 00:00:00,201"))
    }

    @Test fun subtitleRetentionIsBounded() {
        val track = SubtitleTrack()
        repeat(1003) { track.add(it.toLong(), it + 1L, "cue $it") }
        val cues = track.export().split("\n\n")
        assertEquals(1000, cues.size)
        assertTrue(cues.first().endsWith("cue 3"))
        assertTrue(cues.last().startsWith("1000\n"))
    }

    private val loud = ByteArray(3200) { if (it % 2 == 0) 0 else 32 }

    @Test fun longSilenceIsNotUploadedWithSpeech() {
        val chunks = mutableListOf<Int>()
        val segmenter = AudioSegmenter { chunks.add(it.size) }
        val quiet = ByteArray(3200)
        repeat(500) { segmenter.feed(quiet, quiet.size) }
        repeat(5) { segmenter.feed(loud, loud.size) }
        repeat(10) { segmenter.feed(quiet, quiet.size) }
        assertEquals(listOf(12 * loud.size), chunks)
    }

    @Test fun continuousSpeechIsSplitWithoutPauses() {
        val chunks = mutableListOf<Int>()
        val segmenter = AudioSegmenter(16000, 4500) { chunks.add(it.size) }
        repeat(90) { segmenter.feed(loud, loud.size) }
        assertEquals(listOf(144000, 144000), chunks)
    }

    private class Fake(val outcome: Result<String>) : Translator {
        var calls = 0
        override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
            calls++
            return outcome
        }
    }

    @Test fun shortAndDisconnectedRequestsPreferLocal() = runBlocking {
        val online = Fake(Result.success("web"))
        val local = Fake(Result.success("local"))
        val router = Adaptive(online, local) { true }
        assertEquals("local", router.translate("hello", "zh").getOrThrow())
        assertEquals("web", router.translate("x".repeat(101), "zh").getOrThrow())
        assertEquals("local", Adaptive(online, local) { false }.translate("x".repeat(101), "zh").getOrThrow())
        assertEquals(1, online.calls)
    }

    @Test fun offlineFailureDoesNotContactProvider() = runBlocking {
        val web = Fake(Result.success("web"))
        val local = Fake(Result.failure(IllegalStateException()))
        assertTrue(Adaptive(web, local) { false }.translate("x", "zh").isFailure)
        assertEquals(0, web.calls)
        assertEquals("web", Adaptive(web, local) { true }.translate("x", "zh").getOrThrow())
    }

    @Test fun cancellationCannotTriggerPaidRetry() = runBlocking {
        val web = Fake(Result.success("web"))
        val local = Fake(Result.failure(CancellationException()))
        val result = runCatching { Adaptive(web, local) { true }.translate("x", "zh") }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(0, web.calls)
    }
}
