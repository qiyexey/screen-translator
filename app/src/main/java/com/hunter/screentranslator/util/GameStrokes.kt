package com.hunter.screentranslator.util

/** Local stroke contrast survives background brightness changes and sub-cell glyph edits.
 * One byte per 2x2 pixels, sampled from the same buffer as the coarse scene signature. */
internal class GameStrokes private constructor(
    private val width: Int,
    private val height: Int,
    private val marks: ByteArray,
    private val count: Int
) {
    enum class Change { GLYPH, SAME_EDGES, UNCERTAIN }

    fun compare(old: GameStrokes?): Change {
        if (old == null || width != old.width || height != old.height) return Change.UNCERTAIN
        val stride = width / 2
        // Two overlapping bands in each direction so a glyph cannot straddle all boundaries.
        val columns = (stride + 3) / 4 + 1
        val bins = IntArray(columns * 2)
        var differences = 0
        for (y in 0 until height / 2) {
            if (y % 8 == 0) bins.fill(0, 0, columns)
            if (y % 8 == 4) bins.fill(0, columns, 2 * columns)
            val offset = y * stride
            for (x in 0 until stride) {
                val i = offset + x
                if (marks[i] == old.marks[i]) continue
                differences++
                // Look for a cluster within 16px, or across several tiles at a boundary.
                val col = x / 4
                if (differences >= 16 || ++bins[col] >= 5 || ++bins[col + 1] >= 5 ||
                    ++bins[columns + col] >= 5 || ++bins[columns + col + 1] >= 5) return Change.GLYPH
            }
        }
        return if (differences == 0 && count >= 32) Change.SAME_EDGES else Change.UNCERTAIN
    }

    /** Only defer a coarse change briefly. A faint new subtitle might have no strong edges. */
    class BackgroundGuard {
        var pending = false
            private set
        private var until = 0L

        fun shouldRead(coarse: Boolean, change: Change?, now: Long, interval: Long): Boolean {
            if (coarse && change == Change.SAME_EDGES && interval <= 600L) {
                if (!pending) {
                    pending = true
                    until = now + minOf(800L, interval * 2)
                }
                if (now < until) return false
            }
            pending = false
            return coarse || change == Change.GLYPH
        }

        fun reset() { pending = false }
    }

    companion object {
        private fun light(c: Int) =
            ((c ushr 16 and 255) * 77 + (c ushr 8 and 255) * 150 + (c and 255) * 29) ushr 8

        private fun direction(delta: Int) = when {
            delta >= 40 -> 1
            delta <= -40 -> 2
            else -> 0
        }

        fun sample(pixels: IntArray, width: Int, height: Int): GameStrokes? {
            if (width < 4 || height < 4 || width.toLong() * height > minOf(pixels.size, 1_200_000)) return null
            val marks = ByteArray((width / 2) * (height / 2))
            var index = 0
            var count = 0
            for (y in 0 until height - 1 step 2) {
                var i = y * width
                for (x in 0 until width - 1 step 2) {
                    val a = light(pixels[i])
                    val b = light(pixels[i + 1])
                    val c = light(pixels[i + width])
                    val d = light(pixels[i + width + 1])
                    // Include the next block boundary so even-aligned strokes are visible too.
                    val right = if (x + 2 < width) light(pixels[i + 2]) else b
                    val below = if (y + 2 < height) light(pixels[i + 2 * width]) else c
                    val value = direction(a - d) or (direction(b - c) shl 2) or
                        (direction(b - right) shl 4) or (direction(c - below) shl 6)
                    marks[index++] = value.toByte()
                    if (value != 0) count++
                    i += 2
                }
            }
            return GameStrokes(width, height, marks, count)
        }
    }
}
