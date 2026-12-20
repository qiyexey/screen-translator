package com.hunter.screentranslator.api

import com.hunter.screentranslator.util.Experience
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object Usage {
    private val store get() = Experience.store
    private val fields = listOf("calls", "chars", "errors", "ms", "hits", "images", "cloud")

    @Synchronized fun record(vararg values: Pair<String, Long>) {
        val edit = store.edit()
        for ((key, value) in values) edit.putLong(key, store.getLong(key, 0) + value)
        edit.apply()
    }

    @Synchronized fun reset() {
        val edit = store.edit()
        for (key in fields) edit.remove(key)
        edit.apply()
    }

    fun value(key: String) = store.getLong(key, 0)
}

internal class Metered(private val delegate: Translator, private val local: Boolean) : Translator {
    private suspend fun measure(size: Int, image: Boolean, call: suspend () -> Result<String>): Result<String> {
        if (!local && Experience.routing == 2) {
            return Result.failure(IllegalStateException(com.hunter.screentranslator.App.instance.getString(
                com.hunter.screentranslator.R.string.v2_offline_block)))
        }
        val started = System.nanoTime()
        val result = try { call() } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        currentCoroutineContext().ensureActive()
        if (result.exceptionOrNull() is CancellationException) throw result.exceptionOrNull()!!
        Usage.record("calls" to 1L, "ms" to (System.nanoTime() - started) / 1_000_000,
            "errors" to (if (result.isFailure) 1L else 0L), "chars" to size.toLong(),
            "cloud" to (if (local) 0L else size.toLong()), "images" to (if (image) 1L else 0L))
        return result
    }

    override suspend fun translate(text: String, targetLang: String, sourceLang: String) =
        measure(text.length, false) { delegate.translate(text, targetLang, sourceLang) }

    override suspend fun translateImage(imageBytes: ByteArray, mimeType: String, targetLang: String, hint: String?, sourceLang: String) =
        measure(0, true) { delegate.translateImage(imageBytes, mimeType, targetLang, hint, sourceLang) }
}

internal class Adaptive(private val normal: Translator, private val local: Translator, private val connected: () -> Boolean) :
    Translator by normal {
    override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
        val online = connected()
        if (online && text.length > 100) return normal.translate(text, targetLang, sourceLang)
        val result = local.translate(text, targetLang, sourceLang)
        currentCoroutineContext().ensureActive()
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
        return if (result.isFailure && online) normal.translate(text, targetLang, sourceLang) else result
    }
}
