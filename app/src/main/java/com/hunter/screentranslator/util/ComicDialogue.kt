package com.hunter.screentranslator.util

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep identifiers separate from dialogue. A repeated line can mean different things in two panels. */
internal object ComicDialogue {
    private const val MAX_LINES = 16
    private const val MAX_CHARS = 800
    private val marker = Regex("""[\[［【]\s*([0-9０-９]{1,3})\s*[\]］】]""")

    /** Allow a second speaker just below the first in a right-hand panel to precede
     * the answer on its left. Do not chain offsets down the whole page. */
    fun order(boxes: List<RegionText>, rightToLeft: Boolean): List<Int> {
        val remaining = boxes.indices.sortedBy { boxes[it].top }.toMutableList()
        val result = mutableListOf<Int>()
        while (remaining.isNotEmpty()) {
            val firstIndex = remaining.first()
            val first = boxes[firstIndex]
            val height = first.bottom - first.top
            val vertical = rightToLeft && height > first.right - first.left
            val row = remaining.takeWhile { i ->
                val other = boxes[i]
                val overlap = minOf(first.bottom, other.bottom) - other.top
                val shorter = minOf(height, other.bottom - other.top)
                i == firstIndex || if (vertical) overlap >= -height / 2 else overlap > shorter / 2
            }
            // Stacked lines sharing a column always read top down.
            val columns = mutableListOf<MutableList<Int>>()
            for (i in row) {
                val other = boxes[i]
                val column = columns.firstOrNull {
                    val anchor = boxes[it.first()]
                    val width = minOf(anchor.right - anchor.left, other.right - other.left)
                    minOf(anchor.right, other.right) - maxOf(anchor.left, other.left) > width / 2
                }
                if (column == null) columns.add(mutableListOf(i)) else column.add(i)
            }
            columns.sortedBy { c ->
                val box = boxes[c.first()]
                if (rightToLeft) -box.right else box.left
            }.forEach { result.addAll(it) }
            remaining.subList(0, row.size).clear()
        }
        return result
    }

    /** Nearest page first. Use only completed turns from consecutive pages of this book. */
    fun history(pages: List<List<Pair<String, String>>>): List<Pair<String, String>> {
        val recent = mutableListOf<Pair<String, String>>()
        var budget = 600
        for (page in pages.take(2)) {
            if (page.isEmpty()) break
            for (pair in page.asReversed().take(4)) {
                val (src, dst) = pair
                val size = src.length + dst.length
                if (src.isBlank() || dst.isBlank() || src == dst || size > minOf(240, budget)) continue
                recent.add(pair)
                budget -= size
            }
        }
        return recent.asReversed()
    }

    /** Never infer identity from the number of output lines alone. */
    fun decode(reply: String, count: Int): List<String>? {
        val parts = reply.trim().lines()
        if (parts.size != count) return null
        val slots = arrayOfNulls<String>(count)
        for (part in parts) {
            val line = part.trim()
            val tag = marker.matchAt(line, 0) ?: return null
            val slot = tag.groupValues[1].fold(0) { acc, c -> 10 * acc + c.digitToInt() } - 1
            val text = line.substring(tag.value.length).trim()
            if (slot !in slots.indices || slots[slot] != null || text.isBlank() ||
                marker.containsMatchIn(text) || text.none(Char::isLetterOrDigit)) return null
            slots[slot] = text
        }
        return slots.map { it ?: return null }
    }

    /** Send only untranslated dialogue. Never re-send a memory hit or an excluded line.
     * A malformed successful reply falls back to separate requests. Transport errors propagate. */
    suspend fun translate(
        lines: List<String>, fixed: List<String?>, separateReactions: Boolean = false,
        send: suspend (String) -> String
    ): List<String> {
        require(lines.size == fixed.size)
        val out = fixed.toMutableList()
        suspend fun request(text: String): String {
            currentCoroutineContext().ensureActive()
            val reply = send(text).trim()
            currentCoroutineContext().ensureActive()
            check(reply.isNotEmpty()) { "引擎返回了空译文" }
            return reply
        }
        val group = mutableListOf<Int>()
        var used = 0
        suspend fun flush() {
            if (group.isEmpty()) return
            val values = if (group.size > 1) {
                val page = group.mapIndexed { n, i -> "[${n + 1}] ${lines[i]}" }.joinToString("\n")
                decode(request(page), group.size)
            } else null
            for ((n, i) in group.withIndex()) out[i] = values?.get(n) ?: request(lines[i])
            group.clear()
            used = 0
        }
        for ((i, text) in lines.withIndex()) {
            if (out[i] != null) continue
            // A tiny reply following a shout can be a different speaker. On machine
            // translation services it may otherwise be rewritten to echo the shout.
            if (separateReactions && i > 0 && text.length in 1..4 && text.all { it in 'ぁ'..'ゖ' } &&
                lines[i - 1].takeLast(2).count { it in "!?！？" } == 2) {
                out[i] = request(text)
                continue
            }
            if (text.length + 6 > MAX_CHARS || '\n' in text || '\r' in text || marker.containsMatchIn(text)) {
                flush()
                out[i] = request(text)
                continue
            }
            if (group.size == MAX_LINES || used + text.length + 6 > MAX_CHARS) flush()
            group.add(i)
            used += text.length + 6
        }
        flush()
        return out.map { checkNotNull(it) }
    }
}
