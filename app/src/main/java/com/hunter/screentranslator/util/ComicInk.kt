package com.hunter.screentranslator.util

/** Retain only ink islands close to a recognised line. The remaining pixels stay transparent,
 * including illustrated corners between unequal lines and any contour connected to an edge. */
internal object ComicInk {
    fun erase(pixels: IntArray, w: Int, lines: List<RegionText>, em: Int, paper: Int): IntArray {
        val h = pixels.size / w
        val state = ByteArray(pixels.size)
        val queue = IntArray(pixels.size)
        val patch = IntArray(pixels.size)
        val reach = maxOf(2, em / 4)
        // JPEG halos on small scans can bridge a glyph to a nearby balloon outline.
        // Track only the darker core and clear its fringe after testing connectivity.
        val threshold = if (paper == -1 && em <= 16) 56 else 30
        for (line in lines) {
            val l = (line.left - reach).coerceAtLeast(0)
            val r = (line.right + reach).coerceAtMost(w)
            for (y in maxOf(0, line.top - reach) until minOf(h, line.bottom + reach)) {
                for (x in l until r) state[y * w + x] = 1
            }
        }
        for (start in state.indices) {
            if (state[start].toInt() != 1 || OverlayInk.distance(pixels[start], paper) < maxOf(42, threshold)) continue
            var left = w
            var right = 0
            var top = h
            var bottom = 0
            var count = 1
            var index = 0
            var inside = 0
            queue[0] = start
            state[start] = 2
            while (index < count) {
                val p = queue[index++]
                val x = p % w
                val y = p / w
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x)
                bottom = maxOf(bottom, y)
                for (yy in maxOf(0, y - 1)..minOf(h - 1, y + 1)) {
                    for (xx in maxOf(0, x - 1)..minOf(w - 1, x + 1)) {
                        val j = yy * w + xx
                        if (state[j].toInt() == 2 || OverlayInk.distance(pixels[j], paper) < threshold) continue
                        if (state[j].toInt() == 1) inside++
                        state[j] = 2
                        queue[count++] = j
                    }
                }
            }
            if (left == 0 || top == 0 || right == w - 1 || bottom == h - 1 || (inside + 1) * 2 < count) continue
            if (right - left > em * 6 || bottom - top > em * 6) continue
            // Remove the antialias fringe only once. Do not spread through the paper.
            for (i in 0 until count) {
                val p = queue[i]
                patch[p] = paper
                for (dy in -1..1) for (dx in -1..1) {
                    val j = p + dy * w + dx
                    if (OverlayInk.distance(pixels[j], paper) < threshold) patch[j] = paper
                }
            }
        }
        return patch
    }
}
