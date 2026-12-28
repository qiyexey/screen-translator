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

    private fun score(fg: Int) = minOf(contrast(start, fg), contrast(end, fg))

    internal val needsShadow: Boolean get() = text == WHITE && score(WHITE) < MIN_CONTRAST

    /** Edge smoothing mixes the same ink with varying amounts of paper. Pick a
     * consistent core, not the average of every partially covered pixel. */
    internal fun strokeColor(colors: IntArray, strength: IntArray, n: Int): OverlayInk? {
        if (n < 4) return null
        val strongest = maxOf(4, (n + 4) / 5)
        val threshold = strength.copyOf(n).apply { sort() }[n - strongest]
        val core = IntArray(n)
        var size = 0
        for (i in 0 until n) if (strength[i] >= threshold) core[size++] = colors[i]
        val fg = median(core.copyOf(size))
        val paper = blend(start, end, 1, 2)
        val faded = blend(fg, paper, 1, 3)
        val consistent = (0 until size).count {
            val pixel = core[it]
            distance(pixel, fg) <= 42 || distance(pixel, faded) <= 24 ||
                distance(blend(pixel, paper, 1, 3), fg) <= 24
        }
        if (consistent < size * .65) return null
        return withSourceInk(fg)
    }

    /** Use only after finding consistent strokes. Strengthen on the same side of the
     * background as the source. Preserve coloured highlights in dark themes too. */
    internal fun withSourceInk(source: Int): OverlayInk {
        val fg = source or BLACK
        if (score(fg) >= MIN_CONTRAST) return copy(text = fg)
        val bg = blend(start, end, 1, 2)
        val light = luminance(fg) > luminance(bg)
        val strong = if (light) WHITE else BLACK
        // Light lettering on a coloured bar may need a shadow to stay legible.
        if (light && score(WHITE) < MIN_CONTRAST) {
            return if (score(WHITE) >= 3.0) copy(text = WHITE) else this
        }
        // Undo some of the paper tint in antialiased dark strokes before darkening.
        fun vivid(shift: Int): Int {
            val value = channel(fg, shift)
            return (value + (value - channel(bg, shift)) / 2).coerceIn(0, 255) shl shift
        }
        val neutral = maxOf(channel(fg, 16), channel(fg, 8), channel(fg, 0)) -
            minOf(channel(fg, 16), channel(fg, 8), channel(fg, 0)) <= 12
        val base = if (light || neutral) fg else BLACK or vivid(16) or vivid(8) or vivid(0)
        for (step in 0..16) {
            val color = blend(base, strong, step, 16)
            if (score(color) >= MIN_CONTRAST) return copy(text = color)
        }
        return this
    }

    /** A touch-through OCR overlay is translucent. Strengthen faint text before compositing. */
    fun forOpacity(alpha: Float): OverlayInk {
        if (alpha >= 1f) return this
        val weight = (alpha.coerceIn(0f, 1f) * 255).toInt()
        fun visible(fg: Int, bg: Int) = contrast(blend(bg, fg, weight, 255), bg)
        fun shown(fg: Int) = minOf(visible(fg, start), visible(fg, end))
        if (shown(text) >= MIN_CONTRAST) return this
        // Near the black/white crossover, a one-level change in paper must not
        // reverse a confirmed light stroke just because the window is translucent.
        val light = luminance(text) > luminance(blend(start, end, 1, 2))
        val strong = when {
            light && score(WHITE) >= 3.0 && alpha >= .8f -> WHITE
            !light && shown(BLACK) >= 3.0 && alpha >= .8f -> BLACK
            shown(BLACK) > shown(WHITE) -> BLACK
            else -> WHITE
        }
        if (text == strong) return this
        for (step in 1..16) {
            val adjusted = blend(text, strong, step, 16)
            if (shown(adjusted) >= MIN_CONTRAST) return copy(text = adjusted)
        }
        return copy(text = strong)
    }

    /** The original pixels determine what shines through, even without a font estimate. */
    fun compensate(pixels: IntArray, width: Int, alpha: Float, restored: IntArray? = null) {
        require(width > 0 && pixels.size % width == 0)
        require(restored == null || restored.size == pixels.size)
        if (pixels.isEmpty()) return
        val weight = (alpha.coerceIn(0.01f, 1f) * 255).toInt()
        ReadingProjection.apply(this, pixels, width, restored, weight)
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

        internal fun distance(a: Int, b: Int): Int {
            val r = abs(channel(a, 16) - channel(b, 16))
            val g = abs(channel(a, 8) - channel(b, 8))
            val blue = abs(channel(a, 0) - channel(b, 0))
            return maxOf(r, g, blue)
        }

        internal fun median(colors: IntArray): Int {
            val values = IntArray(colors.size)
            fun middle(shift: Int): Int {
                for (i in colors.indices) values[i] = channel(colors[i], shift)
                values.sort()
                return values[values.size / 2] shl shift
            }
            return BLACK or middle(16) or middle(8) or middle(0)
        }

        internal fun blend(a: Int, b: Int, step: Int, total: Int): Int {
            fun mix(shift: Int) = ((channel(a, shift) * (total - step) +
                channel(b, shift) * step) / total) shl shift
            return BLACK or mix(16) or mix(8) or mix(0)
        }

        /** Bounded work even for full paragraphs. Sample only inside the original rectangle. */
        fun sample(width: Int, height: Int, matchSource: Boolean = false, pixel: (Int, Int) -> Int): OverlayInk {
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
            // A dense first or last line can tilt the median. A real gradient has
            // several actual paper samples at both ends, not just a plausible midpoint.
            fun supported(color: Int, first: Boolean): Boolean {
                val count = if (vertical) COLS else ROWS
                val offset = if (vertical) {
                    if (first) 0 else (ROWS - 1) * COLS
                } else if (first) 1 else COLS - 2
                val step = if (vertical) 1 else COLS
                return (0 until count).count { distance(grid[offset + it * step], color) <= 10 } >= count * .4
            }
            // A gradient must explain most pixels; reject borders, photographs and split backgrounds.
            val gradient = distance(a, b) >= 14 && distance(base, blend(a, b, 1, 2)) < 22 &&
                (!matchSource || supported(a, true) && supported(b, false)) &&
                grid.indices.count { i ->
                    val expected = if (vertical) blend(a, b, i / COLS, ROWS - 1)
                        else blend(a, b, i % COLS, COLS - 1)
                    distance(grid[i], expected) <= 20
                } >= grid.size * 0.58
            // Dense strokes shift a channel-wise median. Trust an exact, repeated paper
            // only near the median and across several rows, never a single border rule.
            val solid = if (matchSource && !gradient) repeatedPaper(grid, base) else null
            val start = if (gradient) a else solid ?: base
            val end = if (gradient) b else start
            val middle = blend(start, end, 1, 2)
            fun score(c: Int) = minOf(contrast(start, c), contrast(end, c), contrast(middle, c))
            val strong = if (score(BLACK) > score(WHITE)) BLACK else WHITE
            // Quick overlays and very large labels have only the bounded grid. Require
            // repeated interior strokes and a dominant paper before trusting a weaker hue.
            if (matchSource) {
                var clean = 0
                val strokes = IntArray(grid.size)
                val strengths = IntArray(grid.size)
                var n = 0
                for (i in grid.indices) {
                    val x = i % COLS
                    val y = i / COLS
                    val paper = if (!gradient) start else if (vertical) blend(start, end, y, ROWS - 1)
                        else blend(start, end, x, COLS - 1)
                    val delta = distance(grid[i], paper)
                    if (delta <= 20) clean++
                    if (delta >= 56 && y in 1 until ROWS - 1 && x in 1 until COLS - 1) {
                        strengths[n] = delta
                        strokes[n++] = grid[i]
                    }
                }
                if (clean >= grid.size * (if (solid == null) .58 else .48)) {
                    val matched = OverlayInk(start, strong, end, gradient && vertical)
                        .strokeColor(strokes, strengths, n)
                    if (matched != null && (score(matched.text) >= MIN_CONTRAST ||
                        matched.needsShadow && score(WHITE) >= 3.0)) return matched
                }
            }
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

        private fun repeatedPaper(grid: IntArray, base: Int): Int? {
            val ordered = grid.copyOf().apply { sort() }
            var longest = 0
            var run = 0
            var color = base
            for (i in ordered.indices) {
                run = if (i == 0 || ordered[i - 1] != ordered[i]) 1 else run + 1
                if (run > longest) {
                    longest = run
                    color = ordered[i]
                }
            }
            if (longest < grid.size / 12 || distance(color, base) > 22) return null
            var support = 0
            var rows = 0
            for (y in 1 until ROWS - 1) {
                val before = support
                for (x in 1 until COLS - 1) {
                    if (distance(grid[y * COLS + x], color) <= 7) support++
                }
                if (support > before) rows++
            }
            return color.takeIf { rows >= 3 && support >= 8 }
        }
    }
}
