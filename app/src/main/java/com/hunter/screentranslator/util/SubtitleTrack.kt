package com.hunter.screentranslator.util

import java.util.Locale

internal fun captionText(source: String, translated: String, bilingual: Boolean): String = when {
    translated.isBlank() -> "【原文】$source"
    bilingual && source != translated -> "$source\n$translated"
    else -> translated
}

internal class SubtitleTrack {
    internal class Cue(val interval: String, var text: String)
    private val cues = ArrayDeque<Cue>()
    private var end = 0L

    @Synchronized fun clear() {
        cues.clear()
        end = 0
    }

    /** Reserve in audio order. A completion can only edit its own cue, never reinsert a cleared cue. */
    @Synchronized fun add(start: Long, finish: Long, text: String): Cue? {
        if (text.isBlank()) return null
        val from = maxOf(end, start)
        end = maxOf(from + 1, finish)
        if (cues.size >= 1000) cues.removeFirst()
        return Cue(stamp(from) + " --> " + stamp(end), text).also { cues.addLast(it) }
    }

    @Synchronized fun complete(cue: Cue, text: String) {
        if (text.isNotBlank()) cue.text = text
    }

    @Synchronized fun export(): String = cues.mapIndexed { i, cue ->
        (i + 1).toString() + "\n" + cue.interval + "\n" + cue.text.trim().replace(Regex("\\R+"), "\n")
    }.joinToString("\n\n")

    private fun stamp(t: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
        t / 3600000, t / 60000 % 60, t / 1000 % 60, t % 1000)
}
