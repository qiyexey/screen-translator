package com.hunter.screentranslator.util

/** Only stable, uncovered frames are indexed. No screenshot survives the scan. */
internal class ReadingDelta(
    private val width: Int, private val height: Int, private val language: String,
    private val hashes: LongArray
) {
    companion object {
        private const val STEP = 32

        fun capture(width: Int, height: Int, language: String, read: (Int, Int, IntArray) -> Unit): ReadingDelta {
            val pixels = IntArray(width * STEP)
            val hashes = LongArray((height + STEP - 1) / STEP) { i ->
                val top = i * STEP
                val rows = minOf(STEP, height - top)
                read(top, rows, pixels)
                var hash = -3750763034362895579L
                for (j in 0 until width * rows) hash = (hash xor pixels[j].toLong()) * 1099511628211L
                hash
            }
            return ReadingDelta(width, height, language, hashes)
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

    fun unchanged(old: ReadingDelta?, top: Int, bottom: Int): Boolean =
        old != null && width == old.width && height == old.height && language == old.language &&
            top >= 0 && bottom in (top + 1)..height &&
            (top / STEP..(bottom - 1) / STEP).all { hashes[it] == old.hashes[it] }
}
