package com.hunter.screentranslator.util

import com.hunter.screentranslator.api.GameRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Main-thread confined. Only the latest confirmed page can reach the overlay or TTS. */
internal class GameTranslationQueue(
    private val scope: CoroutineScope,
    private val gate: Mutex,
    private val translate: suspend (String) -> Result<String>,
    private val deliver: (String, Result<String>) -> Unit
) {
    private var request: GameRequest? = null
    private var job: Job? = null
    private var held = false
    private var completed: Result<String>? = null
    var current = emptyList<String>()
        private set

    // A new frame needs OCR. Keep an in-flight answer until we know if only the background moved.
    fun hold() { held = true }

    fun submit(lines: List<String>) {
        held = false
        if (current == lines) {
            completed?.let {
                completed = null
                deliver(lines.joinToString("\n"), it)
            }
            return
        }
        clear()
        current = lines
        if (lines.isEmpty()) return
        val text = lines.joinToString("\n")
        val page = GameRequest()
        request = page
        job = scope.launch(page.context(), start = CoroutineStart.LAZY) {
            // Even if a blocking engine ignores cancellation, don't build up parallel requests.
            val answer = try {
                gate.withLock {
                    ensureActive()
                    translate(text)
                }
            } catch (e: Exception) {
                ensureActive()
                Result.failure(e)
            }
            ensureActive()
            request = null
            job = null
            if (held) completed = answer else deliver(text, answer)
        }
        job?.start()
    }

    fun clear() {
        job?.cancel()
        job = null
        request?.cancel()
        request = null
        completed = null
        held = false
        current = emptyList()
    }
}
