package com.hunter.screentranslator.util

import kotlin.math.abs
import kotlin.math.roundToInt

/** Sparse luminance samples avoid allocating an OCR bitmap on every motion check. */
internal class ReadingProbe private constructor(
    private val width: Int, private val height: Int, private val samples: ByteArray
) {
    companion object {
        private const val COLS = 96
        private fun x(i: Int, w: Int) = (2 * i + 1) * w / (2 * COLS)

        private fun gray(color: Int): Byte =
            (((color shr 16 and 255) * 3 + (color shr 8 and 255) * 6 + (color and 255)) / 10 - 128).toByte()

        fun columns(width: Int, height: Int, column: (Int) -> IntArray): ReadingProbe {
            val values = ByteArray(COLS * height)
            for (i in 0 until COLS) {
                val pixels = column(x(i, width))
                for (j in 0 until height) values[j * COLS + i] = gray(pixels[j])
            }
            return ReadingProbe(width, height, values)
        }

        fun sample(width: Int, height: Int, row: (Int) -> IntArray): ReadingProbe {
            val values = ByteArray(COLS * height)
            for (j in 0 until height) {
                val pixels = row(j)
                for (i in 0 until COLS) values[j * COLS + i] = gray(pixels[x(i, width)])
            }
            return ReadingProbe(width, height, values)
        }
    }

    /** Match each original patch against the new frame. Reject ambiguous repeated patterns. */
    fun follow(next: ReadingProbe, box: RegionText, screenWidth: Int, screenHeight: Int, prior: Int): Int? {
        if (width != next.width || height != next.height || screenWidth <= 0 || screenHeight <= 0) return null
        val top = box.top * height / screenHeight
        val bottom = box.bottom * height / screenHeight
        val left = box.left * width / screenWidth
        val right = box.right * width / screenWidth
        if (top < 0 || bottom > height || bottom - top < 6 || right <= left) return null
        val offsets = IntArray(16 * COLS)
        var count = 0
        var sum = 0
        val stride = maxOf(1, (bottom - top + 15) / 16)
        for (y in top until bottom step stride) for (col in 0 until COLS) {
            if (x(col, width) !in left until right) continue
            val k = y * COLS + col
            offsets[count++] = k
            sum += samples[k]
        }
        if (count < 24) return null
        val mean = sum / count
        var energy = 0
        for (i in 0 until count) energy += abs(samples[offsets[i]] - mean)
        fun error(dy: Int, cutoff: Int): Int {
            var cost = 0
            val delta = dy * COLS
            for (i in 0 until count) {
                val k = offsets[i]
                cost += abs(samples[k] - next.samples[k + delta])
                if (cost > cutoff) break
            }
            return cost
        }
        val previous = (prior.toFloat() * height / screenHeight).roundToInt()
        if (previous in -top..height - bottom && error(previous, 0) == 0) return prior
        if (energy < count * 12) return null
        val radius = minOf(height / 9, 240)
        val limit = energy / 3
        var best = limit + 1
        var shift = 0
        val start = maxOf(-top, previous - radius)
        val end = minOf(height - bottom, previous + radius)
        if (start > end) return null
        val scores = IntArray(end - start + 1)
        for (dy in start..end) {
            val cost = error(dy, limit)
            scores[dy - start] = cost
            if (cost < best) {
                best = cost
                shift = dy
            }
        }
        if (best > limit) return null
        for (dy in start..end) {
            if (abs(dy - shift) > 2 && scores[dy - start] <= minOf(limit, best + energy / 10)) return null
        }
        return (shift.toFloat() * screenHeight / height).roundToInt()
    }

    fun differs(other: ReadingProbe, ignore: List<RegionText> = emptyList()): Boolean {
        if (width != other.width || height != other.height) return true
        var changed = 0
        var firstRow = -1
        // Coprime to COLS so narrow labels are not permanently between samples.
        val stride = when {
            height < 800 -> 1
            height < 1800 -> 5
            else -> 7
        }
        for (k in samples.indices step stride) {
            if (abs(samples[k] - other.samples[k]) < 12) continue
            val j = k / COLS
            val px = x(k % COLS, width)
            val py = j
            if (py < height / 26 || py >= height - height / 26) continue
            if (ignore.any { px in it.left..it.right && py in it.top..it.bottom }) continue
            if (firstRow < 0) firstRow = j
            // Reject isolated carets, timers and single-row changes.
            if (++changed >= 32 && j - firstRow >= 3) return true
        }
        return false
    }
}

internal class ReadingMotion {
    var reference: ReadingProbe? = null
        private set
    private var changedAt = 0L
    private var pending = false

    fun observe(frame: ReadingProbe?, now: Long): Boolean {
        if (frame == null || reference?.differs(frame) == false) return false
        reference = frame
        changedAt = now
        pending = true
        return true
    }

    fun ready(now: Long) = pending && now - changedAt >= 300

    fun movedOutside(frame: ReadingProbe?, masks: List<RegionText>) =
        frame != null && reference?.differs(frame, masks) == true

    /** Compare visible frames against the rendered page, never against the original text. */
    fun published(rendered: ReadingProbe?): Boolean {
        val captured = rendered != null && reference?.differs(rendered) == true
        if (rendered != null) reference = rendered
        pending = false
        return captured
    }

    fun awaitOriginal() {
        reference = null
        pending = false
    }
}
