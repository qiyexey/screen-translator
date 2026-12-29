package com.hunter.screentranslator.util

/** Locate white-on-dark paragraphs independently of text found elsewhere on the page. */
internal data class DarkTextPanel(val box: RegionText, val bands: List<IntRange>) {
    fun missing(rows: List<RegionText>): Boolean {
        val found = bands.count { band ->
            val mid = (band.first + band.last) / 2
            rows.any { row ->
                mid in row.top until row.bottom && row.left < box.right && row.right > box.left &&
                    row.text.count { it in 'A'..'Z' || it in 'a'..'z' } >= 4
            }
        }
        return found + 2 <= bands.size
    }

    fun supplement(rows: List<RegionText>, extra: List<RegionText>): List<RegionText> {
        val result = rows.toMutableList()
        for (line in extra) {
            if (line.left < box.left || line.top < box.top || line.right > box.right || line.bottom > box.bottom) continue
            val words = line.text.split(' ').count { s -> s.count { it in 'A'..'Z' || it in 'a'..'z' } >= 2 }
            if (words < 2 || bands.none { (it.first + it.last) / 2 in line.top until line.bottom }) continue
            val duplicates = result.filter { it.substantialOverlap(line) }
            if (duplicates.any { it.text.count(Char::isLetter) >= 4 } ||
                duplicates.any { it.text.any { ch -> ch.isLetter() && ch.code > 127 } }) continue
            result.removeAll(duplicates.toSet())
            result.add(line)
        }
        return result.sortedWith(compareBy({ it.top }, { it.left }))
    }

    companion object {
        fun detect(width: Int, height: Int, row: (Int) -> IntArray): List<DarkTextPanel> {
            if (width < 180 || height < 64) return emptyList()
            val step = maxOf(1, height / 900)
            val dx = maxOf(1, width / 600)
            val panels = mutableListOf<DarkTextPanel>()
            val bands = mutableListOf<IntRange>()
            var start = -1
            var last = -1
            var left = width
            var right = 0
            var gap = 0
            var flatRows = 0
            fun finish() {
                val usable = bands.filter { it.last - it.first + 1 in 4..minOf(90, width / 10) }
                if (start >= 0 && last - start >= 50 && usable.size >= 3 && flatRows * step * 12 >= last - start) {
                    val box = RegionText("", left, start, right, minOf(height, last + step))
                    panels.add(DarkTextPanel(box, usable))
                }
                start = -1
                left = width
                right = 0
                gap = 0
                flatRows = 0
                bands.clear()
            }
            for (y in 0 until height step step) {
                val pixels = row(y)
                var dark = 0
                var neutral = 0
                var first = width
                var end = 0
                for (x in 0 until width step dx) {
                    val p = pixels[x]
                    val r = p shr 16 and 255
                    val g = p shr 8 and 255
                    val b = p and 255
                    if (r + g + b < 350) {
                        if (maxOf(r, g, b) < 85 && maxOf(r, g, b) - minOf(r, g, b) < 18) neutral++
                        dark++
                        first = minOf(first, x)
                        end = x
                    }
                }
                if (dark * dx * 100 < width * 34) {
                    gap += step
                    if (start >= 0 && gap > maxOf(4, width / 60)) finish()
                    continue
                }
                if (start < 0) start = y
                last = y
                gap = 0
                left = minOf(left, first)
                right = maxOf(right, minOf(width, end + dx))
                var runs = 0
                var wasLight = false
                for (x in first..end step dx) {
                    val p = pixels[x]
                    val light = minOf(p shr 16 and 255, p shr 8 and 255, p and 255) > 125
                    if (light && !wasLight) runs++
                    wasLight = light
                }
                if (runs < 3 && neutral * dx * 4 >= (end - first) * 3) flatRows++
                if (runs < 7) continue
                val previous = bands.lastOrNull()
                if (previous != null && y <= previous.last + step + 1) {
                    bands[bands.lastIndex] = previous.first..minOf(height - 1, y + step - 1)
                } else bands.add(y..minOf(height - 1, y + step - 1))
            }
            finish()
            return panels.sortedByDescending { it.bands.size }.take(2)
        }

        fun invert(pixel: Int): Int {
            val white = minOf(pixel shr 16 and 255, pixel shr 8 and 255, pixel and 255)
            val gray = (255 - (white - 64) * 255 / 155).coerceIn(0, 255)
            return -0x1000000 or (gray * 0x010101)
        }
    }
}
