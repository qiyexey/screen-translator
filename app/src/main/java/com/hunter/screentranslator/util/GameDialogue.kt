package com.hunter.screentranslator.util

/** 游戏对话按识别文本确认，背景动画和末尾的翻页光标不参与比较。 */
internal class GameDialogue {
    private var candidate = emptyList<String>()
    private var previous = emptyList<String>()
    private var blank = false
    private var since = 0L
    // Leave more time for typewriter text without a sentence ending.
    val confirmationDelay: Long get() {
        val tail = candidate.lastOrNull()?.trimEnd('」', '』', '”', '’', '"', ')', '）')?.lastOrNull()
        return if (tail != null && tail in "。！？!?.") 180L else 300L
    }

    /** Only call after comparing the full region, never a coarse scene fingerprint. */
    fun confirmUnchanged(): List<String>? {
        if (!waiting) return null
        val result = candidate
        reset()
        return result
    }
    val waiting get() = blank || candidate.isNotEmpty()

    fun reset() {
        candidate = emptyList()
        previous = emptyList()
        blank = false
        since = 0L
    }

    // null 表示下一帧再确认；空列表表示当前没有可翻译的台词。
    fun observe(raw: List<String>, now: Long, translated: List<String> = emptyList()): List<String>? {
        val lines = clean(raw)
        // A flash or fade can make one frame unreadable. Confirm before clearing the last page.
        if (lines.isEmpty() && translated.isNotEmpty() && !blank) {
            reset()
            blank = true
            return null
        }
        blank = false
        // In A/B/A oscillation prefer the intact reading if only a damaged glyph differs.
        if (lines.isNotEmpty() && lines == previous && lines.size == candidate.size) {
            val different = lines.indices.singleOrNull { lines[it] != candidate[it] }
            if (different != null && GameOcrQuality.choose(lines[different], candidate[different]) == candidate[different]) {
                val intact = candidate
                reset()
                return intact
            }
        }
        if (lines.isEmpty() || lines == translated || lines == candidate ||
            (lines == previous && minorVariation(lines, candidate))) {
            reset()
            return lines
        }
        // OCR 个别字不断抖动时允许等长结果通过。仍在增长的打字机文本继续等。
        if (!minorVariation(lines, candidate)) since = now
        else if (now - since >= 1600L) {
            reset()
            return lines
        }
        previous = candidate
        candidate = lines
        return null
    }

    private fun minorVariation(a: List<String>, b: List<String>): Boolean {
        if (a.size != b.size) return false
        var changes = 0
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x == y) continue
            if (x.length != y.length || x.length < 4) return false
            for (j in x.indices) {
                if (x[j] == y[j]) continue
                if (!x[j].isLetter() || !y[j].isLetter() || ++changes > 1) return false
            }
        }
        return changes == 1
    }

    data class Row(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val height get() = bottom - top
        val width get() = right - left
        val center get() = (top + bottom) / 2

        fun duplicates(other: Row): Boolean {
            if (text != other.text) return false
            val dx = minOf(right, other.right) - maxOf(left, other.left)
            val dy = minOf(bottom, other.bottom) - maxOf(top, other.top)
            return dx * 5 >= maxOf(width, other.width) * 4 && dy * 5 >= maxOf(height, other.height) * 4
        }
    }

    companion object {
        // A block can contain several lines, so ML Kit block order is not always reading order.
        // Preserve vertical writing and separate options, even when their labels are identical.
        fun ordered(rows: List<Row>): List<String> {
            if (rows.size < 2 || rows.any { it.height > it.width * 2 || it.width <= 0 || it.height <= 0 })
                return rows.map { it.text }
            val sorted = rows.sortedBy { it.center }
            val result = mutableListOf<String>()
            var start = 0
            while (start < sorted.size) {
                val first = sorted[start]
                var end = start + 1
                while (end < sorted.size &&
                    (sorted[end].center - first.center) * 2 <= minOf(first.height, sorted[end].height)) end++
                val band = sorted.subList(start, end).sortedBy { it.left }
                for ((i, row) in band.withIndex()) {
                    if ((0 until i).none { row.duplicates(band[it]) }) result.add(row.text)
                }
                start = end
            }
            return result
        }

        private val gaps = Regex("""(?<=[一-鿿ぁ-ヿ])[\s　]+(?=[一-鿿ぁ-ヿ])""")
        fun clean(raw: List<String>): List<String> = raw.mapNotNull { row ->
            val line = row.trim().trimEnd('▼', '▽', '▶', '▾', '▸', '►').trimEnd()
            if (line.none(Char::isLetter)) return@mapNotNull null
            // Width folding is for HUD detection only. Preserve the spelling of names and items.
            val hud = if (line.any { it in '！'..'～' }) line.map {
                if (it in '！'..'～') it - 0xfee0 else it
            }.joinToString("") else line
            if (stat.matches(hud.replace('　', ' '))) null else gaps.replace(line, "")
        }

        private val stat = Regex("""(?:HP|MP|SP|EXP|LV|FPS|GOLD|金币|血量|等级)\s*[.:：]?\s*\d[\d,. /%]*""", RegexOption.IGNORE_CASE)
    }
}
