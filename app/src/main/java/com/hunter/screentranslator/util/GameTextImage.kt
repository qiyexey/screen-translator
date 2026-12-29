package com.hunter.screentranslator.util

/** Game dialogue crops are usually wide strips. Limit work and avoid shrinking native glyphs. */
internal object GameTextImage {
    fun scale(width: Int, height: Int, retry: Boolean): Float {
        if (width <= 0 || height <= 0 || (!retry && height > 180)) return 1f
        return minOf(2f, 1920f / width, 960f / height,
            kotlin.math.sqrt(1_200_000f / width / height)).coerceAtLeast(1f)
    }

    // Only on a failed first pass. Integer nearest-neighbour scaling keeps single-pixel
    // counters open in low-colour bitmap fonts. Leave photos and antialiased text alone.
    fun pixelScale(pixels: IntArray, width: Int, height: Int): Int {
        if (width !in 1..960 || height !in 1..240 || width * height != pixels.size) return 1
        val bands = IntArray(32)
        for (pixel in pixels) bands[gray(pixel) shr 3]++
        val minimum = maxOf(4, pixels.size / 500)
        val occupied = bands.indices.filter { bands[it] >= minimum }
        if (occupied.size !in 2..8 || occupied.last() - occupied.first() < 10) return 1
        return if (width <= 640 && height <= 180) 3 else 2
    }

    // White glyphs with a dark outline on moving scenery. Require bright cores next to
    // dark pixels on BOTH sides of a stroke, not just a high contrast scene boundary.
    fun isolateOutlined(pixels: IntArray, width: Int): Boolean {
        if (width < 9 || pixels.size !in 9 * width..1_200_000 || pixels.size % width != 0) return false
        val luma = ByteArray(pixels.size) { i -> gray(pixels[i]).toByte() }
        fun light(i: Int) = luma[i].toInt() and 255
        val height = pixels.size / width
        var bright = 0
        var strokes = 0
        for (y in 3 until height - 3) for (x in 3 until width - 3) {
            val i = y * width + x
            if (light(i) < 205) continue
            bright++
            fun dark(step: Int) = light(i + step) < 86 || light(i + step * 2) < 86 || light(i + step * 3) < 86
            if ((dark(1) && dark(-1)) || (dark(width) && dark(-width))) strokes++
        }
        if (strokes < 24 || strokes * 4 < bright || bright * 4 > pixels.size) return false
        // Retain antialiasing around the core. Dark outlines and midtones fade to white.
        for (i in pixels.indices) {
            val level = ((218 - light(i)) * 4).coerceIn(0, 255)
            pixels[i] = (255 shl 24) or (level * 0x010101)
        }
        return true
    }

    private fun gray(c: Int) = ((c ushr 16 and 255) * 77 + (c ushr 8 and 255) * 150 + (c and 255) * 29) ushr 8

    /** Stretch the central luminance range only for the recovery pass. Ignore outlier pixels. */
    fun enhance(pixels: IntArray, maxPixels: Int = 1_200_000): Boolean {
        if (pixels.isEmpty() || pixels.size > maxPixels) return false
        val hist = IntArray(256)
        for (pixel in pixels) hist[gray(pixel)]++
        fun percentile(n: Int): Int {
            var count = 0
            for (i in hist.indices) {
                count += hist[i]
                if (count * 100 >= pixels.size * n) return i
            }
            return 255
        }
        val low = percentile(1)
        val high = percentile(99)
        if (high - low < 18) return false
        val invert = percentile(50) < (low + high) / 2
        val lookup = IntArray(256) { i ->
            val value = ((i - low) * 255 / (high - low)).coerceIn(0, 255)
            val level = if (invert) 255 - value else value
            (255 shl 24) or (level * 0x010101)
        }
        for (i in pixels.indices) pixels[i] = lookup[gray(pixels[i])]
        return true
    }
}
