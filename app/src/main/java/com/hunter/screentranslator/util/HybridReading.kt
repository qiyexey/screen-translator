package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Screen coordinates are retained until the final crop. Never use accessibility alt text as OCR input. */
internal object HybridReading {
    private fun RegionText.overlaps(b: RegionText) =
        left < b.right && right > b.left && top < b.bottom && bottom > b.top

    // Sparse samples live only for this page. Compare each card independently so
    // a small new caption is not diluted by the rest of a large gallery.
    class Samples(private val cards: List<IntArray>) {
        fun changes(next: Samples, pictures: List<RegionText>): List<RegionText> {
            if (cards.size != next.cards.size || cards.size != pictures.size) return pictures
            return pictures.filterIndexed { i, _ ->
                val a = cards[i]
                val b = next.cards[i]
                a.size != b.size || a.indices.count { OverlayInk.distance(a[it], b[it]) >= 32 } >= 8
            }
        }
    }

    fun samples(pictures: List<RegionText>, pixel: (Int, Int) -> Int) = Samples(pictures.map { p ->
        IntArray(32 * 20) { i ->
            pixel(p.left + (i % 32 * 2 + 1) * (p.right - p.left) / 64,
                p.top + (i / 32 * 2 + 1) * (p.bottom - p.top) / 40)
        }
    })

    fun unchanged(previous: List<RegionText>, native: List<RegionText>, changes: List<RegionText>) =
        previous.filter { row -> row !in native && changes.none { it.overlaps(row) } }

    fun regions(images: List<RegionText>, excluded: List<RegionText>, width: Int, height: Int,
                area: ReadingArea?): List<RegionText> {
        val selection = area?.takeUnless { it.exclude }?.scaled(width, height)
        val result = mutableListOf<RegionText>()
        for (raw in images) {
            val r = raw.copy(left = maxOf(raw.left, selection?.left ?: 0),
                top = maxOf(raw.top, selection?.top ?: 0),
                right = minOf(raw.right, selection?.right ?: width),
                bottom = minOf(raw.bottom, selection?.bottom ?: height))
            if (r.right - r.left < maxOf(36, width / 22) || r.bottom - r.top < 20 ||
                area?.allows(r, width, height) == false || excluded.any { it.overlaps(r) }) continue
            if (result.none { it.left <= r.left && it.top <= r.top && it.right >= r.right && it.bottom >= r.bottom })
                result.add(r)
            if (result.size >= 32) break
        }
        return result
    }

    fun additions(pictures: List<RegionText>, blocked: List<RegionText>, native: List<RegionText>,
                  candidates: List<RegionText>, width: Int, height: Int, target: String, skip: Boolean,
                  area: ReadingArea?, japanese: Boolean, mixed: Boolean = false): List<RegionText> {
        var remaining = 4800 - native.sumOf { it.text.length }
        val safe = candidates.filter { row ->
            row.bottom - row.top >= 9 && row.text.count(Char::isLetter) >= 2 && row.text.length <= 320 &&
                pictures.any { row.left >= it.left && row.right <= it.right &&
                    row.top >= it.top && row.bottom <= it.bottom } &&
                blocked.none { it.overlaps(row) } && native.none { it.overlaps(row) }
        }
        return ImmersivePage.select(ScreenOcr.separate(safe), width, height, target, skip, area, japanese, mixed)
            .filter { if (it.text.length > remaining) false else { remaining -= it.text.length; true } }
            .take((64 - native.size).coerceAtLeast(0))
    }

    // One bounded bitmap for all visible cards. Draw only eligible pixels and
    // keep headings, input fields and pre-existing text out of the recognizer.
    suspend fun recognize(shot: Bitmap, pictures: List<RegionText>, blocked: List<RegionText>,
                          model: String, scene: ReadingScene = ReadingScene.GENERAL,
                          auto: Boolean = false): List<RegionText> = withContext(Dispatchers.Default) {
        val union = Rect()
        for (p in pictures) union.union(p.left, p.top, p.right, p.bottom)
        if (union.isEmpty || !Rect(0, 0, shot.width, shot.height).contains(union)) return@withContext emptyList()
        val scale = minOf(1.5f, 1920f / maxOf(union.width(), union.height()),
            kotlin.math.sqrt(1800000f / union.width() / union.height()))
        val w = (union.width() * scale).roundToInt().coerceAtLeast(1)
        val h = (union.height() * scale).roundToInt().coerceAtLeast(1)
        val sheet = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(sheet)
            canvas.drawColor(0xff404040.toInt())
            canvas.scale(w.toFloat() / union.width(), h.toFloat() / union.height())
            canvas.translate(-union.left.toFloat(), -union.top.toFloat())
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            for (r in pictures) {
                val box = Rect(r.left, r.top, r.right, r.bottom)
                canvas.drawBitmap(shot, box, box, paint)
            }
            paint.color = 0xff404040.toInt()
            for (r in blocked) canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), paint)
            val lines = withContext(NonCancellable) {
                val comic = if (scene == ReadingScene.PICTURE && pictures.size == 1 && model in listOf("ja", "auto"))
                    ComicOcr.liveBalloons(sheet, if (auto) "auto" else model) else null
                comic ?: ScreenOcr.recognize(sheet, model, autoScript = auto).let {
                    if (scene == ReadingScene.GAME) ReadingReview.review(sheet, it, model, auto) else it
                }
            }
            fun x(i: Int) = union.left + (i.toFloat() * union.width() / w).roundToInt()
            fun y(i: Int) = union.top + (i.toFloat() * union.height() / h).roundToInt()
            lines.map { row ->
                val b = row.box
                RegionText(row.text, x(b.left), y(b.top), x(b.right), y(b.bottom))
            }
        } finally {
            sheet.recycle()
        }
    }
}
