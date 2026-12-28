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
        RouteHealth.shared.clear()
        val edit = store.edit()
        for (key in fields) edit.remove(key)
        edit.apply()
    }

    fun value(key: String) = store.getLong(key, 0)
}

internal fun networkAvailable(): Boolean {
    val cm = com.hunter.screentranslator.App.instance.getSystemService(android.net.ConnectivityManager::class.java)
    val network = cm?.activeNetwork ?: return false
    return cm.getNetworkCapabilities(network)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

internal class Metered(private val delegate: Translator, private val local: Boolean,
                       private val engine: String? = null) : Translator {
    private suspend fun measure(size: Int, image: Boolean, call: suspend () -> Result<String>): Result<String> {
        if (!local && Experience.routing == 2) {
            return Result.failure(IllegalStateException(com.hunter.screentranslator.App.instance.getString(
                com.hunter.screentranslator.R.string.v2_offline_block)))
        }
        // Check again immediately before a remote call, including a fallback after local failure.
        if (!local && !image && Experience.routing in 3..4 && !networkAvailable()) {
            return Result.failure(IllegalStateException("当前无网络连接，无法使用云端引擎"))
        }
        val started = System.nanoTime()
        val result = try { call() } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        currentCoroutineContext().ensureActive()
        if (result.exceptionOrNull() is CancellationException) throw result.exceptionOrNull()!!
        val elapsed = (System.nanoTime() - started) / 1_000_000
        if (!image && engine != null) RouteHealth.shared.record(engine, size, elapsed, !result.getOrNull().isNullOrBlank())
        Usage.record("calls" to 1L, "ms" to elapsed,
            "errors" to (if (result.isFailure) 1L else 0L), "chars" to size.toLong(),
            "cloud" to (if (local) 0L else size.toLong()), "images" to (if (image) 1L else 0L))
        return result
    }

    override suspend fun translate(text: String, targetLang: String, sourceLang: String) =
        measure(text.length, false) { delegate.translate(text, targetLang, sourceLang) }

    override suspend fun translateImage(imageBytes: ByteArray, mimeType: String, targetLang: String, hint: String?, sourceLang: String) =
        measure(0, true) { delegate.translateImage(imageBytes, mimeType, targetLang, hint, sourceLang) }
}

internal class Adaptive(private val normal: Translator, private val local: Translator,
                        private val localBackup: Boolean = false, private val connected: () -> Boolean) :
    Translator by normal {
    override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
        val online = connected()
        val primaryFirst = online && text.length > 100
        val result = (if (primaryFirst) normal else local).translate(text, targetLang, sourceLang)
        currentCoroutineContext().ensureActive()
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
        if (result.isSuccess || !online) return result
        if (primaryFirst) return if (localBackup) local.translate(text, targetLang, sourceLang) else result
        return if (connected()) normal.translate(text, targetLang, sourceLang) else result
    }
}
