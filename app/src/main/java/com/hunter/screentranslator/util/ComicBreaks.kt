package com.hunter.screentranslator.util

/** Fixed-cell dialogue only. Shaped scripts, combining sequences and emoji use Android layout. */
internal object ComicBreaks {
    private const val opening = "「『（【《〈“‘"
    private const val closing = "」』）】》〉”’，。！？：；、〜～"
    private const val paired = "…—"
    private const val smallKana = "っッゃゅょャュョぁぃぅぇぉァィゥェォー"
    private val cjkGap = Regex("(?<=[一-鿿ぁ-ヺ])\\s+(?=[一-鿿ぁ-ヺ])")
    private val punctuationGap = Regex("(?<=[，。！？、…：；!?])\\s+(?=[一-鿿ぁ-ヺ])")
    private val prolonged = Regex("(?<=[一-鿿])ー+(?=[!！?？。，…]|$)")
    private val dots = Regex("[.。]{2,}")
    private val breaks = Regex("[\\r\\n]+")

    fun clean(text: String): String {
        val prose = text.trim().replace(breaks, " ")
        return if (prose.any { it in '一'..'鿿' || it in 'ぁ'..'ヺ' })
            prose.replace(cjkGap, "").replace(punctuationGap, "").replace(dots, "……") else prose
    }

    fun chinese(text: String): String = clean(text).replace(prolonged, "—")

    fun supported(text: String) = text.length in 1..96 && text.all {
        it in '一'..'鿿' || it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' || it in "々ー" ||
            it in opening || it in closing || it in paired
    }

    // Short acronyms, paired punctuation and two-digit numbers can share an upright cell.
    fun verticalTokens(text: String): List<String>? {
        if (text.length !in 1..96) return null
        val tokens = mutableListOf<String>()
        var i = 0
        val normalized = text.replace('!', '！').replace('?', '？')
            .replace(',', '，').replace('.', '。').replace(':', '：').replace(';', '；')
            .replace('(', '（').replace(')', '）')
        while (i < normalized.length) {
            val ch = normalized[i]
            if (ch in '0'..'9' || ch in 'A'..'Z') {
                val range = if (ch in '0'..'9') '0'..'9' else 'A'..'Z'
                val start = i++
                while (i < normalized.length && normalized[i] in range) i++
                if (i - start > 2) return null
                tokens.add(normalized.substring(start, i))
            } else if (ch in "！？" && i + 1 < normalized.length && normalized[i + 1] in "！？") {
                tokens.add(normalized.substring(i, i + 2))
                i += 2
            } else {
                if (!supported(ch.toString())) return null
                tokens.add(ch.toString())
                i++
            }
        }
        return tokens.takeIf { text.any { it in '一'..'鿿' || it in 'ぁ'..'ヺ' } }
    }

    // The wrapping engine needs one character per cell, including a closing punctuation class.
    fun cellText(tokens: List<String>): String = tokens.joinToString("") {
        if (it.length == 1 || it.first() in "！？") it.take(1) else "0"
    }

    /** A slightly smaller size is preferable to tearing a word apart or stranding one glyph. */
    fun breakPenalty(parts: List<String>, wordEnds: BooleanArray): Float {
        if (parts.size == 1) return 0f
        var at = 0
        var cost = if (parts.any { it.length == 1 }) .24f else 0f
        for (part in parts.dropLast(1)) {
            at += part.length
            cost += when {
                part.last() in closing || part.last() in paired -> 0f
                wordEnds[at] -> .09f
                else -> .26f
            }
        }
        return (cost / (parts.size - 1)).coerceAtMost(.32f)
    }

    /** Balance short lines without separating quotes, punctuation or paired ellipses.
     * A dictionary word boundary is preferred, but a narrow balloon can still split a word. */
    fun wrap(text: String, capacity: Int, wordEnds: BooleanArray): List<String>? {
        if (text.length <= capacity) return listOf(text)
        val costs = IntArray(text.length + 1) { Int.MAX_VALUE }
        val prev = IntArray(costs.size)
        costs[0] = 0
        for (end in 1..text.length) {
            val last = text[end - 1]
            val next = text.getOrNull(end)
            if (next != null && (last in opening || next in closing || next in smallKana ||
                    next in paired)) continue
            for (start in maxOf(0, end - capacity) until end) {
                if (costs[start] == Int.MAX_VALUE) continue
                val slack = capacity - (end - start)
                val penalty = when {
                    next == null || last in closing || last in paired -> 0
                    end + 1 < text.length && text[end + 1] in "，、。！？" -> 16
                    wordEnds[end] -> 3
                    else -> 13
                }
                val cost = costs[start] + slack * slack + penalty + 4 + if (end - start == 1) 20 else 0
                if (cost < costs[end]) {
                    costs[end] = cost
                    prev[end] = start
                }
            }
        }
        if (costs.last() == Int.MAX_VALUE) return null
        val result = mutableListOf<String>()
        var end = text.length
        while (end > 0) {
            result.add(text.substring(prev[end], end))
            end = prev[end]
        }
        return result.asReversed()
    }
}
