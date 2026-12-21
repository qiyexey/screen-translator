package com.hunter.screentranslator.util

import kotlin.math.abs
import kotlin.math.pow

/** Opaque sRGB colours for one translated line, independent of Android drawing code. */
data class OverlayInk(
    val start: Int,
    val text: Int,
    val end: Int = start,
    val vertical: Boolean = false
) {
    fun similar(other: OverlayInk) = vertical == other.vertical &&
        distance(start, other.start) <= 9 && distance(end, other.end) <= 9 && distance(text, other.text) <= 16

    /** Consecutive blank columns to the right. Stop before even a narrow icon or rule. */
    fun clearColumns(pixels: IntArray, width: Int): Int {
        if (start != end || width <= 0 || pixels.isEmpty()) return 0
        for (x in 0 until width) {
            for (i in x until pixels.size step width) {
                if (distance(start, pixels[i]) > 14) return x
            }
        }
        return width
    }

    /** A touch-through OCR overlay is translucent. Strengthen faint text before compositing. */
    fun forOpacity(alpha: Float): OverlayInk {
        if (alpha >= 1f) return this
        val weight = (alpha.coerceIn(0f, 1f) * 255).toInt()
        fun visible(fg: Int, bg: Int) = contrast(blend(bg, fg, weight, 255), bg)
        fun score(fg: Int) = minOf(visible(fg, start), visible(fg, end))
        if (score(text) >= MIN_CONTRAST) return this
        val strong = if (score(BLACK) > score(WHITE)) BLACK else WHITE
        for (step in 1..8) {
            val adjusted = blend(text, strong, step, 8)
            if (score(adjusted) >= MIN_CONTRAST) return copy(text = adjusted)
        }
        return copy(text = strong)
    }

    /**
     * Flatten the original glyphs visible through a touch-through window. Solve
     * output = alpha * overlay + (1 - alpha) * source per channel. At the gamut
     * limits share the error between the background and residual strokes.
     */
    fun compensate(pixels: IntArray, width: Int, alpha: Float) {
        require(width > 0 && pixels.size % width == 0)
        val weight = (alpha.coerceIn(0.01f, 1f) * 255).toInt()
        val behind = 255 - weight
        val height = pixels.size / width
        val steps = if (vertical) height else width
        val feather = minOf(width, height) / 4
        fun target(bg: Int, fg: Int): Int {
            val wanted = bg * 255
            val limit = wanted.coerceIn(fg * behind, fg * behind + weight * 255)
            return wanted + (limit - wanted) * 9 / 10
        }
        fun correct(wanted: Int, src: Int, shift: Int) =
            ((wanted - channel(src, shift) * behind + weight / 2) / weight).coerceIn(0, 255) shl shift
        for (step in 0 until steps) {
            val color = blend(start, end, step, (steps - 1).coerceAtLeast(1))
            val red = target(channel(color, 16), channel(text, 16))
            val green = target(channel(color, 8), channel(text, 8))
            val blue = target(channel(color, 0), channel(text, 0))
            val from = if (vertical) step * width else step
            val limit = if (vertical) from + width else pixels.size
            val stride = if (vertical) 1 else width
            for (i in from until limit step stride) {
                val source = pixels[i]
                val mask = BLACK or correct(red, source, 16) or correct(green, source, 8) or correct(blue, source, 0)
                // Fade the compensation into the sampled paper at the perimeter to avoid a hard seam.
                val x = i % width
                val y = i / width
                val edge = minOf(minOf(x, width - 1 - x), minOf(y, height - 1 - y))
                pixels[i] = if (edge < feather) blend(color, mask, edge, feather) else mask
            }
        }
    }

    companion object {
        val fallback = OverlayInk(0xff19202b.toInt(), 0xfff4f6fa.toInt())
        private const val BLACK = -16777216
        private const val WHITE = -1
        private const val COLS = 21
        private const val ROWS = 9
        private const val MIN_CONTRAST = 4.5

        private val linear = DoubleArray(256) {
            val c = it / 255.0
            if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }

        private fun channel(c: Int, shift: Int) = (c ushr shift) and 255
        private fun luminance(c: Int) = 0.2126 * linear[channel(c, 16)] +
            0.7152 * linear[channel(c, 8)] + 0.0722 * linear[channel(c, 0)]

        internal fun contrast(a: Int, b: Int): Double {
            val x = luminance(a) + 0.05
            val y = luminance(b) + 0.05
            return maxOf(x, y) / minOf(x, y)
        }

        private fun distance(a: Int, b: Int): Int {
            val r = abs(channel(a, 16) - channel(b, 16))
            val g = abs(channel(a, 8) - channel(b, 8))
            val blue = abs(channel(a, 0) - channel(b, 0))
            return maxOf(r, g, blue)
        }

        private fun median(colors: IntArray): Int {
            val values = IntArray(colors.size)
            fun middle(shift: Int): Int {
                for (i in colors.indices) values[i] = channel(colors[i], shift)
                values.sort()
                return values[values.size / 2] shl shift
            }
            return BLACK or middle(16) or middle(8) or middle(0)
        }

        private fun blend(a: Int, b: Int, step: Int, total: Int): Int {
            fun mix(shift: Int) = ((channel(a, shift) * (total - step) +
                channel(b, shift) * step) / total) shl shift
            return BLACK or mix(16) or mix(8) or mix(0)
        }

        /** Bounded work even for full paragraphs. Sample only inside the original rectangle. */
        fun sample(width: Int, height: Int, pixel: (Int, Int) -> Int): OverlayInk {
            if (width < 2 || height < 2) return fallback
            val grid = IntArray(COLS * ROWS) { i ->
                val x = (i % COLS) * (width - 1) / (COLS - 1)
                val y = (i / COLS) * (height - 1) / (ROWS - 1)
                pixel(x, y) or BLACK
            }
            // Medians resist thin strokes. The inner bands also handle rounded button corners.
            fun row(y: Int) = median(grid.copyOfRange(y * COLS, (y + 1) * COLS))
            fun side(x: Int) = median(IntArray(ROWS * 3) { grid[it / 3 * COLS + x + it % 3] })
            val base = median(grid)
            val left = side(0)
            val right = side(COLS - 3)
            val top = row(0)
            val bottom = row(ROWS - 1)
            val vertical = distance(top, bottom) > distance(left, right)
            val a = if (vertical) top else left
            val b = if (vertical) bottom else right
            // A gradient must explain most pixels; reject borders, photographs and split backgrounds.
            val gradient = distance(a, b) >= 14 && distance(base, blend(a, b, 1, 2)) < 22 &&
                grid.indices.count { i ->
                    val expected = if (vertical) blend(a, b, i / COLS, ROWS - 1)
                        else blend(a, b, i % COLS, COLS - 1)
                    distance(grid[i], expected) <= 20
                } >= grid.size * 0.58
            val start = if (gradient) a else base
            val end = if (gradient) b else base
            val middle = blend(start, end, 1, 2)
            fun score(c: Int) = minOf(contrast(start, c), contrast(end, c), contrast(middle, c))
            val strong = if (score(BLACK) > score(WHITE)) BLACK else WHITE
            if (score(strong) < MIN_CONTRAST) {
                return OverlayInk(base, if (contrast(base, BLACK) > contrast(base, WHITE)) BLACK else WHITE)
            }

            // Keep the original ink hue when several interior samples agree and remain readable.
            val candidates = IntArray(grid.size)
            var count = 0
            for (i in grid.indices) {
                if (i / COLS in 1 until ROWS - 1 && i % COLS in 1 until COLS - 1 &&
                    score(grid[i]) >= MIN_CONTRAST) candidates[count++] = grid[i]
            }
            val ink = if (count >= 4) {
                val color = median(candidates.copyOf(count))
                if (score(color) >= MIN_CONTRAST) color else strong
            } else strong
            return OverlayInk(start, ink, end, gradient && vertical)
        }
    }
}
