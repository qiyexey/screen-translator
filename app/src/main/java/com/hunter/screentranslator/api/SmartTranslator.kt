package com.hunter.screentranslator.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Process-only timings from real calls, never from cache hits. No text is recorded. */
internal class RouteHealth(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Sample(val ms: Long, val count: Int, val failed: Boolean, val at: Long)
    private val samples = mutableMapOf<Pair<String, Boolean>, Sample>()

    @Synchronized fun record(engine: String, size: Int, ms: Long, success: Boolean) {
        val key = engine to (size > 100)
        val time = now()
        val prior = samples[key]?.takeIf { !it.failed && time - it.at < 180_000 }
        val average = if (prior == null) ms else (3 * prior.ms + ms) / 4
        samples[key] = Sample(average, (prior?.count ?: 0) + 1, !success, time)
    }

    @Synchronized fun localFirst(engine: String, size: Int, contextual: Boolean, economy: Boolean): Boolean {
        if (size > MAX_TOTAL_CHARS) return false
        if (economy) return true
        val time = now()
        fun recent(name: String) = samples[name to (size > 100)]?.takeIf {
            time - it.at < if (it.failed) 30_000 else 180_000
        }
        val local = recent(TranslationEngine.HYMT_LOCAL.key)
        val primary = recent(engine)
        if (local?.failed == true) return false
        if (primary?.failed == true) return true
        if (contextual || size > 300) return false
        // Require several observations and a clear lead to avoid switching on jitter.
        if (local != null && local.count >= 2 && primary != null && primary.count >= 2) {
            if (primary.ms * 4 < local.ms * 3) return false
            if (local.ms * 4 < primary.ms * 3) return true
        }
        return size <= 100
    }

    @Synchronized fun clear() = samples.clear()

    companion object { val shared = RouteHealth() }
}

/** Screen text only. Image calls are delegated to the original vision-capable chain. */
internal class SmartTranslator(
    private val normal: Translator,
    private val local: Translator,
    private val engine: String,
    private val economy: Boolean,
    private val contextual: Boolean,
    private val health: RouteHealth = RouteHealth.shared,
    private val connected: () -> Boolean
) : Translator by normal {
    override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
        suspend fun call(translator: Translator): Result<String> {
            currentCoroutineContext().ensureActive()
            val result = try {
                translator.translate(text, targetLang, sourceLang)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Result.failure(error)
            }
            currentCoroutineContext().ensureActive()
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            return if (result.getOrNull()?.isBlank() == true) Result.failure(IllegalStateException("译文为空")) else result
        }
        if (!connected()) return call(local)
        val firstLocal = health.localFirst(engine, text.length, contextual, economy)
        val first = call(if (firstLocal) local else normal)
        if (first.isSuccess) return first
        if (firstLocal && !connected()) return first
        if (!firstLocal && text.length > MAX_TOTAL_CHARS) return first
        val second = call(if (firstLocal) normal else local)
        return if (second.isSuccess || firstLocal) second else first
    }
}
