package com.hunter.screentranslator.util

import kotlin.math.pow

/** Dominant dialogue colour and a contrasting ink from the same original text band. */
internal data class GameAppearance(val background: Int, val ink: Int, val centered: Boolean, val lineFraction: Float) {
    companion object {
        val preview = GameAppearance(0x192F48, 0xFFE6AC, false, .21f)
        private val linear = DoubleArray(256) {
            val s = it / 255.0
            if (s <= .04045) s / 12.92 else ((s + .055) / 1.055).pow(2.4)
        }

        private fun light(c: Int) = .2126 * linear[c shr 16 and 255] +
            .7152 * linear[c shr 8 and 255] + .0722 * linear[c and 255]

        fun contrast(a: Int, b: Int): Double {
            val x = light(a)
            val y = light(b)
            return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
        }

        fun sample(pixels: IntArray, row: GameDialogue.Row, width: Int, height: Int): GameAppearance {
            val counts = IntArray(4096)
            val samples = IntArray(4096)
            val step = (pixels.size / 8000).coerceAtLeast(1)
            for (i in pixels.indices step step) {
                val c = pixels[i] and 0xffffff
                val bin = ((c shr 12) and 0xf00) or ((c shr 8) and 0xf0) or ((c shr 4) and 15)
                counts[bin]++
                samples[bin] = c
            }
            val bg = samples[counts.indices.maxBy { counts[it] }]
            var ink = if (contrast(bg, 0xffffff) >= contrast(bg, 0)) 0xffffff else 0
            var best = 0.0
            for (i in counts.indices) {
                if (counts[i] < 3) continue
                val ratio = contrast(bg, samples[i])
                val score = counts[i] * ratio
                if (ratio >= 4.5 && score > best) {
                    best = score
                    ink = samples[i]
                }
            }
            return GameAppearance(bg, ink, kotlin.math.abs(row.left + row.right - width) < width * .12f,
                row.height.toFloat() / height.coerceAtLeast(1))
        }
    }
}
