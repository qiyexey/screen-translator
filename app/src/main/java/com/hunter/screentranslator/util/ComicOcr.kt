package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.hunter.screentranslator.util.OcrEngine.Line
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** A comic page is the only place where we remount upright, vertical glyphs for a second read. */
internal object ComicOcr {
    // Avoid the multi-pass book pipeline on ordinary photos, web cards and menus.
    suspend fun liveBalloons(frame: Bitmap, source: String): List<Line>? {
        if (frame.width < 260 || frame.height < frame.width || source !in listOf("ja", "auto")) return null
        val factor = minOf(1f, 850f / frame.width, 1750f / frame.height)
        val w = (frame.width * factor).roundToInt()
        val h = (frame.height * factor).roundToInt()
        if (w < 260 || h < 300) return null
        val page = Bitmap.createScaledBitmap(frame, w, h, true)
        try {
            val pixels = IntArray(w * h)
            page.getPixels(pixels, 0, w, 0, 0, w, h)
            var colored = 0
            var light = 0
            for (i in pixels.indices step 17) {
                val r = pixels[i] shr 16 and 255
                val g = pixels[i] shr 8 and 255
                val b = pixels[i] and 255
                if (maxOf(r, g, b) - minOf(r, g, b) > 36) colored++
                if (minOf(r, g, b) >= 210) light++
            }
            if (colored * 17 > pixels.size / 6 || light * 17 < pixels.size / 8) return null
            val content = ComicPanel.content(w, h, pixels)
            val balloons = ComicPanel.detect(w, h, pixels, content)
            if (balloons.size < 2) return null
            val lines = smallPrint(page, source, false, pixels, content, balloons) ?: return null
            return lines.map { line ->
                val r = line.box
                Line(line.text, Rect(r.left * frame.width / w, r.top * frame.height / h,
                    r.right * frame.width / w, r.bottom * frame.height / h))
            }
        } finally {
            if (page !== frame) page.recycle()
        }
    }

    suspend fun read(frame: Bitmap, source: String, strict: Boolean = false): List<Line> {
        if (source in listOf("auto", "ja") && frame.width in 260..950 &&
            frame.height in 300..2400 && frame.height >= frame.width) {
            val pixels = IntArray(frame.width * frame.height)
            frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
            val page = ComicPanel.content(frame.width, frame.height, pixels)
            val balloons = ComicPanel.detect(frame.width, frame.height, pixels, page)
            if (balloons.size >= 2) {
                val small = smallPrint(frame, source, strict, pixels, page, balloons)
                if (small != null) return small
            }
        }
        return standard(frame, source, strict)
    }

    private suspend fun standard(frame: Bitmap, source: String, strict: Boolean): List<Line> {
        val rows = OcrEngine.recognizeFor(frame, source, OcrEngine.Script.JAPANESE, strict, splitColumns = true)
        if (rows.size !in 1..300 || source !in listOf("ja", "auto", "zh", "zh-TW")) return rows
        val japanese = source == "ja" || source == "auto" && rows.any { line -> line.text.any { it in 'ぁ'..'ヺ' } }
        if (!japanese && source == "auto") return rows
        val script = if (japanese) "ja" else source
        val result = rows.toMutableList()
        recoverMargins(frame, result)
        val candidates = prepare(frame, result)
        if (candidates.isEmpty()) return rows
        for (batch in candidates.chunked(16)) {
            currentCoroutineContext().ensureActive()
            val reads = listOf(30, 36, 44).map { size -> readSheet(frame, batch, script, size) }
            for ((i, entry) in batch.withIndex()) {
                val options = reads.mapNotNull { it[i] }.map { it.drop(entry.skip) }
                val old = result[entry.index]
                val text = ComicProof.choose(old.text, options, entry.cells.size - entry.skip)
                result[entry.index] = old.copy(text = text)
            }
        }
        return result.filter { it.text.isNotBlank() }
    }

    private fun ComicPanel.Box.rect() = Rect(l, t, r, b)

    private suspend fun smallPrint(frame: Bitmap, source: String, strict: Boolean, pixels: IntArray,
        page: ComicPanel.Box, balloons: List<ComicPanel.Balloon>): List<Line>? {
        val scale = minOf(2f, 1700f / page.w, 2600f / page.h)
        val w = (page.w * scale).roundToInt()
        val h = (page.h * scale).roundToInt()
        val large = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(large).drawBitmap(frame, page.rect(), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val rows = try {
            withContext(NonCancellable) { standard(large, source, strict) }
        } finally { large.recycle() }
        currentCoroutineContext().ensureActive()
        if (source == "auto" && rows.none { line -> line.text.any { it in 'ぁ'..'ヺ' } }) return null
        val scaled = rows.map { row ->
            val box = row.box
            Line(row.text, Rect(box.left * page.w / w, page.t + box.top * page.h / h,
                (box.right * page.w + w - 1) / w, page.t + (box.bottom * page.h + h - 1) / h))
        }
        val strips = balloons.mapIndexedNotNull { i, balloon ->
            val spans = balloon.columns
            val pitch = if (spans.size == 1) spans[0].w * 1.17f else
                (spans.first().l + spans.first().r - spans.last().l - spans.last().r) * .39f / (spans.size - 1)
            val cells = spans.flatMap { c -> ComicPanel.cells(c, pixels, frame.width, pitch) }
            if (cells.size !in 2..36) null else Strip(i, cells.map { it.rect() },
                orientations = cells.map { ComicPanel.sideways(it, pixels, frame.width) })
        }.take(48)
        val pending = scaled.toMutableList()
        val answer = mutableListOf<Line>()
        val widths = strips.map { strip -> balloons[strip.index].columns.maxOf { it.w } }.sorted()
        val normal = widths.getOrNull(widths.size / 2) ?: 0
        for (batch in strips.chunked(14)) {
            currentCoroutineContext().ensureActive()
            // A narrow white gutter separates touching kana. Keep one pass unfiltered
            // so thin strokes and small voicing marks still have a vote.
            val reads = listOf(26 to 3, 36 to 1, 44 to 2, 44 to 0).map { (size, pad) ->
                currentCoroutineContext().ensureActive()
                readSheet(frame, batch, "ja", size, pad)
            }
            for ((j, strip) in batch.withIndex()) {
                val balloon = balloons[strip.index]
                val columns = balloon.columns
                val area = columns.first().rect()
                columns.forEach { area.union(it.rect()) }
                val overlap = pending.filter { row ->
                    area.contains(row.box.centerX(), row.box.centerY()) ||
                        (row.box.top < area.bottom && row.box.bottom > area.top && row.box.centerX() in area.left..area.right &&
                            row.box.height() > area.height() * 1.5f)
                }
                val old = overlap.sortedByDescending { it.box.centerX() }.joinToString("") { it.text }
                val votes = reads.mapNotNull { it[j] }
                if (old.isEmpty() && votes.count { text -> text.any { it in 'ぁ'..'ヺ' || it in '一'..'鿿' } } < 2) continue
                val value = ComicProof.balloon(old, votes, strip.cells.size)
                if (value.none(Char::isLetter)) continue
                pending.removeAll(overlap.toSet())
                val strokes = columns.map { it.rect() }.toMutableList()
                val em = columns.maxOf { it.w }.coerceAtLeast(11)
                val erase = Rect(area)
                if (value.any { it in '一'..'鿿' }) {
                    frame.smallReading(strokes.first(), em)?.let { note ->
                        if (note.right < balloon.paper.r) {
                            strokes.add(note)
                            erase.union(note)
                        }
                    }
                }
                erase.inset(-em / 2, -em / 2)
                if (!erase.intersect(0, 0, frame.width, frame.height)) continue
                val paper = balloon.paper
                val roomX = minOf(area.left - paper.l, paper.r - area.right, em * 2)
                val roomY = minOf(area.top - paper.t, paper.b - area.bottom, em)
                val rect = RegionText(value, area.left, area.top, area.right, area.bottom)
                // The faint outer edge of a source glyph may be inside the future clear
                // mask. Only ignore ink that will actually disappear when the page is drawn.
                val cleared = lazy(LazyThreadSafetyMode.NONE) { frame.erasure(erase, strokes, em, -1) }
                val fit = ComicLayout.fitBubble(rect, roomX to roomY, em, true) { x, y ->
                    pixels[y * frame.width + x] and 255 > 205 ||
                        erase.contains(x, y) && cleared.value?.get((y - erase.top) * erase.width() + x - erase.left) == -1
                }
                val box = Rect(fit.left, fit.top, fit.right, fit.bottom)
                val emphasis = widths.size >= 4 && em > normal * 1.35f
                answer.add(Line(value, box, OcrEngine.Bubble(erase, em, true, emphasis, strokes, -1)))
            }
        }
        if (answer.isEmpty()) return null
        val remaining = pending.filter { row ->
            row.box.width() >= 6 && row.box.height() >= 7 && row.text.any(Char::isLetter) &&
                !(row.box.height() > row.box.width() * 20 &&
                    (row.box.right > page.w * .96f || row.box.left < page.w * .04f))
        }
        return (answer + remaining).sortedBy { it.box.top }
    }

    /** A short, last vertical column (e.g. an age) can be missing entirely.
     * Only probe immediately to the left on white paper, aligned with the column top.
     * Blank proposals never leave this method's pipeline without a fresh OCR consensus. */
    private fun recoverMargins(frame: Bitmap, rows: MutableList<Line>) {
        val seeds = rows.filter { it.box.width() in 16..72 && it.box.height() >= 3 * it.box.width() &&
            it.text.any { c -> c in '一'..'鿿' } }
        for (seed in seeds.take(40)) {
            val b = seed.box
            val em = b.width()
            val top = b.top - em / 5
            val right = b.left - 1
            val left = b.left - em * 7 / 4
            val h = minOf(frame.height - top, em * 5)
            if (left < 0 || top < 0 || h < em * 3 || right > frame.width) continue
            val patch = Rect(left, top, right, top + h)
            if (rows.any { Rect.intersects(it.box, patch) }) continue
            val w = patch.width()
            val data = IntArray(w * h)
            frame.getPixels(data, 0, w, left, top, w, h)
            fun dark(x: Int, y: Int) = (data[y * w + x] and 255) < 155
            val hits = (0 until w).filter { x -> (0 until em * 3 / 2).count { y -> dark(x, y) } >= 2 }
            if (hits.isEmpty()) continue
            val x0 = hits.first()
            val x1 = hits.last() + 1
            if (x0 < 2 || x1 > w - 2 || x1 - x0 !in em * 2 / 3..em * 6 / 5) continue
            val trace = IntArray(h) { y -> (x0 until x1).count { x -> dark(x, y) } }
            val start = trace.indexOfFirst { it > 0 }
            if (start !in 1..em / 2) continue
            var last = start
            for (y in start until h) {
                if (y - last > em / 2) break
                if (trace[y] > 0) last = y
            }
            if (last - start !in em * 3 / 2..em * 4 || last >= h - em / 2) continue
            val proposal = Rect(left + x0 - 1, top + start - 1, left + x1 + 1, top + last + 2)
            rows.add(Line("", proposal))
        }
    }

    private data class Strip(val index: Int, val cells: List<Rect>, val skip: Int = 0,
        val orientations: List<Boolean> = emptyList())
    private fun prepare(frame: Bitmap, rows: List<Line>): List<Strip> {
        val bounds = Rect(0, 0, frame.width, frame.height)
        val columns = rows.map { it.box }.filter { it.width() in 12..96 && it.height() > it.width() * 1.6 }
        val median = columns.map { it.width() }.sorted().getOrNull(columns.size / 2) ?: 0
        val strips = mutableListOf<Strip>()
        for ((index, line) in rows.withIndex()) {
            val box = line.box
            if (!bounds.contains(box) || line.text.isNotEmpty() && (line.text.length !in 2..32 ||
                line.text.none { it in 'ぁ'..'ヺ' || it in '一'..'鿿' })) continue
            if (box.width() in maxOf(12, median * 2 / 3)..96 &&
                box.height() in box.width() * 17 / 10..minOf(1100, 20 * box.width())) {
                val cells = cells(frame, box, median)
                if (cells.isEmpty()) continue
                if (line.text.isEmpty()) {
                    val preceding = strips.filter {
                        val b = rows[it.index].box
                        it.cells.size in 2..12 && b.left - box.right in 0..box.width() &&
                            kotlin.math.abs(b.top - box.top) < box.width() / 2
                    }.minByOrNull { rows[it.index].box.left } ?: continue
                    val prefix = preceding.cells.takeLast(4)
                    strips.add(Strip(index, prefix + cells, prefix.size))
                } else strips.add(Strip(index, cells))
            } else if (box.height() in 10..40 && box.width() in box.height() * 2..box.height() * 17 &&
                line.text.any { it in '一'..'鿿' }) {
                val rect = Rect(box)
                rect.inset(-box.height()/5, -box.height()/7)
                if (rect.intersect(bounds)) strips.add(Strip(index, listOf(rect)))
            }
            if (strips.size >= 48) break
        }
        return strips
    }

    private fun cells(frame: Bitmap, box: Rect, median: Int): List<Rect> {
        val w = box.width()
        val h = box.height()
        val data = IntArray(w * h)
        frame.getPixels(data, 0, w, box.left, box.top, w, h)
        if (data.count { (it and 255) > 210 } < data.size * .38f) return emptyList()
        val ink = IntArray(h) { y -> (0 until w).count { (data[y * w + it] and 255) < 160 } }
        val pitch = median.coerceIn((w * .85f).roundToInt(), (w * 1.25f).roundToInt())
        val cuts = ComicProof.cuts(ink, pitch) ?: return emptyList()
        val pad = minOf(3, w / 9)
        return cuts.zipWithNext { a, b ->
            Rect(maxOf(0, box.left - pad), box.top + a, minOf(frame.width, box.right + pad), box.top + b)
        }
    }

    /** Keep each output tied to its original slot, even if the OCR engine skips a row. */
    private suspend fun readSheet(frame: Bitmap, entries: List<Strip>, source: String,
        size: Int, pad: Int = 0): Map<Int, String> {
        val pitch = size * 2
        fun width(cells: List<Rect>) = if (cells.size > 1) cells.size * size
            else size * cells[0].width() / cells[0].height()
        val sheet = Bitmap.createBitmap(entries.maxOf { width(it.cells) } + pitch, entries.size * pitch, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(-1)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (pad > 0) {
            val a = 1.55f
            val b = (1 - a) * 135 + 20
            paint.colorFilter = ColorMatrixColorFilter(floatArrayOf(
                a, 0f, 0f, 0f, b, 0f, a, 0f, 0f, b, 0f, 0f, a, 0f, b, 0f, 0f, 0f, 1f, 0f
            ))
        }
        for ((i, entry) in entries.withIndex()) {
            val y = i * pitch + size / 2
            val advance = width(entry.cells) / entry.cells.size
            for ((j, src) in entry.cells.withIndex()) {
                val x = size + j * advance
                val rotate = entry.orientations.getOrNull(j) == true
                if (rotate) {
                    canvas.save()
                    canvas.rotate(-90f, x + advance / 2f, y + size / 2f)
                }
                canvas.drawBitmap(frame, src, Rect(x + pad / 2, y + pad, x + advance - pad / 2, y + size - pad), paint)
                if (rotate) canvas.restore()
            }
        }
        val refined = try {
            withContext(NonCancellable) { OcrEngine.recognizeFor(sheet, source) }
        } finally {
            sheet.recycle()
        }
        return refined.filter { it.box.height() < pitch }.groupBy { it.box.centerY() / pitch }
            .mapValues { (_, parts) -> parts.sortedBy { it.box.left }.joinToString("") { it.text }.filterNot(Char::isWhitespace) }
    }
}
