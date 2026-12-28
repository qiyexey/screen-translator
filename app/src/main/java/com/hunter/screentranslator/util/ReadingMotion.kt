package com.hunter.screentranslator.util

import kotlin.math.abs
import kotlin.math.roundToInt

/** Sparse luminance and hue samples avoid a full OCR bitmap on every motion check. */
internal class ReadingProbe private constructor(
    private val width: Int, private val height: Int, private val samples: ByteArray,
    private val chroma: ByteArray
) {
    companion object {
        private const val COLS = 96
        private fun x(i: Int, w: Int) = (2 * i + 1) * w / (2 * COLS)

        private fun gray(color: Int): Byte =
            (((color shr 16 and 255) * 3 + (color shr 8 and 255) * 6 + (color and 255)) / 10 - 128).toByte()

        // Four bits each for red-green and blue-green. Compare with a one-bin
        // tolerance to avoid refreshing on compression noise at a bin boundary.
        private fun chroma(color: Int): Byte {
            val offset = 256 - (color shr 8 and 255)
            val r = ((color shr 16 and 255) + offset) shr 5
            val b = ((color and 255) + offset) shr 5
            return (r * 16 + b).toByte()
        }

        private fun recolored(a: Byte, b: Byte) = a != b &&
            (abs((a.toInt() and 15) - (b.toInt() and 15)) > 1 ||
                abs((a.toInt() and 240) - (b.toInt() and 240)) > 16)

        fun columns(width: Int, height: Int, area: ReadingArea? = null, column: (Int) -> IntArray): ReadingProbe {
            val values = ByteArray(COLS * height)
            val colors = ByteArray(values.size)
            val bounds = area?.scaled(width, height)
            for (i in 0 until COLS) {
                val px = x(i, width)
                val inside = bounds != null && px in bounds.left until bounds.right
                if (area?.exclude == false && !inside) continue
                val pixels = column(px)
                for (j in 0 until height) {
                    if (area != null && (inside && j in bounds.top until bounds.bottom) == area.exclude) continue
                    values[j * COLS + i] = gray(pixels[j])
                    colors[j * COLS + i] = chroma(pixels[j])
                }
            }
            return ReadingProbe(width, height, values, colors)
        }

        fun sample(width: Int, height: Int, row: (Int) -> IntArray): ReadingProbe {
            val values = ByteArray(COLS * height)
            val colors = ByteArray(values.size)
            for (j in 0 until height) {
                val pixels = row(j)
                for (i in 0 until COLS) {
                    val pixel = pixels[x(i, width)]
                    values[j * COLS + i] = gray(pixel)
                    colors[j * COLS + i] = chroma(pixel)
                }
            }
            return ReadingProbe(width, height, values, colors)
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
                cost += if (recolored(chroma[k], next.chroma[k + delta])) 255
                        else abs(samples[k] - next.samples[k + delta])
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

    /** Bounding box in capture pixels, only requested after a local change settles. */
    fun changedBox(other: ReadingProbe): RegionText? {
        if (width != other.width || height != other.height) return null
        var l = width
        var r = -1
        var t = height
        var b = -1
        for (k in samples.indices step stride()) {
            if (abs(samples[k] - other.samples[k]) < 12 && !recolored(chroma[k], other.chroma[k])) continue
            val y = k / COLS
            if (y < height / 26 || y >= height - height / 26) continue
            val px = x(k % COLS, width)
            l = minOf(l, px)
            r = maxOf(r, px)
            t = minOf(t, y)
            b = y
        }
        return if (r < l) null else RegionText("", l, t, r + 1, b + 1)
    }

    private fun stride() = when {
        height < 800 -> 1
        height < 1800 -> 5
        else -> 7
    }

    fun differs(other: ReadingProbe, ignore: List<RegionText> = emptyList(),
                wide: Boolean = false, inside: List<RegionText>? = null): Boolean {
        if (width != other.width || height != other.height) return true
        var changed = 0
        var firstRow = -1
        var firstColumn = COLS
        var lastColumn = 0
        // Coprime to COLS so narrow labels are not permanently between samples.
        val stride = stride()
        // Two distant animated icons can span the whole display. Require actual
        // movement in separated bands as well as enough changed screen area.
        val bands = if (wide) IntArray(12) else null
        val sampleCount = samples.size / stride
        val bandThreshold = maxOf(6, sampleCount / 600)
        var firstBand = -1
        var lastBand = -1
        for (k in samples.indices step stride) {
            if (abs(samples[k] - other.samples[k]) < 12 && !recolored(chroma[k], other.chroma[k])) continue
            val j = k / COLS
            val px = x(k % COLS, width)
            val py = j
            if (py < height / 26 || py >= height - height / 26) continue
            if (ignore.any { px in it.left..it.right && py in it.top..it.bottom }) continue
            if (inside != null && inside.none { px in it.left..it.right && py in it.top..it.bottom }) continue
            if (firstRow < 0) firstRow = j
            // Short edits may occupy only a few probe columns. A blinking caret
            // or horizontal rule alone should never invalidate the whole page.
            firstColumn = minOf(firstColumn, k % COLS)
            lastColumn = maxOf(lastColumn, k % COLS)
            changed++
            if (bands != null) {
                val band = j * bands.size / height
                if (++bands[band] == bandThreshold) {
                    if (firstBand < 0) firstBand = band
                    lastBand = band
                }
                if (lastBand - firstBand >= 4 && changed >= sampleCount / 80 && lastColumn - firstColumn >= 2) return true
            } else if (j - firstRow >= 3 && lastColumn - firstColumn >= 2 &&
                (changed >= 32 || (changed >= 12 && j - firstRow >= 7))) return true
        }
        return false
    }
}

/** During full-display projection, removing a label is itself a screen change.
 * Keep labels in place while a local animation is moving. A stable edit still
 * needs a fresh original frame, even when the compositor stops sending frames. */
internal class CoverMotion(
    private var baseline: ReadingProbe, private val masks: List<RegionText>, shownAt: Long
) {
    private val settleUntil = shownAt + 450
    private var candidate: ReadingProbe? = null
    private var since = 0L

    /** Never blank the whole screen just to inspect a change outside existing translations. */
    suspend fun shouldHide(frame: ReadingProbe?, now: Long,
                           hasNewText: suspend (RegionText) -> Boolean): Boolean {
        if (!refresh(frame, now)) return false
        val stable = frame ?: candidate ?: return true
        if (baseline.differs(stable, wide = true) || baseline.differs(stable, inside = masks)) return true
        val box = baseline.changedBox(stable) ?: return true
        if (hasNewText(box)) return true
        baseline = stable
        candidate = null
        return false
    }

    fun uncovered(row: RegionText) = masks.none {
        row.left < it.right && it.left < row.right && row.top < it.bottom && it.top < row.bottom
    }

    fun refresh(frame: ReadingProbe?, now: Long): Boolean {
        if (frame != null) {
            val ignore = if (now < settleUntil) masks else emptyList()
            if (!baseline.differs(frame, ignore)) {
                if (ignore.isNotEmpty()) baseline = frame
                candidate = null
                return false
            }
            if (baseline.differs(frame, ignore, wide = true)) return true
            if (candidate?.differs(frame, ignore) != false) {
                candidate = frame
                since = now
            }
        }
        return candidate != null && now - since >= 650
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
        frame != null && reference?.differs(frame, masks, wide = true) == true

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
