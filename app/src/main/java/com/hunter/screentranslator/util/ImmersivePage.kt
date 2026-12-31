package com.hunter.screentranslator.util

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Only keep readable, visible rectangles. A small label wins over a containing text group. */
internal object ImmersivePage {
    // WebView exposes alt text (sometimes just an asset ID) as node.text,
    // with the full artwork bounds. Only OCR can locate lettering inside it.
    fun isImageNode(className: CharSequence?): Boolean = when (className?.toString()?.substringAfterLast('.')) {
        "Image", "ImageView", "ImageButton" -> true
        else -> false
    }

    /** Narrow a wide accessible text wrapper around edge icons, never crop a middle illustration. */
    fun avoidIcons(row: RegionText, images: List<RegionText>): RegionText {
        val w = row.right - row.left
        val h = row.bottom - row.top
        if (h <= 0 || w < 3 * h) return row
        var left = row.left
        var right = row.right
        for (icon in images) {
            val size = icon.right - icon.left
            val height = icon.bottom - icon.top
            if (size !in 1..w / 5 || height !in size / 2..size * 2 ||
                minOf(row.bottom, icon.bottom) - maxOf(row.top, icon.top) < h * .55) continue
            if (icon.left in row.left..(row.left + h / 2)) left = maxOf(left, icon.right + 2)
            if (icon.right in (row.right - h / 2)..row.right) right = minOf(right, icon.left - 2)
        }
        return if (right - left >= w * .6) row.copy(left = left, right = right) else row
    }

    fun coversArtwork(row: RegionText, images: List<RegionText>): Boolean = images.any { image ->
        val w = minOf(row.right, image.right) - maxOf(row.left, image.left)
        val h = minOf(row.bottom, image.bottom) - maxOf(row.top, image.top)
        // Reject a wrapper duplicating the picture, but allow real text on top of it.
        w > 0 && h > 0 && w.toLong() * h >=
            (image.right - image.left).toLong() * (image.bottom - image.top) * 0.8 &&
            w.toLong() * h >= (row.right - row.left).toLong() * (row.bottom - row.top) * 0.7
    }

    private val address = Regex("""(?i)(?:https?://|www\.)\S+|\S+@\S+\.\S+""")

    // Browser accessibility trees can expose either a complete paragraph with nested
    // links or a run of text/link/text fragments whose boxes share the wrapping line.
    // Resolve only within one subtree, before the small-label and script filters.
    fun paragraph(parent: RegionText?, children: List<RegionText>, width: Int, height: Int): RegionText? {
        if (children.isEmpty() || children.size > 24) return null
        fun visible(r: RegionText) = r.left >= 0 && r.top >= 0 && r.right <= width && r.bottom <= height &&
            r.right > r.left && r.bottom > r.top && r.bottom - r.top <= height * 0.85
        fun prose(r: RegionText) = visible(r) && r.right - r.left >= width * 0.55 &&
            r.text.length in 32..1600 && r.text.count(Char::isLetter) >= 16
        if (children.any { !visible(it) || address.matches(it.text.trim()) }) return null
        if (parent != null) {
            if (!prose(parent) || children.none { it.bottom - it.top <= (parent.bottom - parent.top) / 2 }) return null
            var offset = 0
            for (part in children) {
                if (part.left < parent.left || part.top < parent.top || part.right > parent.right ||
                    part.bottom > parent.bottom) return null
                val value = part.text.trim()
                val start = parent.text.indexOf(value, offset)
                if (start < 0) return null
                offset = start + value.length
            }
            return parent
        }
        if (children.size < 2 || children.sumOf { it.text.length.toLong() } > 1600) return null
        val line = children.minOf { it.bottom - it.top }
        if (children.none { it.bottom - it.top >= line * 2 }) return null
        var sharedLine = false
        for ((a, b) in children.zipWithNext()) {
            val overlap = a.bottom - b.top
            if (b.top < a.top - line / 3 || b.bottom < a.bottom - line / 3 ||
                overlap !in -line / 2..line * 3 / 2) return null
            if (overlap > line / 2 && a.right > b.left && b.right > a.left) sharedLine = true
        }
        if (!sharedLine) return null
        val text = buildString {
            for (part in children) {
                val s = part.text.trim()
                if (isNotEmpty() && s.isNotEmpty() && last().code < 128 && s.first().code < 128 &&
                    last().isLetterOrDigit() && s.first().isLetterOrDigit()) append(' ')
                append(s)
            }
        }
        return RegionText(text, children.minOf { it.left }, children.minOf { it.top },
            children.maxOf { it.right }, children.maxOf { it.bottom }).takeIf(::prose)
    }

    // One web container may include multiple paragraphs, zero-width line breaks
    // and a separate photo link. Only consecutive fragments sharing a line belong
    // together. Leave standalone labels intact for the normal visibility filters.
    fun paragraphRuns(
        children: List<RegionText>, width: Int, height: Int,
        protected: (RegionText) -> Boolean, allowed: (RegionText) -> Boolean
    ): List<RegionText>? {
        val result = mutableListOf<RegionText>()
        var start = 0
        var changed = false
        fun flush(end: Int) {
            if (start >= end) return
            val run = children.subList(start, end)
            val merged = if (run.size >= 2) paragraph(null, run, width, height) else null
            if (merged != null && allowed(merged)) {
                result.add(merged)
                changed = true
            } else result.addAll(run)
        }
        for ((i, item) in children.withIndex()) {
            if (item.right <= item.left || item.bottom <= item.top || protected(item)) {
                flush(i)
                result.add(item)
                start = i + 1
            } else if (i > start && item.top >= children[i - 1].bottom) {
                flush(i)
                start = i
            }
        }
        flush(children.size)
        return result.takeIf { changed }
    }

    /** Project the downscaled capture back onto the full-size overlay. */
    fun toScreen(box: RegionText, frameWidth: Int, frameHeight: Int, width: Int, height: Int): RegionText {
        require(frameWidth > 0 && frameHeight > 0 && width > 0 && height > 0)
        fun x(value: Int) = (value.toLong() * width / frameWidth).toInt()
        fun y(value: Int) = (value.toLong() * height / frameHeight).toInt()
        return RegionText(box.text, x(box.left), y(box.top), x(box.right), y(box.bottom))
    }

    fun select(
        nodes: List<RegionText>, width: Int, height: Int, target: String, skipSame: Boolean,
        area: ReadingArea? = null, japaneseOcr: Boolean = false, mixed: Boolean = false,
        sources: MutableMap<RegionText, RegionText>? = null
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
            else RegionText(text, l, t, r, b).also { label ->
                // Normalizing line breaks and clipping must not detach a visible label
                // from its accessibility node. Repeated text can have different bounds.
                sources?.putIfAbsent(label, n)
            }
        }
        // Reserve even untranslated labels so a translated parent cannot cover them.
        for (n in clipped.sortedBy { (it.bottom - it.top).toLong() * (it.right - it.left) }) {
            if (kept.none { it.left < n.right && it.right > n.left && it.top < n.bottom && it.bottom > n.top }) {
                kept.add(n)
            }
        }
        val japaneseMenu = japaneseOcr && skipSame && target == "zh" &&
            kept.count { area?.allows(it, width, height) != false && ScreenOcr.kanaCount(it.text) >= 2 } >= 2
        var remaining = 4800
        return kept.sortedWith(compareBy({ it.top }, { it.left })).filter {
            val s = it.text
            if (area?.allows(it, width, height) == false || s.length > remaining || !s.any(Char::isLetter) || address.matches(s) ||
                (skipSame && ScriptDetector.isAlreadyIn(s, target) && !(japaneseMenu && ScreenOcr.menuKanji(s)) &&
                    !(mixed && MixedReading.split(s, target) != null))) false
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
                if (cache !is ReadingCache && cache.size >= 256) cache.remove(cache.keys.first())
                missing.getValue(key).forEach {
                    cache[keyAt(it)] = value
                    show(it, value)
                }
            }
        }
    }
}
