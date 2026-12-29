package com.hunter.screentranslator.util

/** Restore a gently shaded surface only if all four corners and the interior
 * agree. A simple one-axis ramp is still preferable on regular toolbars. */
internal object ReadingBlend {
    // Narrow horizontal highlights (for example a translucent pill over wallpaper)
    // are lost when a single straight gradient is fitted through the two endpoints.
    fun horizontal(pixels: IntArray, width: Int, ink: OverlayInk): IntArray? {
        if (width !in 56..2048 || pixels.size % width != 0) return null
        val height = pixels.size / width
        if (height !in 18..180 || width < height * 2) return null
        val top = IntArray(width)
        val bottom = IntArray(width)
        var curved = 0
        for (x in top.indices) {
            val a = pixels[width + x]
            val b = pixels[pixels.size - 2 * width + x]
            if (OverlayInk.distance(a, b) > 48 || OverlayInk.contrast(a, ink.text) < 4.5 ||
                OverlayInk.contrast(b, ink.text) < 4.5) return null
            for (y in 0..2) {
                if (OverlayInk.distance(a, pixels[y * width + x]) > 9 ||
                    OverlayInk.distance(b, pixels[(height - 1 - y) * width + x]) > 9) return null
            }
            if (x > 0 && (OverlayInk.distance(top[x - 1], a) > 18 ||
                    OverlayInk.distance(bottom[x - 1], b) > 18)) return null
            top[x] = a
            bottom[x] = b
            if (OverlayInk.distance(a, OverlayInk.blend(top[0], pixels[2 * width - 1], x, width - 1)) >= 12) curved++
        }
        if (curved < width / 6) return null
        val paper = pixels.copyOf()
        var marks = 0
        var uncertain = 0
        for (y in 3 until height - 3) {
            var changed = 0
            for (x in top.indices) {
                val i = y * width + x
                val bg = OverlayInk.blend(top[x], bottom[x], y - 1, height - 3)
                val distance = OverlayInk.distance(pixels[i], bg)
                if (distance <= 6) continue
                paper[i] = bg
                if (distance > 18) changed++
                if (distance > 55) {
                    if (OverlayInk.distance(pixels[i], ink.text) < 56) marks++ else uncertain++
                }
            }
            if (changed * 2 > width) return null
        }
        return paper.takeIf { marks >= 12 && uncertain <= marks }
    }

    fun shaded(pixels: IntArray, width: Int, ink: OverlayInk): IntArray? {
        val height = pixels.size / width
        if (width < 32 || height !in 16..280 || width < height) return null
        fun corner(x: Int, y: Int): Int? {
            val sample = IntArray(25) { pixels[(y + it / 5) * width + x + it % 5] }
            val mid = OverlayInk.median(sample)
            if (sample.count { OverlayInk.distance(it, mid) <= 12 } < 19 ||
                OverlayInk.contrast(mid, ink.text) < 4.5) return null
            return mid
        }
        val tl = corner(0, 0) ?: return null
        val tr = corner(width - 5, 0) ?: return null
        val bl = corner(0, height - 5) ?: return null
        val br = corner(width - 5, height - 5) ?: return null
        if (maxOf(OverlayInk.distance(tl, tr), OverlayInk.distance(bl, br)) < 10 ||
            maxOf(OverlayInk.distance(tl, bl), OverlayInk.distance(tr, br)) < 10) return null
        val paper = IntArray(pixels.size)
        var matched = 0
        var marks = 0
        for (y in 0 until height) {
            val left = OverlayInk.blend(tl, bl, y, height - 1)
            val right = OverlayInk.blend(tr, br, y, height - 1)
            for (x in 0 until width) {
                val i = y * width + x
                val color = OverlayInk.blend(left, right, x, width - 1)
                val diff = OverlayInk.distance(pixels[i], color)
                if (diff <= 12) matched++
                if (diff >= 56) marks++
                if (i % 13 == 0 && OverlayInk.contrast(color, ink.text) < 4.5) return null
                // Preserve fine grain and the untouched rim, discard antialias halos.
                paper[i] = if (diff <= 6) pixels[i] else color
            }
        }
        return paper.takeIf { matched * 100 >= pixels.size * 66 && marks in 12..pixels.size / 3 }
    }

    // Glossy controls often have a highlight through the middle that a linear
    // gradient cannot reproduce. Require two quiet margins and agreement across
    // each scanline before rebuilding only the foreground pixels.
    fun glossy(pixels: IntArray, width: Int, ink: OverlayInk): IntArray? {
        if (width < 56 || pixels.size % width != 0) return null
        val height = pixels.size / width
        if (height !in 18..180 || width < height * 2) return null
        val left = IntArray(height)
        val right = IntArray(height)
        var curve = 0
        for (y in 0 until height) {
            val i = y * width
            fun edge(start: Int): Int? {
                val c = pixels[i + start + 3]
                for (x in start..start + 6) if (OverlayInk.distance(c, pixels[i + x]) > 9) return null
                return c
            }
            left[y] = edge(0) ?: return null
            right[y] = edge(width - 7) ?: return null
            if (OverlayInk.distance(left[y], right[y]) > 48 ||
                OverlayInk.contrast(left[y], ink.text) < 4.5 || OverlayInk.contrast(right[y], ink.text) < 4.5) return null
            if (y > 0 && (OverlayInk.distance(left[y], left[y - 1]) > 22 ||
                    OverlayInk.distance(right[y], right[y - 1]) > 22)) return null
        }
        for (y in left.indices) {
            val linear = OverlayInk.blend(left.first(), left.last(), y, height - 1)
            if (OverlayInk.distance(linear, left[y]) >= 14) curve++
        }
        if (curve < height / 5) return null
        val paper = pixels.copyOf()
        var marks = 0
        for (y in left.indices) {
            var changed = 0
            for (x in 7 until width - 7) {
                val i = y * width + x
                val bg = OverlayInk.blend(left[y], right[y], x - 3, width - 7)
                val distance = OverlayInk.distance(bg, pixels[i])
                if (distance > 7) paper[i] = bg
                if (distance > 16) changed++
                if (distance > 56 && OverlayInk.distance(pixels[i], ink.text) < 48) marks++
            }
            if (changed * 2 > width) return null
        }
        return paper.takeIf { marks >= 12 }
    }

    /** Detect bright lettering bordered by darker ink on coloured artwork.
     * Require the same edge on both sides of many independent stroke samples. */
    fun outline(pixels: IntArray, width: Int, ink: OverlayInk): Int? {
        val height = pixels.size / width
        if (height !in 14..160 || width < 24 || ink.text and 255 < 170 ||
            (ink.text shr 8 and 255) < 180) return null
        val radius = (height / 12).coerceIn(2, 6)
        val edges = IntArray(96)
        var count = 0
        var bright = 0
        for (y in 1 until height - 1 step 2) {
            for (x in radius until width - radius) {
                val i = y * width + x
                if (OverlayInk.distance(pixels[i], ink.text) > 35) continue
                bright++
                val a = pixels[i - radius]
                val b = pixels[i + radius]
                if (OverlayInk.distance(a, b) > 32 || OverlayInk.contrast(a, ink.text) < 5 ||
                    OverlayInk.contrast(a, ink.start) < 1.45 || OverlayInk.contrast(a, ink.end) < 1.45) continue
                edges[count++ % edges.size] = a
            }
        }
        if (count < 10 || count * 10 < bright) return null
        return OverlayInk.median(edges.copyOf(minOf(count, edges.size)))
    }
}
