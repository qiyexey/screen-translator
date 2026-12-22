package com.hunter.screentranslator.util

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Only keep readable, visible rectangles. A small label wins over a containing text group. */
internal object ImmersivePage {
    private val address = Regex("""(?i)(?:https?://|www\.)\S+|\S+@\S+\.\S+""")

    /** Project the downscaled capture back onto the full-size overlay. */
    fun toScreen(box: RegionText, frameWidth: Int, frameHeight: Int, width: Int, height: Int): RegionText {
        require(frameWidth > 0 && frameHeight > 0 && width > 0 && height > 0)
        fun x(value: Int) = (value.toLong() * width / frameWidth).toInt()
        fun y(value: Int) = (value.toLong() * height / frameHeight).toInt()
        return RegionText(box.text, x(box.left), y(box.top), x(box.right), y(box.bottom))
    }

    fun select(
        nodes: List<RegionText>, width: Int, height: Int, target: String, skipSame: Boolean,
        area: ReadingArea? = null
    ): List<RegionText> {
        val kept = mutableListOf<RegionText>()
        val clipped = nodes.mapNotNull { n ->
            val text = n.text.trim().lines().joinToString(" ") { it.trim() }
            val l = maxOf(0, n.left)
            val t = maxOf(0, n.top)
            val r = minOf(width, n.right)
            val b = minOf(height, n.bottom)
            if (l >= r || t >= b || text.isEmpty() || text.length > 1600 ||
                b - t > height * 0.85 || b - t < (n.bottom - n.top) * 0.85 ||
                r - l < (n.right - n.left) * 0.85) null
            else RegionText(text, l, t, r, b)
        }
        // Reserve even untranslated labels so a translated parent cannot cover them.
        for (n in clipped.sortedBy { (it.bottom - it.top).toLong() * (it.right - it.left) }) {
            if (kept.none { it.left < n.right && it.right > n.left && it.top < n.bottom && it.bottom > n.top }) {
                kept.add(n)
            }
        }
        var remaining = 4800
        return kept.sortedWith(compareBy({ it.top }, { it.left })).filter {
            val s = it.text
            if (area?.allows(it, width, height) == false || s.length > remaining || !s.any(Char::isLetter) || address.matches(s) ||
                (skipSame && ScriptDetector.isAlreadyIn(s, target))) false
            else {
                remaining -= s.length
                true
            }
        }.take(64)
    }

    /** Entries are scoped to one foreground app session, including unchanged translations. */
    suspend fun translate(
        page: List<RegionText>, cache: MutableMap<String, String>,
        request: suspend (String) -> Result<String>,
        keyAt: (Int) -> String = { page[it].text },
        paint: (Int, String) -> Unit
    ) {
        val missing = linkedMapOf<String, MutableList<Int>>()
        fun show(index: Int, value: String) {
            if (value != page[index].text) paint(index, value)
        }
        for ((i, line) in page.withIndex()) {
            val hit = cache[keyAt(i)]
            if (hit != null) show(i, hit)
            else missing.getOrPut(line.text) { mutableListOf() }.add(i)
        }
        for (batch in missing.keys.chunked(16)) {
            coroutineContext.ensureActive()
            translateRegionLines(batch, request) { i, value ->
                coroutineContext.ensureActive()
                val key = batch[i]
                if (cache.size >= 256) cache.remove(cache.keys.first())
                missing.getValue(key).forEach {
                    cache[keyAt(it)] = value
                    show(it, value)
                }
            }
        }
    }
}
