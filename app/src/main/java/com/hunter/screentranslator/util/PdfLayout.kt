package com.hunter.screentranslator.util

import kotlin.math.abs

/** Each line keeps the same page-pixel coordinates for masking, typesetting and hit testing. */
internal object PdfLayout {
    enum class Anchor { LEFT, CENTER, RIGHT }

    private val RegionText.height get() = bottom - top
    private val RegionText.width get() = right - left

    /** ML Kit sometimes reports adjacent table cells as one line. Keep ordinary word spacing. */
    fun columns(line: RegionText, words: List<RegionText>): List<RegionText> {
        if (words.size < 2 || line.height <= 0 || words.any { it.text.isBlank() || it.width <= 0 || it.height <= 0 }) {
            return listOf(line)
        }
        val gap = maxOf(10, line.height * 3 / 2)
        if (words.zipWithNext().none { (a, b) -> b.left - a.right >= gap }) return listOf(line)
        val parts = mutableListOf<RegionText>()
        var start = 0
        var offset = 0
        var box = words.first()
        for ((i, word) in words.withIndex()) {
            val at = line.text.indexOf(word.text, offset)
            // Never drop punctuation or change the order if the tokenization differs.
            if (at < 0 || line.text.substring(offset, at).isNotBlank()) return listOf(line)
            if (i > 0 && word.left - words[i - 1].right >= gap) {
                parts += box.copy(text = line.text.substring(start, offset).trim())
                start = at
                box = word
            } else {
                box = box.copy(left = minOf(box.left, word.left), top = minOf(box.top, word.top),
                    right = maxOf(box.right, word.right), bottom = maxOf(box.bottom, word.bottom))
            }
            offset = at + word.text.length
        }
        if (line.text.substring(offset).isNotBlank()) return listOf(line)
        parts += box.copy(text = line.text.substring(start).trim())
        return parts
    }

    fun anchor(row: RegionText, rows: List<RegionText>, pageWidth: Int): Anchor {
        val tolerance = maxOf(3, row.height / 3)
        var left = 0
        var right = 0
        var center = 0
        for (other in rows) {
            if (other === row || abs(row.top - other.top) > row.height * 9 ||
                minOf(row.right, other.right) <= maxOf(row.left, other.left)) continue
            if (abs(row.left - other.left) <= tolerance) left++
            if (abs(row.right - other.right) <= tolerance) right++
            if (abs(row.left + row.right - other.left - other.right) <= tolerance * 2) center++
        }
        return when {
            right > left && right > center -> Anchor.RIGHT
            center > left && center > right -> Anchor.CENTER
            left > 0 -> Anchor.LEFT
            abs(row.left + row.right - pageWidth) <= tolerance * 2 && row.width < pageWidth * .9f -> Anchor.CENTER
            row.left > pageWidth * .6f && row.right > pageWidth * .88f -> Anchor.RIGHT
            else -> Anchor.LEFT
        }
    }

    /**
     * Find the band of printed strokes closest to the OCR line. Scan only a small margin on
     * plain paper. Blank rows separate paragraphs, and solid horizontal rules are not letters.
     */
    fun snap(row: RegionText, area: RegionText, pixels: IntArray, paper: Int): RegionText {
        val w = area.width
        val h = area.height
        require(pixels.size == w * h)
        // A table's vertical grid lines otherwise connect every horizontal text band.
        val rules = BooleanArray(w) { x ->
            (0 until h).all { y -> OverlayInk.distance(pixels[y * w + x], paper) >= 28 }
        }
        val counts = IntArray(h)
        val first = IntArray(h) { w }
        val last = IntArray(h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (rules[x] || OverlayInk.distance(pixels[y * w + x], paper) < 28) continue
                counts[y]++
                first[y] = minOf(first[y], x)
                last[y] = x + 1
            }
            if (counts[y] > w * .88f) counts[y] = 0
        }
        var top = -1
        var bottom = -1
        var score = 0
        var y = 0
        while (y < h) {
            if (counts[y] == 0) { y++; continue }
            val begin = y
            while (y < h && counts[y] > 0) y++
            val overlap = minOf(area.top + y, row.bottom) - maxOf(area.top + begin, row.top)
            val distance = abs(2 * area.top + begin + y - row.top - row.bottom)
            val match = overlap * 4 - distance
            if (match > score) {
                score = match
                top = begin
                bottom = y
            }
        }
        if (top < 0 || bottom - top < row.height / 3 || bottom - top > row.height * 1.75f) return row
        // Dots, accents and detached strokes in Asian scripts may have a small gap.
        val gap = maxOf(1, row.height / 8)
        for (i in top - 1 downTo maxOf(0, row.top - area.top)) {
            if (top - i > gap + 1) break
            if (counts[i] > 0) top = i
        }
        for (i in bottom until minOf(h, row.bottom - area.top)) {
            if (i - bottom > gap) break
            if (counts[i] > 0) bottom = i + 1
        }
        var left = w
        var right = 0
        for (i in top until bottom) {
            if (counts[i] == 0) continue
            left = minOf(left, first[i])
            right = maxOf(right, last[i])
        }
        if (right - left < row.width / 3) return row
        return row.copy(
            left = maxOf(area.left, area.left + left - 1),
            top = maxOf(area.top, area.top + top - 1),
            right = minOf(area.right, area.left + right + 1),
            bottom = minOf(area.bottom, area.top + bottom + 1)
        )
    }
}
