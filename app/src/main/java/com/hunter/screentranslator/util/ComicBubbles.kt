package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Rect

internal fun comicReadingOrder(rows: List<OcrEngine.Line>, source: String): List<OcrEngine.Line> {
    val japanese = source == "ja" || source == "auto" &&
        rows.any { row -> row.text.any { it in 'ぁ'..'ヺ' } }
    val boxes = rows.map { (text, box) -> RegionText(text, box.left, box.top, box.right, box.bottom) }
    return ComicDialogue.order(boxes, japanese || source == "ar" || source == "he").map(rows::get)
}

/** Shared by the editable image overlay and the full-page reader. All coordinates are image pixels. */
internal fun positionBubbles(bitmap: Bitmap, rows: List<OcrEngine.Line>): List<OcrEngine.Line> {
    if (rows.any { it.bubble != null }) {
        val (fixed, rest) = rows.partition { it.bubble != null }
        return (fixed + positionBubbles(bitmap, rest)).sortedBy { it.box.top }
    }
    val fragments = rows.mapNotNull { (text, box) ->
        val area = Rect(box)
        if (text.isBlank() || !area.intersect(0, 0, bitmap.width, bitmap.height)) null
        else RegionText(text.trim(), area.left, area.top, area.right, area.bottom)
    }
    val grouped = ComicLayout.group(fragments, bitmap.width, bitmap.height, bitmap::getPixel)
    if (fragments.size > 500) return grouped.map { OcrEngine.Line(it.text, it.bounds()) }
    val ruby = fragments.filter { small -> fragments.any { ComicLayout.ruby(small, it) } }
    val body = fragments - ruby.toSet()
    val sizesOnPage = body.map { minOf(it.right - it.left, it.bottom - it.top) }.sorted()
    val normal = sizesOnPage.getOrNull(sizesOnPage.size / 2) ?: 1
    var pixels = IntArray(0)
    return grouped.map { row ->
        val mask = row.bounds()
        val members = body.filter { mask.contains(it.left, it.top, it.right, it.bottom) }
        val sizes = members.map { minOf(it.right - it.left, it.bottom - it.top) }.sorted()
        val ink = bitmap.inkAt(mask)
        val vertical = (members.size > 1 || mask.height() > mask.width() * 1.3f) && members.isNotEmpty() &&
            members.all { it.bottom - it.top > (it.right - it.left) * 1.35f || it.text.length == 1 }
        // A recognizer can report several printed lines as a single rectangle.
        val raw = sizes.getOrNull(sizes.size / 2) ?: minOf(mask.width(), mask.height())
        val type = if (vertical) null else bitmap.sourceType(mask, ink)
        val measured = if (members.size == 1) type?.size else null
        val size = if (measured != null && measured < raw * .7f) measured else raw
        // Share a body size, while retaining distinctive titles and fine print.
        val em = if (size in normal * 3 / 4..normal * 4 / 3) normal else size.coerceAtLeast(1)
        val room = ComicLayout.room(row, grouped, bitmap.width, bitmap.height, em)
        val notes = ruby.filter { small -> members.any { ComicLayout.ruby(small, it) } }
        val strokes = (members + notes).map { part ->
            val line = part.bounds()
            if (vertical && part.text.last() in ".。…") {
                val limit = body.filter { it.top >= part.bottom && it.left < part.right && it.right > part.left }
                    .minOfOrNull { it.top } ?: bitmap.height
                bitmap.includeDots(line, em, limit)
            }
            line
        }.toMutableList()
        val paper = if (mask.width().toLong() * mask.height() <= 350_000) bitmap.bubblePaper(mask, ink) else null
        if (vertical && paper == -1 && notes.isEmpty()) {
            val edge = members.maxBy { it.right }
            if (edge.text.any { it in '一'..'鿿' }) {
                bitmap.smallReading(edge.bounds(), em)?.let { strip ->
                    if (body.none { strip.intersects(it.left, it.top, it.right, it.bottom) }) strokes.add(strip)
                }
            }
        }
        val erase = Rect(mask)
        if (paper != null) {
            strokes.forEach { erase.union(it) }
            erase.inset(-maxOf(4, em / 2), -maxOf(4, em / 2))
            if (!erase.intersect(0, 0, bitmap.width, bitmap.height)) erase.set(mask)
        }
        val stride = mask.width() + 2 * room.first
        val height = mask.height() + 2 * room.second
        val fitted = if (paper != null && stride.toLong() * height <= 600_000) {
            val left = mask.left - room.first
            val top = mask.top - room.second
            if (pixels.size < stride * height) pixels = IntArray(stride * height)
            bitmap.getPixels(pixels, 0, stride, left, top, stride, height)
            // Ignore overhanging ink only when it will actually be removed. A border,
            // decoration or adjacent untranslated letter must still stop growth.
            val cleared = lazy(LazyThreadSafetyMode.NONE) { bitmap.erasure(erase, strokes, em, paper) }
            ComicLayout.fitBubble(row, room, em, vertical) { x, y ->
                OverlayInk.distance(pixels[(y - top) * stride + x - left], paper) <= 24 ||
                    erase.contains(x, y) && cleared.value?.get((y - erase.top) * erase.width() + x - erase.left) == paper
            }
        } else row
        val bold = type?.bold == true && (em > normal || members.size == 1) ||
            vertical && sizesOnPage.size >= 4 && em > normal * 1.35f
        OcrEngine.Line(row.text, fitted.bounds(), OcrEngine.Bubble(erase, em, vertical, bold, strokes, paper))
    }
}

private fun RegionText.bounds() = Rect(left, top, right, bottom)

/** Some phonetic guides are too small to get their own OCR result. Require a narrow
 * run of at least two disconnected marks with white margins on both sides. */
internal fun Bitmap.smallReading(line: Rect, em: Int): Rect? {
    if (em !in 11..80 || line.right + em > width || line.height() < 2 * em) return null
    val h = minOf(em * 8, line.height())
    val pixels = IntArray(em * h)
    getPixels(pixels, 0, em, line.right, line.top, em, h)
    val hits = IntArray(em)
    var top = h
    var last = -1
    var breaks = 0
    for (y in 0 until h) {
        if (last >= 0 && y - last > em / 2) break
        if (last < 0 && y > em / 2) return null
        for (x in 0 until em * 3 / 4) {
            if ((pixels[y * em + x] and 255) > 160) continue
            if (last >= 0 && y > last + 1) breaks++
            hits[x]++
            top = minOf(y, top)
            last = y
        }
    }
    // Do not let one stray pixel at the edge of the main glyph bridge the gutter.
    val left = hits.indexOfFirst { it >= 2 }
    val right = hits.indexOfLast { it >= 2 }
    if (breaks < 1 || left < 1 || right >= em * 2 / 3 || right - left !in em / 5..em / 2 ||
        last - top < em * 2 / 3) return null
    return Rect(line.right + left, line.top + top, line.right + right + 1, line.top + last + 1)
}

/** A vertical ellipsis often continues well below the OCR box. Stop at wide strokes or a gap. */
private fun Bitmap.includeDots(line: Rect, em: Int, limit: Int) {
    val cx = line.centerX()
    val radius = minOf(line.width() / 2, em / 3)
    var last = line.bottom
    var extra = 0
    for (y in line.bottom until minOf(limit, line.bottom + em * 5 / 2)) {
        if (y - last > em / 2) break
        var count = 0
        for (x in cx - radius until cx + radius) if ((getPixel(x, y) and 255) < 155) count++
        if (count > em / 4) break
        if (count > 0) {
            if (y > last + 1) extra++
            last = y
        }
    }
    if (extra > 0 && last > line.bottom) line.bottom = last + 1
}

private fun Bitmap.bubblePaper(box: Rect, ink: OverlayInk): Int? {
    val samples = IntArray(121) { i ->
        getPixel(box.left + (box.width() - 1) * (i % 11) / 10, box.top + (box.height() - 1) * (i / 11) / 10)
    }
    val color = if (samples.count { OverlayInk.distance(it, -1) < 9 } > 48) -1 else ink.start
    return color.takeIf { samples.count { c -> OverlayInk.distance(c, color) < 18 } >= 56 }
}

/** Rebuild the small transparent patch when the page is drawn. Do not retain pixels in the book cache. */
internal fun Bitmap?.comicAppearance(row: OcrEngine.Line): LineAppearance {
    val bubble = row.bubble ?: return appearance(row.box)
    val area = bubble.inkBounds
    val paper = bubble.paper ?: return appearance(area)
    val ink = OverlayInk(paper, if (OverlayInk.contrast(paper, -16777216) > 4.5) 0xff20201f.toInt() else -1)
    val w = area.width()
    val h = area.height()
    val patch = this?.erasure(area, bubble.strokes, bubble.glyphSize, paper)
        ?: return LineAppearance(ink, null, null)
    return LineAppearance(ink, null, Bitmap.createBitmap(patch, w, h, Bitmap.Config.ARGB_8888))
}

internal fun Bitmap.erasure(area: Rect, strokes: List<Rect>, em: Int, paper: Int): IntArray? {
    val w = area.width()
    val h = area.height()
    if (isRecycled || w.toLong() * h !in 1..600_000L) return null
    val lines = strokes.map {
        RegionText("", it.left - area.left, it.top - area.top, it.right - area.left, it.bottom - area.top)
    }
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, area.left, area.top, w, h)
    return ComicInk.erase(pixels, w, lines, em, paper)
}
