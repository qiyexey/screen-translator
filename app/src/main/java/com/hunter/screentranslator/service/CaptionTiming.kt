package com.hunter.screentranslator.service

import com.hunter.screentranslator.api.GameRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/** The collector is the only producer. Don't spawn a waiting job for each phrase. */
internal suspend fun <T> Flow<T>.translateCaptions(
    translate: suspend (T, Boolean) -> Unit
) = coroutineScope {
    val slots = Semaphore(2)
    val primaryBusy = AtomicBoolean()
    collect { line ->
        slots.acquire()
        val secondary = !primaryBusy.compareAndSet(false, true)
        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                translate(line, secondary)
            } finally {
                if (!secondary) primaryBusy.set(false)
                slots.release()
            }
        }
    }
}

/** Serial access from the UI dispatcher. Audio end identifies a phrase, not network completion time. */
internal class CaptionTiming {
    private var latest = -1L
    private var previewed = -1L
    private var completed = -1L
    private val pending = mutableSetOf<Long>()
    private var lastTranslation = -10000L
    private var responseMs = 0L

    fun received(end: Long) {
        latest = maxOf(latest, end)
        pending.add(end)
    }

    fun response(elapsed: Long) {
        val sample = elapsed.coerceIn(0, 5000)
        responseMs = if (responseMs == 0L) sample else (responseMs * 3 + sample) / 4
    }

    fun previewDelay(now: Long, secondary: Boolean): Long {
        // Avoid flashing the source for a few frames just before a predictable response.
        val base = when (responseMs) {
            0L -> 260L
            in 1..450 -> (responseMs + 80).coerceIn(260, 480)
            else -> 200L
        }
        return maxOf(if (secondary) 900L else base, lastTranslation + 1100L - now)
    }

    fun previewWait(end: Long, age: Long): Long {
        val earlier = pending.filter { it < end && it > completed }.maxOrNull() ?: return 0
        return (2301 - age - (end - earlier)).coerceAtLeast(0)
    }

    fun preview(end: Long, age: Long, now: Long): Boolean {
        if (end != latest || end <= maxOf(previewed, completed) || age > 2000 ||
            now - lastTranslation < 1100 || previewWait(end, age) > 0) return false
        previewed = end
        return true
    }

    fun hold(now: Long, age: Long): Long =
        (lastTranslation + 700 - now).coerceIn(0, (2000 - age).coerceAtLeast(0))

    fun discard(end: Long) { pending.remove(end) }

    fun eligible(end: Long, age: Long) =
        end > completed && age <= (if (end < latest) 2300 else 5000)

    fun duration(end: Long, length: Long, age: Long, now: Long): Long {
        discard(end)
        // Keep late translations in SRT. Don't replay a backlog over the next speaker.
        if (!eligible(end, age)) return 0
        completed = end
        lastTranslation = now
        val lifetime = (length + 1650).coerceIn(2800L, 5500L)
        return (lifetime - age.coerceAtLeast(0)).coerceAtLeast(1100L)
    }
}

/** UI dispatcher only. Keep short exchanges in speech order without blocking HTTP slots. */
internal class CaptionDisplay(private val scope: CoroutineScope, private val timing: CaptionTiming) {
    private class Cue(val end: Long, val length: Long, val age: () -> Long,
                      val now: () -> Long, val show: (Long) -> Unit)
    private val ready = java.util.TreeMap<Long, Cue>()
    private var draining = false
    val waiting get() = ready.isNotEmpty()

    fun submit(end: Long, length: Long, age: () -> Long, now: () -> Long, show: (Long) -> Unit) {
        timing.discard(end)
        if (ready.containsKey(end) || !timing.eligible(end, age())) return
        ready[end] = Cue(end, length, age, now, show)
        if (ready.size > 4) ready.pollFirstEntry()
        if (draining) return
        draining = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                while (true) {
                    val first = ready.firstEntry()?.value ?: break
                    val elapsed = first.age()
                    val grace = timing.previewWait(first.end, elapsed).coerceAtMost(180L)
                    val hold = timing.hold(first.now(), elapsed)
                    delay(maxOf(grace, if (ready.size > 1) hold.coerceAtMost(450L) else hold))
                    ensureActive()
                    // An earlier response may have arrived during the hold.
                    val cue = ready.pollFirstEntry()?.value ?: break
                    val duration = timing.duration(cue.end, cue.length, cue.age(), cue.now())
                    if (duration > 0) cue.show(duration)
                }
            } finally {
                ready.clear()
                draining = false
            }
        }
    }
}

/** Cancel only this phrase's blocking HTTP call when the subtitle session stops or times out. */
internal suspend fun <T> captionRequest(
    secondary: Boolean, timeoutMs: Long, block: suspend () -> T
): T? = withTimeoutOrNull(timeoutMs) {
    val request = GameRequest(secondaryCaption = secondary)
    val finished = AtomicBoolean()
    val guard = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { if (!finished.get()) request.cancel() }
    }
    try {
        withContext(Dispatchers.IO + request.context()) {
            try {
                block()
            } catch (e: Exception) {
                // Cancelling a synchronous HTTP request may surface as "Socket closed".
                ensureActive()
                throw e
            }
        }
    } finally {
        finished.set(true)
        guard.cancel()
    }
}
