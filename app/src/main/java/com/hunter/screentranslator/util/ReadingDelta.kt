package com.hunter.screentranslator.util

/** Only stable, uncovered frames are indexed. No screenshot survives the scan. */
internal class ReadingDelta(
    private val width: Int, private val height: Int, private val language: String,
    private val hashes: LongArray, private val tiles: LongArray
) {
    companion object {
        private const val STEP = 32

        fun capture(width: Int, height: Int, language: String, read: (Int, Int, IntArray) -> Unit): ReadingDelta {
            val pixels = IntArray(width * STEP)
            val cols = (width + STEP - 1) / STEP
            val bands = (height + STEP - 1) / STEP
            val tiles = LongArray(cols * bands) { -3750763034362895579L }
            val hashes = LongArray(bands) { i ->
                val top = i * STEP
                val rows = minOf(STEP, height - top)
                read(top, rows, pixels)
                var hash = -3750763034362895579L
                for (x in 0 until cols) {
                    val index = i * cols + x
                    var tile = tiles[index]
                    val left = x * STEP
                    val right = minOf(left + STEP, width)
                    for (y in 0 until rows) {
                        val offset = y * width
                        for (j in left until right) tile = (tile xor pixels[offset + j].toLong()) * 1099511628211L
                    }
                    tiles[index] = tile
                    hash = (hash xor tile) * 1099511628211L
                }
                hash
            }
            return ReadingDelta(width, height, language, hashes, tiles)
        }
    }

    /** Null requests a full scan. Keep seams outside existing lines, including tall headings. */
    fun changes(old: ReadingDelta?, lines: List<IntRange>): List<IntRange>? {
        if (old == null || width != old.width || height != old.height || language != old.language) return null
        val bands = mutableListOf<IntRange>()
        for (i in hashes.indices) {
            if (old.hashes[i] == hashes[i]) continue
            var top = maxOf(0, (i - 1) * STEP)
            var end = minOf(height, (i + 2) * STEP)
            do {
                val before = end - top
                for (line in lines) {
                    if (line.first < end && line.last >= top) {
                        top = minOf(top, line.first.coerceAtLeast(0))
                        end = maxOf(end, (line.last + 1).coerceAtMost(height))
                    }
                }
            } while (before != end - top)
            if (bands.isNotEmpty() && top <= bands.last().last + 129) {
                top = minOf(top, bands.last().first)
                end = maxOf(end, bands.removeAt(bands.lastIndex).last + 1)
            }
            bands.add(top until end)
            if (bands.size > 3 || bands.sumOf { it.last - it.first + 1 + 128 } > height * 0.68) return null
        }
        return bands
    }

    /** Compare the complete label and its edges, independent of animations elsewhere in the band. */
    fun sameLabel(old: ReadingDelta?, box: RegionText): Boolean {
        if (old == null || width != old.width || height != old.height || language != old.language ||
            box.left < 0 || box.top < 0 || box.right > width || box.bottom > height ||
            box.left >= box.right || box.top >= box.bottom) return false
        val cols = (width + STEP - 1) / STEP
        for (y in maxOf(0, box.top - 2) / STEP..minOf(height - 1, box.bottom + 1) / STEP) {
            for (x in maxOf(0, box.left - 2) / STEP..minOf(width - 1, box.right + 1) / STEP) {
                val i = y * cols + x
                if (tiles[i] != old.tiles[i]) return false
            }
        }
        return true
    }

    fun unchanged(old: ReadingDelta?, top: Int, bottom: Int): Boolean =
        old != null && width == old.width && height == old.height && language == old.language &&
            top >= 0 && bottom in (top + 1)..height &&
            (top / STEP..(bottom - 1) / STEP).all { hashes[it] == old.hashes[it] }
}
