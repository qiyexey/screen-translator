package com.hunter.screentranslator.service

/** Local PCM only. Never repeat recognized speech or chain multiple empty clips. */
internal class CaptionContinuity(private val rate: Int) {
    private var tail = ByteArray(0)
    private var boundary = -1L

    fun input(pcm: ByteArray, end: Long): ByteArray {
        val start = end - pcm.size * 500L / rate
        val prefix = tail
        tail = ByteArray(0)
        return if (prefix.isNotEmpty() && start - boundary in -1L..120L) prefix + pcm else pcm
    }

    fun rememberEmpty(pcm: ByteArray, end: Long, pause: Long) {
        if (pause >= 160) return
        boundary = end
        tail = pcm.copyOfRange((pcm.size - rate * 2 * 640 / 1000).coerceAtLeast(0), pcm.size)
    }
}

/** Completed turns only, in speech order even if the network replies out of order. */
internal class CaptionHistory {
    private val turns = java.util.TreeMap<Long, Pair<String, String>>()
    private var session = ""

    fun previous(engine: String, start: Long): List<Pair<String, String>> {
        if (session != engine || engine.isEmpty()) {
            turns.clear()
            session = engine
        }
        return turns.filterKeys { start - it in 0L..8000L }.values.toList()
    }

    fun complete(engine: String, end: Long, raw: String, result: String?) {
        if (session != engine || engine.isEmpty() || result.isNullOrBlank() ||
            raw.length !in 1..160 || result.length > 240) return
        turns[end] = raw to result
        if (turns.size > 2) turns.pollFirstEntry()
    }
}
