package com.hunter.screentranslator.util

import kotlin.math.abs

/** Invert the touch-through layer using the actual source under each pixel.
 * The translation's text colour has no bearing on the reconstructed paper. */
internal object ReadingProjection {
    fun apply(ink: OverlayInk, pixels: IntArray, width: Int, restored: IntArray?, alpha: Int) {
        val height = pixels.size / width
        val behind = 255 - alpha
        val steps = if (ink.vertical) height else width
        val ramp = IntArray(steps) { OverlayInk.blend(ink.start, ink.end, it, maxOf(1, steps - 1)) }
        fun paper(i: Int) = restored?.get(i) ?: ramp[if (ink.vertical) i / width else i % width]
        fun component(color: Int, shift: Int) = color ushr shift and 255

        // The visible range is [source*(1-a), source*(1-a)+255*a]. Where the target
        // is out of range, shift all three channels together instead of clipping the hue.
        val delta = ByteArray(pixels.size)
        var peak = 0
        val decay = (behind / minOf(width, height)).coerceIn(1, 4)
        val shoulder = minOf(18, maxOf(2, minOf(width, height) / 4)) * decay
        // Bound the neighbourhood correction on devices with a lower opacity limit.
        // Leave some show-through instead of spreading a large error across a whole label.
        val maximum = minOf(127 - shoulder, alpha, 64)
        for (i in pixels.indices) {
            val bg = paper(i)
            val src = pixels[i]
            fun missing(shift: Int) = component(bg, shift) - (component(src, shift) * behind + 127) / 255
            val r = missing(16)
            val g = missing(8)
            val b = missing(0)
            val low = minOf(r, g, b).coerceAtMost(0)
            val high = (maxOf(r, g, b) - alpha).coerceAtLeast(0)
            val loss = (low + high).coerceIn(-maximum, maximum)
            if (loss != 0) {
                peak = maxOf(peak, abs(loss))
                // A short plateau bridges the counters inside a glyph. Clamping the
                // result to the actual peak prevents darkening beyond what is needed.
                delta[i] = (if (loss > 0) loss + shoulder else loss - shoulder).toByte()
            }
        }
        // Feather the unavoidable lightness change out from the original strokes.
        // Two linear passes avoid a rectangular colour cast on the untouched margins.
        fun extend(i: Int, from: Int) {
            val v = delta[from].toInt()
            if (abs(v) > abs(delta[i].toInt()) + decay) {
                delta[i] = (if (v > 0) v - decay else v + decay).toByte()
            }
        }
        if (peak != 0) {
            for (i in pixels.indices) {
                if (i >= width) extend(i, i - width)
                if (i % width > 0) extend(i, i - 1)
            }
            for (i in pixels.lastIndex downTo 0) {
                if (i + width < pixels.size) extend(i, i + width)
                if (i % width < width - 1) extend(i, i + 1)
            }
        }
        val feather = minOf(width, height) / 4
        for (i in pixels.indices) {
            val bg = paper(i)
            val src = pixels[i]
            val x = i % width
            val y = i / width
            val edge = minOf(minOf(x, width - 1 - x), minOf(y, height - 1 - y))
            val shift = delta[i].toInt().coerceIn(-peak, peak)
            val loss = if (edge < feather) shift * edge / feather else shift
            fun mask(shift: Int): Int {
                val desired = (component(bg, shift) - loss) * 255
                val value = (desired - component(src, shift) * behind + alpha / 2) / alpha
                return value.coerceIn(0, 255) shl shift
            }
            pixels[i] = -16777216 or mask(16) or mask(8) or mask(0)
        }
    }
}
