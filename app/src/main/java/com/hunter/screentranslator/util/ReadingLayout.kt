package com.hunter.screentranslator.util

import kotlin.math.abs
import kotlin.math.roundToInt

/** Map new indices to old views. Never guess between repeated rows or reuse resized text. */
internal fun retainedRows(old: List<RegionText>, next: List<RegionText>, moving: Boolean): Map<Int, Int> {
    val exact = old.withIndex().associate { it.value to it.index }
    val byText = old.indices.groupBy { old[it].text }
    val counts = next.groupingBy { it.text }.eachCount()
    // A fast fling can move well beyond two row heights. Require agreement between
    // independent anchors in the same column before accepting a larger displacement.
    val offsets = if (!moving) emptyMap() else next.mapNotNull { row ->
        val prior = byText[row.text]?.singleOrNull()?.let(old::get) ?: return@mapNotNull null
        if (counts[row.text] != 1 || row.text.length < 3 || prior.left != row.left ||
            prior.right != row.right || prior.bottom - prior.top != row.bottom - row.top ||
            prior.top == row.top) null else Triple(row.left, row.right, row.top - prior.top)
    }.groupingBy { it }.eachCount()
    val result = mutableMapOf<Int, Int>()
    for ((index, row) in next.withIndex()) {
        val same = exact[row]
        if (same != null) {
            result[index] = same
        } else if (moving && counts[row.text] == 1) {
            val from = byText[row.text]?.singleOrNull() ?: continue
            val prior = old[from]
            if (prior.left == row.left && prior.right == row.right &&
                prior.bottom - prior.top == row.bottom - row.top &&
                (abs(prior.top - row.top) < (row.bottom - row.top) * 2 ||
                    (offsets[Triple(row.left, row.right, row.top - prior.top)] ?: 0) >= 2)) result[index] = from
        }
    }
    return result
}

/** Estimates from foreground runs in an accessibility rectangle, in physical pixels. */
data class SourceType(val size: Int, val bold: Boolean, val spacing: Float, val inset: Int,
                      val weight: Int = if (bold) 700 else 400, val centered: Boolean = false, val outlineColor: Int? = null,
                      val alignRight: Boolean = false, val lineCount: Int = 1) {
    companion object {
        internal fun measure(width: Int, height: Int, ink: OverlayInk, row: (Int) -> IntArray): SourceType? {
            if (width < 16 || height < 10 || width > 4096 || height > 1600 || ink.start != ink.end) return null
            val bands = mutableListOf<IntRange>()
            val strokes = IntArray(65)
            val columns = IntArray(width)
            var start = -1
            var last = -1
            var left = width
            var right = 0
            fun distance(a: Int, b: Int): Int =
                abs((a shr 16 and 255) - (b shr 16 and 255)) +
                    abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
            val limit = distance(ink.start, ink.text) * 2 / 3
            for (y in 0 until height) {
                val pixels = row(y)
                var run = 0
                var count = 0
                var first = width
                var end = 0
                for (x in 0 until width) {
                    if (distance(pixels[x], ink.text) < limit) {
                        if (x < first) first = x
                        end = x
                        columns[x]++
                        count++
                        run++
                    } else if (run > 0) {
                        if (run < strokes.size) strokes[run]++
                        run = 0
                    }
                }
                if (run in 1 until strokes.size) strokes[run]++
                if (count < 3 || count * 5 > width * 4) continue
                // Two empty rows can be a full line gap in downscaled body text.
                // Keep bridging gaps inside isolated glyphs and taller headlines.
                val compactBreak = y - last == 3 && last - start + 1 in 10..24 &&
                    height - y >= 8 && right - left >= height * 2 && width >= height * 3
                if (start < 0 || y - last > 3 || compactBreak) {
                    if (start >= 0 && last - start >= 5) bands.add(start..last)
                    start = y
                }
                last = y
                left = minOf(left, first)
                right = maxOf(right, end)
            }
            if (start >= 0 && last - start >= 5) bands.add(start..last)
            if (bands.isEmpty() || bands.size > 24 || right - left < 10) return null
            val heights = bands.map { it.last - it.first + 1 }.sorted()
            val glyph = heights[heights.size / 2]
            if (glyph < 8 || heights.first() * 2 < glyph || heights.last() > glyph * 1.6) return null
            val pitch = if (bands.size > 1) (bands.last().first - bands.first().first).toFloat() / (bands.size - 1) else 0f
            val size = (glyph * 1.15f).roundToInt()
            val spacing = if (pitch > 0) (pitch / (size * 1.18f)).coerceIn(1f, 1.5f) else 1f
            var total = 0
            val median = strokes.sum() / 2
            val stroke = strokes.indices.firstOrNull { total += strokes[it]; total > median } ?: 0
            val inset = if (left in (size / 3)..(width / 4)) left else 0
            val weight = when {
                median < 6 -> 400
                stroke > glyph * 0.155f -> 700
                stroke > glyph * 0.115f -> 500
                stroke > 0 && stroke < glyph * 0.065f -> 300
                else -> 400
            }
            // A few pixels on a rounded corner can be much farther out than the text.
            // Compare the inner 94% of stroke mass instead of the outermost two pixels.
            fun margin(indices: IntProgression): Int {
                var trim = columns.sum() * 3 / 100
                for ((distance, x) in indices.withIndex()) {
                    trim -= columns[x]
                    if (trim < 0) return distance
                }
                return 0
            }
            val a = margin(columns.indices)
            val b = margin(columns.lastIndex downTo 0)
            val centered = bands.size == 1 &&
                minOf(a, b) >= maxOf(glyph / 2, width / 13) && abs(a - b) <= minOf(glyph, width / 14)
            val endAligned = bands.size == 1 && a > width / 3 && b <= maxOf(glyph, width / 12) &&
                a - b > 2 * glyph
            return SourceType(size, weight == 700, spacing, if (endAligned) width - right - 1 else inset,
                weight, centered, alignRight = endAligned, lineCount = bands.size)
        }
    }
}
