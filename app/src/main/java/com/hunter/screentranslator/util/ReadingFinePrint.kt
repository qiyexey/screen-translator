package com.hunter.screentranslator.util

/** Reserve only flat space on both sides of a tiny line. The two neighbours can each
 * claim at most half a gap, even when one of them is skipped by language filtering. */
internal object ReadingFinePrint {
    fun room(row: RegionText, all: List<RegionText>, height: Int, desired: Int): Int {
        val size = row.bottom - row.top
        if (size !in 6 until desired || row.right - row.left < size * 2) return 0
        var limit = minOf(row.top, height - row.bottom, (desired - size + 1) / 2, size)
        for (other in all) {
            if (other == row || other.right <= row.left || other.left >= row.right) continue
            val gap = maxOf(other.top - row.bottom, row.top - other.bottom)
            limit = minOf(limit, (gap - 2) / 2)
            if (limit <= 0) return 0
        }
        return limit.coerceAtLeast(0)
    }

    fun blankPadding(width: Int, max: Int, sample: (Int, Boolean, IntArray) -> Unit): Int {
        if (max <= 0 || width < 4) return 0
        val pixels = IntArray(width)
        var paper: Int? = null
        for (step in 1..max) {
            for (edge in 0..1) {
                sample(step, edge == 0, pixels)
                val background = paper ?: OverlayInk.median(pixels).also { paper = it }
                // Permit a little antialiasing immediately against the glyph bounds.
                val tolerance = if (step <= 2) width / 8 else width / 50
                if (pixels.count { OverlayInk.distance(it, background) > 30 } > tolerance) return step - 1
            }
        }
        return max
    }

    fun scale(w: Int, h: Int): Int {
        if (minOf(w, h) < 8) return 0
        return minOf(4, 4096 / maxOf(w, h), kotlin.math.sqrt(3_000_000.0 / (w.toLong() * h)).toInt())
    }
}
