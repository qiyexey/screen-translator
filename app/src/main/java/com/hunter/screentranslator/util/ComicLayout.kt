package com.hunter.screentranslator.util

import kotlin.math.abs

/** Group OCR fragments conservatively. A contrasting divider through the gutter vetoes a join. */
internal object ComicLayout {
    private val RegionText.w get() = right - left
    private val RegionText.h get() = bottom - top
    private val RegionText.cx get() = (left + right) / 2
    private val RegionText.cy get() = (top + bottom) / 2
    private fun RegionText.tall() = h > w * 1.35
    private fun RegionText.glyph() = text.length == 1 && text[0].code >= 0x3000 && h >= w * .65
    private fun RegionText.overlaps(b: RegionText) =
        left < b.right && right > b.left && top < b.bottom && bottom > b.top
    private fun union(a: RegionText, b: RegionText) = RegionText("", minOf(a.left, b.left),
        minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))

    /** Neighbours can both grow, so reserve half the gap along their widest separation. */
    fun room(row: RegionText, rows: List<RegionText>, width: Int, height: Int, em: Int): Pair<Int, Int> {
        var dx = minOf(row.left, width - row.right, em * 3, 192)
        var dy = minOf(row.top, height - row.bottom, em * 3, 192)
        for (other in rows) {
            if (other === row) continue
            val x = maxOf(row.left - other.right, other.left - row.right)
            val y = maxOf(row.top - other.bottom, other.top - row.bottom)
            if (x >= y) dx = minOf(dx, x / 2) else dy = minOf(dy, y / 2)
        }
        return dx.coerceAtLeast(0) to dy.coerceAtLeast(0)
    }

    /** Check every added strip, including the corners. Stop at a stroke or a change of paper. */
    fun fitBubble(
        row: RegionText, room: Pair<Int, Int>, em: Int, vertical: Boolean, clear: (Int, Int) -> Boolean
    ): RegionText {
        var dx = 0
        var dy = 0
        var wider = true
        var taller = true
        while (wider || taller) {
            val growX = wider && (!taller || if (vertical) (row.w + dx * 2) * 4 < row.h + dy * 2
                else row.w + dx * 2 < (row.h + dy * 2) * 2)
            if (growX) {
                wider = dx < room.first && (row.top - dy until row.bottom + dy).all {
                    clear(row.left - dx - 1, it) && clear(row.right + dx, it)
                }
                if (wider) dx++
            } else {
                taller = dy < room.second && (row.left - dx until row.right + dx).all {
                    clear(it, row.top - dy - 1) && clear(it, row.bottom + dy)
                }
                if (taller) dy++
            }
        }
        val inset = maxOf(2, em / 4)
        dx = (dx - inset).coerceAtLeast(0)
        dy = (dy - inset).coerceAtLeast(0)
        return row.copy(left = row.left - dx, top = row.top - dy, right = row.right + dx, bottom = row.bottom + dy)
    }

    /** A small kana line along the right shoulder of a column is its pronunciation. */
    fun ruby(r: RegionText, base: RegionText): Boolean {
        if (r === base || r.text.none { it in 'ぁ'..'ヺ' } || base.text.none { it in '一'..'鿿' }) return false
        return if (base.tall()) {
            r.tall() && r.w * 100 <= base.w * 62 && r.left - base.right in -base.w / 3..base.w / 3 &&
                r.top >= base.top - base.w / 2 && r.bottom <= base.bottom + base.w / 2
        } else {
            !r.tall() && r.h * 100 <= base.h * 62 && base.top - r.bottom in -base.h / 3..base.h / 3 &&
                r.left >= base.left - base.h / 2 && r.right <= base.right + base.h / 2
        }
    }

    fun group(input: List<RegionText>, width: Int, height: Int, pixel: (Int, Int) -> Int): List<RegionText> {
        val valid = input.filter { it.text.isNotBlank() && it.w > 0 && it.h > 0 &&
            it.left >= 0 && it.top >= 0 && it.right <= width && it.bottom <= height }
        if (valid.size > 500) return valid
        fun samples(r: RegionText) = IntArray(81) { i ->
            pixel(r.left + (r.w - 1) * (i % 9) / 8, r.top + (r.h - 1) * (i / 9) / 8)
        }
        val rows = valid.filterNot { r ->
            valid.any { ruby(r, it) } || run {
                // SFX printed on the artwork have no balloon paper. Keep short dialogue on flat paper.
                val letters = r.text.filter(Char::isLetter)
                if (letters.length !in 2..9 || !letters.all { it in 'ァ'..'ヺ' || it in "ーッ" || it in 'A'..'Z' }) false
                else {
                    val colors = samples(r)
                    val bg = OverlayInk.median(colors)
                    val compact = !r.tall() && r.w < 2 * r.h && letters.length >= 3
                    colors.count { OverlayInk.distance(it, bg) <= 22 } < if (compact) 53 else 35
                }
            }
        }
        // Estimate each balloon's paper instead of assuming that every gutter is white.
        val backgrounds = mutableMapOf<RegionText, Int>()
        fun paper(r: RegionText) = backgrounds.getOrPut(r) {
            val colors = samples(r)
            if (colors.count { OverlayInk.distance(it, -1) < 12 } >= 28) -1 else OverlayInk.median(colors)
        }
        fun clear(a: RegionText, b: RegionText, across: Boolean): Boolean {
            val start = if (across) minOf(a.right, b.right) else minOf(a.bottom, b.bottom)
            val end = if (across) maxOf(a.left, b.left) else maxOf(a.top, b.top)
            val lo = if (across) maxOf(a.top, b.top) else maxOf(a.left, b.left)
            val hi = if (across) minOf(a.bottom, b.bottom) else minOf(a.right, b.right)
            if (hi <= lo) return false
            val background = paper(a)
            if (OverlayInk.distance(background, paper(b)) > 42) return false
            for (p in start until end) {
                var different = 0
                for (k in 1..13) {
                    val q = lo + (hi - lo) * k / 14
                    val color = if (across) pixel(p, q) else pixel(q, p)
                    if (OverlayInk.distance(background, color) > 56) different++
                }
                if (different >= 9) return false
            }
            return true
        }
        // First reconstruct individual vertical columns reported one character at a time.
        val columns = mutableListOf<RegionText>()
        for (r in rows.sortedBy { it.top }) {
            val above = if (r.glyph()) columns.indexOfLast { a ->
                (a.glyph() || a.tall()) && abs(a.cx - r.cx) <= r.w / 3 &&
                    r.top - a.bottom in 0..r.h / 2 && clear(a, r, false)
            } else -1
            if (above < 0) columns.add(r) else {
                val a = columns[above]
                columns[above] = union(a, r).copy(text = a.text + r.text)
            }
        }
        val output = mutableListOf<RegionText>()
        val remaining = columns.sortedWith(compareBy<RegionText> { it.top }.thenByDescending { it.right }).toMutableList()
        while (remaining.isNotEmpty()) {
            val first = remaining.removeAt(0)
            val vertical = first.tall()
            val em = if (vertical) first.w else first.h
            val members = mutableListOf(first)
            var box = first
            while (members.size < 10) {
                val next = remaining.filter { r ->
                    val size = if (vertical) r.w else r.h
                    if (r.tall() != vertical || size !in em / 2..em * 3 / 2) return@filter false
                    val gap = if (vertical) maxOf(box.left - r.right, r.left - box.right)
                        else r.top - box.bottom
                    if (gap !in -em / 6..em * 3 / 4) return@filter false
                    if (!vertical) {
                        val last = members.last()
                        if (last.text.last() in "」』”" && r.text.first() in "「『“") return@filter false
                        // A neck between touching lobes can be unoutlined. Reject a new,
                        // offset text centre after a larger than normal line gap.
                        if (gap > em / 2 && abs(r.cx - last.cx) > em * 2 &&
                            minOf(abs(last.left - r.left), abs(last.right - r.right)) > em) return@filter false
                    }
                    val overlap = if (vertical) minOf(r.bottom, box.bottom) - maxOf(r.top, box.top)
                        else minOf(r.right, box.right) - maxOf(r.left, box.left)
                    val minSpan = if (vertical) minOf(r.h, box.h) else minOf(r.w, box.w)
                    overlap * 2 >= minSpan && clear(box, r, vertical)
                }.minByOrNull { if (vertical) abs(it.cx - box.cx) else it.cy } ?: break
                val expanded = union(box, next)
                val blocked = remaining.any { it !== next && it.overlaps(expanded) } ||
                    output.any { it.overlaps(expanded) }
                if (blocked) break
                members.add(next)
                remaining.remove(next)
                box = expanded
            }
            val ordered = if (vertical) members.sortedByDescending { it.cx } else members.sortedBy { it.top }
            val text = buildString {
                for (line in ordered) {
                    if (isNotEmpty() && last().code < 128 && line.text.first().code < 128) append(' ')
                    append(line.text)
                }
            }
            output.add(box.copy(text = text))
        }
        return output
    }
}
