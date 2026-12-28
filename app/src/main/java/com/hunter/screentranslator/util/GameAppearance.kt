package com.hunter.screentranslator.util

/** Dominant dialogue colour and a contrasting ink from the same original text band. */
internal data class GameAppearance(val background: Int, val ink: Int, val centered: Boolean, val lineFraction: Float) {
    val needsShadow get() = ink == 0xffffff && contrast(background, ink) < 4.5

    /** Do not restart pagination or chase small animation changes on the same dialogue. */
    fun recolor(next: GameAppearance): GameAppearance {
        if (OverlayInk.distance(background, next.background) <= 16 &&
            OverlayInk.distance(ink, next.ink) <= 24) return this
        return copy(background = next.background, ink = next.ink)
    }

    companion object {
        val preview = GameAppearance(0x192F48, 0xFFE6AC, false, .21f)
        fun contrast(a: Int, b: Int): Double = OverlayInk.contrast(a, b)

        fun sample(pixels: IntArray, row: GameDialogue.Row, width: Int, height: Int): GameAppearance {
            val counts = IntArray(4096)
            val red = IntArray(4096)
            val green = IntArray(4096)
            val blue = IntArray(4096)
            val step = (pixels.size / 8000).coerceAtLeast(1)
            for (i in pixels.indices step step) {
                // Vary the position within each stride so regular strokes cannot all fall between samples.
                val c = pixels[minOf(pixels.lastIndex, i + (i / step) % step)] and 0xffffff
                val bin = ((c shr 12) and 0xf00) or ((c shr 8) and 0xf0) or ((c shr 4) and 15)
                counts[bin]++
                red[bin] += c shr 16
                green[bin] += c shr 8 and 255
                blue[bin] += c and 255
            }
            fun color(bin: Int): Int {
                val n = counts[bin].coerceAtLeast(1)
                return ((red[bin] / n) shl 16) or ((green[bin] / n) shl 8) or (blue[bin] / n)
            }
            val dominant = counts.indices.maxBy { counts[it] }
            val bg = color(dominant)
            val fallback = if (contrast(bg, 0xffffff) >= contrast(bg, 0)) -1 else -16777216
            var ink = fallback
            var best = 0.0
            for (i in counts.indices) {
                if (counts[i] < 3) continue
                val fg = color(i)
                val ratio = contrast(bg, fg)
                // Weaker strokes need repeated evidence on a dominant background.
                if (ratio < 4.5 && (counts[dominant] < pixels.size / step / 3 ||
                        counts[i] < maxOf(8, counts[dominant] / 60) || OverlayInk.distance(bg, fg) < 56)) continue
                val score = counts[i] * ratio
                if (score > best) {
                    best = score
                    ink = fg
                }
            }
            val matched = OverlayInk(bg or -16777216, fallback).withSourceInk(ink)
            return GameAppearance(bg, matched.text and 0xffffff, kotlin.math.abs(row.left + row.right - width) < width * .12f,
                row.height.toFloat() / height.coerceAtLeast(1))
        }
    }
}
