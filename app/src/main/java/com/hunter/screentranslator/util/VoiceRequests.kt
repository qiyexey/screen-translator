package com.hunter.screentranslator.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Main-thread owner of the single visible utterance, including its debounce. */
internal class VoiceRequests(
    private val scope: CoroutineScope,
    private val translate: suspend (String) -> Result<String>,
    private val publish: (Result<String>, Boolean) -> Unit,
    private val pending: () -> Unit = {},
    private val partialDelay: Long = 1200L
) {
    private var request: Job? = null
    private var partial: String? = null

    fun cancel(): Boolean {
        val active = request?.isActive == true
        request?.cancel()
        request = null
        partial = null
        return active
    }

    fun cancelPartial(): Boolean {
        if (partial == null) return false
        cancel()
        return true
    }

    fun submit(text: String, final: Boolean) {
        if (!final && partial == text) return
        cancel()
        if (!final) partial = text
        pending()
        request = scope.launch {
            if (!final) delay(partialDelay)
            val result = try {
                translate(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            // A non-cooperative engine may have returned after cancellation.
            ensureActive()
            publish(result, final)
        }
    }
}
