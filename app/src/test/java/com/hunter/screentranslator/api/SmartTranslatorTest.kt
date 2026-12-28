package com.hunter.screentranslator.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SmartTranslatorTest {
    private var now = 1000L
    private val health = RouteHealth { now }
    private val calls = mutableListOf<String>()
    private var online = true
    private val localKey = TranslationEngine.HYMT_LOCAL.key
    private fun fake(name: String, outcome: () -> Result<String> = { Result.success(name) }) =
        object : Translator {
            override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
                calls += name
                assertEquals("ja", sourceLang)
                assertEquals("zh", targetLang)
                return outcome()
            }
        }
    private fun router(
        economy: Boolean = false, context: Boolean = false,
        normal: Translator = fake("main"), local: Translator = fake("local")
    ) = SmartTranslator(normal, local, "main", economy, context, health) { online }

    private suspend fun Translator.ask(size: Int = 10) = translate("文".repeat(size), "zh", "ja")

    @Test fun balancedPrefersLocalShortTextAndContextualMain() = runBlocking {
        assertEquals("local", router().ask().getOrThrow())
        assertEquals("main", router(context = true).ask().getOrThrow())
        assertEquals("main", router().ask(101).getOrThrow())
        assertEquals("local", router(economy = true, context = true).ask(500).getOrThrow())
        assertEquals("main", router(economy = true).ask(MAX_TOTAL_CHARS + 1).getOrThrow())
    }

    @Test fun samplesAreScopedByLengthAndEngineAndExpire() {
        repeat(2) {
            health.record(localKey, 24, 2000, true)
            health.record("main", 20, 250, true)
        }
        assertFalse(health.localFirst("main", 20, false, false))
        assertTrue(health.localFirst("other", 20, false, false))
        assertTrue(health.localFirst("main", 20, false, true))
        health.record("main", 24, 0, false)
        assertTrue(health.localFirst("main", 20, true, false))
        assertFalse(health.localFirst("main", 140, true, false))
        now += 30_000
        assertFalse(health.localFirst("main", 20, true, false))
        health.record(localKey, 20, 100, false)
        assertFalse(health.localFirst("main", 10, false, false))
        health.clear()
        assertTrue(health.localFirst("main", 20, false, false))
    }

    @Test fun offlineAndMidCallDisconnectDoNotFallThroughToCloud() = runBlocking {
        val failed = fake("local") { online = false; Result.failure(IllegalStateException()) }
        assertTrue(router(local = failed).ask().isFailure)
        assertTrue(router(context = true, local = failed).ask(300).isFailure)
        assertEquals(listOf("local", "local"), calls)
    }

    @Test fun eachSideGetsOnlyOneAttemptAndEmptyRepliesAreFailures() = runBlocking {
        val failing = fake("main") { throw IllegalStateException("failed") }
        assertEquals("local", router(normal = failing).ask(200).getOrThrow())
        assertEquals("main", router(local = fake("local") { Result.success(" ") }).ask().getOrThrow())
        assertEquals(listOf("main", "local", "local", "main"), calls)
    }

    @Test fun cancelledCallsNeverRetry() = runBlocking {
        val failed = fake("cancel") { Result.failure(CancellationException()) }
        val thrown = fake("cancel") { throw CancellationException() }
        assertTrue(runCatching { router(local = failed).ask() }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { router(normal = thrown).ask(200) }.exceptionOrNull() is CancellationException)
        assertEquals(listOf("cancel", "cancel"), calls)
    }

    @Test fun legacyLocalBackupStillHandlesFailedLongRequests() = runBlocking {
        val main = fake("main") { Result.failure(IllegalArgumentException()) }
        assertEquals("local", Adaptive(main, fake("local"), true) { true }.ask(110).getOrThrow())
        assertEquals(listOf("main", "local"), calls)
    }
}
