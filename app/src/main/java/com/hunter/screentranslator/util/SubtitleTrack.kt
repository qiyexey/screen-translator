package com.hunter.screentranslator.util

import java.util.Locale

internal fun captionText(source: String, translated: String, bilingual: Boolean): String = when {
    translated.isBlank() -> "【原文】$source"
    bilingual && source != translated -> "$source\n$translated"
    else -> translated
}

internal class SubtitleTrack {
    private val cues = ArrayDeque<String>()
    private var end = 0L

    @Synchronized fun clear() {
        cues.clear()
        end = 0
    }

    @Synchronized fun add(start: Long, finish: Long, text: String) {
        if (text.isBlank()) return
        val from = maxOf(end, start)
        end = maxOf(from + 1, finish)
        if (cues.size >= 1000) cues.removeFirst()
        cues.addLast(stamp(from) + " --> " + stamp(end) + "\n" + text.trim().replace(Regex("\\R+"), "\n"))
    }

    @Synchronized fun export(): String = cues.mapIndexed { i, cue -> (i + 1).toString() + "\n" + cue }.joinToString("\n\n")

    private fun stamp(t: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
        t / 3600000, t / 60000 % 60, t / 1000 % 60, t % 1000)
}
