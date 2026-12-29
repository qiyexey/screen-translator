package com.hunter.screentranslator.util

/** Separate whole sentences only. Never tear product names or a bilingual phrase apart. */
internal class MixedReading private constructor(private val parts: List<String>, private val foreign: List<Int>) {
    companion object {
        private val boundary = Regex("""(?<=[。！？!?])|(?<=\.)\s+(?=[\p{L}])""")
        private val latin = Regex("""[a-zA-Z]{2,}""")
        fun split(text: String, target: String): MixedReading? {
            if (target !in setOf("zh", "ja", "ko", "ru", "th", "ar") || text.length !in 8..1600) return null
            val parts = ArrayList<String>()
            var start = 0
            for (split in boundary.findAll(text)) {
                val end = split.range.first
                if (end > start) parts.add(text.substring(start, end))
                start = end
                if (parts.size > 16) return null
            }
            if (start < text.length) parts.add(text.substring(start))
            if (parts.size < 2) return null
            val foreign = mutableListOf<Int>()
            var local = false
            for ((i, part) in parts.withIndex()) {
                if (part.count(Char::isLetter) < 2) continue
                if (ScriptDetector.isAlreadyIn(part, target)) local = true
                else if (latin.findAll(part).take(2).count() >= 2 ||
                    part.count { it.isLetter() && it.code > 127 } >= 2) foreign.add(i)
                else return null
            }
            return if (local && foreign.isNotEmpty()) MixedReading(parts, foreign) else null
        }
    }

    suspend fun translate(ask: suspend (String) -> Result<String>): String? {
        val result = parts.toMutableList()
        val values = translateRegionLines(foreign.map { parts[it].trim() }, ask) { _, _ -> }
        for ((index, i) in foreign.withIndex()) {
            val value = values[index] ?: return null
            result[i] = parts[i].takeWhile(Char::isWhitespace) + value + parts[i].takeLastWhile(Char::isWhitespace)
        }
        return result.joinToString("")
    }
}
