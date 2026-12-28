package com.hunter.screentranslator.util

import kotlin.math.abs
import kotlin.math.roundToInt

internal object ComicProof {
    fun balloon(old: String, reads: List<String>, cells: Int): String {
        fun clean(text: String) = text.filterNot(Char::isWhitespace).trim('·', ':', ';', '、', ',')
            .replace("…:", "…").replace("…·", "…").replace("..", "…")
        val upright = clean(old)
        val valid = reads.map(::clean).filter { it.any(Char::isLetter) && it.none { c -> c in "|~*�^" } }
        if (valid.isEmpty()) return upright
        val original = upright.core()
        val options = valid + listOfNotNull(upright.takeIf { it.any(Char::isLetter) })
        val cores = options.map { it.core() }
        val chosen = options.maxBy { text ->
            val core = text.core()
            val votes = cores.count { it == core }
            val bad = text.count { it in "【】()“‘" || it in 'a'..'z' && it !in upright }
            val gap = abs(text.length - cells).coerceAtMost(4)
            val completeness = if (core.length >= cells - 1) 2 else 0
            val punctuation = text.count { it in "?!…" }.coerceAtMost(2)
            val reliable = if (text == upright && original.length >= cells - 1 && bad == 0) 2 else 0
            votes * 3 - bad * 5 - gap + completeness + punctuation + reliable
        }
        // A question mark in vertical text can be split into a 2 and a full stop.
        // Keep all other numbers from the original unless the line was truncated.
        val question = upright.endsWith("2.") && original.count(Char::isDigit) == 1 &&
            valid.count { it.endsWith('?') && it.core() == chosen.core() } >= 3
        if (original.any(Char::isDigit) && original.filter(Char::isDigit) != chosen.filter(Char::isDigit) &&
            upright.none { it in "¦|" } && original.length >= cells - 1 && !question) return upright

        val body = chosen.core()
        val variants = cores.filter { s ->
            s.length == body.length && s.indices.count { s[it] != body[it] } <= maxOf(1, body.length / 4)
        }
        val small = "ぁぃぅぇぉっゃゅょァィゥェォッャュョ"
        val large = "あいうえおつやゆよアイウエオツヤユヨ"
        var pos = 0
        return buildString {
            for (ch in chosen) {
                if (!ch.isLetterOrDigit()) { append(ch); continue }
                val k = large.indexOf(ch)
                val prev = body.getOrNull(pos - 1)
                val next = body.getOrNull(pos + 1)
                // Only use aligned readings. Never manufacture a name or a kanji.
                val replacement = when {
                    k >= 0 && variants.any { it[pos] == small[k] } &&
                        (ch !in "やゆよ" || next != null || variants.count { it[pos] == small[k] } * 2 > variants.size) -> small[k]
                    ch == 'ー' && prev != null && prev in 'ぁ'..'ゖ' && next != null && next in '一'..'鿿' -> '一'
                    ch == 'き' && next == 'ん' && prev != null && prev in '一'..'鿿' &&
                        variants.any { it.startsWith("さん", pos) } -> 'さ'
                    ch in '一'..'鿿' -> {
                        val alternatives = variants.dropLast(if (variants.last() == original) 1 else 0)
                        val vote = alternatives.groupingBy { it[pos] }.eachCount().maxByOrNull { it.value }
                        if (vote != null && vote.key in '一'..'鿿' && vote.value >= 2 &&
                            vote.value * 2 > alternatives.size) vote.key else ch
                    }
                    else -> ch
                }
                append(replacement)
                pos++
            }
        }
    }
    /** On a clearly Japanese page, a kanji-only name or caption is not necessarily Chinese. */
    fun pageSource(lines: List<String>, source: String, target: String): String {
        if (source != "auto" || target != "zh" || lines.size < 2) return source
        val kana = lines.count { s -> s.count { it in 'ぁ'..'ヺ' } >= 2 }
        return if (kana >= 2 && kana * 2 >= lines.size) "ja" else source
    }

    /** Search for a regular type pitch with empty seams. Keep two half-width digits in one cell. */
    fun cuts(ink: IntArray, pitch: Int): List<Int>? {
        val first = ink.indexOfFirst { it > 0 }
        var end = ink.indexOfLast { it > 0 } + 1
        if (first < 0 || pitch < 6 || end - first < pitch * 1.4) return null
        // A clipped ellipsis can obscure the last character boundary. Extrapolate its rhythm.
        var dots = 0
        var tail = end
        while (tail > first) {
            var i = tail
            while (i > first && ink[i - 1] in 1..pitch / 5) i--
            if (tail - i !in 1..pitch / 5 || i == first || ink[i - 1] != 0) break
            dots++
            while (i > first && ink[i - 1] == 0) i--
            tail = i
        }
        if (dots >= 3) end = tail + (dots + 1) / 3 * pitch
        var best: List<Int>? = null
        var bestCost = 2.15f
        for (n in 2..20) {
            val step = (end - first + pitch * .13f) / n
            if (step !in pitch * .73f..pitch * 1.45f) continue
            var error = 0f
            val cuts = mutableListOf(0)
            for (i in 1 until n) {
                val center = (first + step * i - pitch * .065f).roundToInt()
                val radius = maxOf(1, (step * .15f).roundToInt())
                fun cost(y: Int) = (ink[y - 1] + ink[y]) + .2f * (ink[y - 2] + ink[y + 1]) +
                    abs(y - center) * 1.8f / radius
                val cut = (maxOf(2, center - radius)..minOf(ink.size - 2, center + radius)).minByOrNull { cost(it) }
                    ?: break
                cuts.add(cut)
                error += cost(cut)
            }
            val score = error / (n - 1) + 3 * abs(step / pitch - 1.04f)
            if (score < bestCost && cuts.size == n && cuts.last() < ink.size - 1) {
                bestCost = score
                cuts.add(ink.size)
                best = cuts
            }
        }
        return best
    }

    private fun String.core() = filter(Char::isLetterOrDigit)

    /** Only change a line when independent scales agree and the result still fits its ink. */
    fun choose(original: String, reads: List<String>, cells: Int): String {
        val old = original.filterNot(Char::isWhitespace)
        val votes = reads.map { text ->
            var cleaned = if (text.count { it == '·' } >= 2) text.replace("·", "") else text
            if (cleaned.endsWith("()")) cleaned = cleaned.dropLast(2)
            if (cleaned.endsWith(")") && '(' !in cleaned) cleaned = cleaned.dropLast(1)
            if (cells > 1 && ':' !in original && cleaned.lastOrNull() in listOf(':',';','…')) {
                cleaned = cleaned.trimEnd(':',';','…') + "……"
            }
            cleaned
        }
            .filter { it.isNotBlank() && it.none { c -> c in "|¦�" } }
        val candidate = votes.groupingBy { it }.eachCount().entries.firstOrNull { it.value >= 2 }?.key
            ?: return original
        val a = old.core()
        val b = candidate.core()
        if (b.isEmpty() || b == a || candidate.any { it in 'a'..'z' || it in 'A'..'Z' }) return original
        // A small kana or a similarly shaped kanji in a name is ambiguous even at high scale.
        if (a.length == b.length && a.indices.any { a[it] != b[it] && (
                a[it] in "ゃゅょっャュョッ" || a[it] in "二ニ" && b[it] in "二ニ") }) return original
        if (cells == 1 && (votes.size < 3 || votes.any { it != candidate } || a.length != b.length)) return original
        if (a.isEmpty()) return if (cells > 1 && b.length in cells - 2..cells + 1 &&
            b.any { it in '一'..'鿿' } && candidate.none { it in "?!、" }) candidate else original
        if (abs(a.length - b.length) > 1 || cells > 1 && b.length > cells + 1) return original
        val before = a.filter(Char::isDigit)
        val after = b.filter(Char::isDigit)
        if (before != after && (cells < 2 || after.length <= before.length ||
                a.filterNot(Char::isDigit) != b.filterNot(Char::isDigit))) return original
        if (b.length < a.length && (cells == 1 || b.length < cells) && a.last() != 'ー' &&
            reads.none { it.endsWith(")") }) return original
        val edits = IntArray(b.length + 1) { it }
        for ((i, ch) in a.withIndex()) {
            var previous = edits[0]
            edits[0] = i + 1
            for (j in b.indices) {
                val next = edits[j + 1]
                edits[j + 1] = minOf(next + 1, edits[j] + 1, previous + if (ch == b[j]) 0 else 1)
                previous = next
            }
        }
        if (edits.last() > minOf(3, (a.length + 1) / 2)) return original
        if (candidate.any { it in ":：" } && old.none { it in ":：" }) return original
        return candidate
    }
}
