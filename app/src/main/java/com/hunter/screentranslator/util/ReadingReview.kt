package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.CancellationException

/** Bounded second opinion for live OCR. Never change the geometry of a recognized row. */
internal object ReadingReview {
    private const val PITCH = 80
    private const val WIDTH = 1024
    private const val LIMIT = 6
    private fun latin(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
    private fun han(c: Char) = c in '一'..'鿿'
    private fun noise(s: String) = s.count { it in "�□|¦¤" }

    // Some recognition models return zero when confidence is unavailable.
    fun priority(text: String, confidence: Float, height: Int): Int {
        if (height !in 8..52 || text.length !in 3..100 || text.count(Char::isLetter) < 2) return 0
        if (text.contains("://") || '@' in text) return 0
        return when {
            noise(text) > 0 -> 4
            confidence > 0 && confidence < .72f -> 3
            height <= 16 && confidence < .9f -> 2
            height <= 26 && text.any(::latin) && text.any(::han) && confidence < .85f -> 1
            else -> 0
        }
    }

    fun alternate(text: String, primary: String): String? {
        val candidate = when {
            ScreenOcr.kanaCount(text) > 0 -> "ja"
            text.any { it in '가'..'힣' } -> "ko"
            text.any(::han) -> if (primary == "ja") "zh" else "ja"
            text.count(::latin) >= 2 -> "en"
            else -> null
        }
        return candidate?.takeUnless { it == primary }
    }

    data class Read(val text: String, val confidence: Float)

    fun preferPrevious(old: Read, current: Read, observations: Int): Boolean {
        if (!safe(current.text, old.text) || current.confidence >= .86f) return false
        return noise(old.text) < noise(current.text) ||
            old.confidence >= .84f && old.confidence - current.confidence >= .15f ||
            observations >= 2 && old.confidence >= current.confidence
    }

    private fun OcrEngine.Line.region() = RegionText(text, box.left, box.top, box.right, box.bottom)

    // Compare only clean, published captures. A carried row is not an independent vote.
    fun stabilize(rows: List<OcrEngine.Line>, old: List<OcrEngine.Line>, delta: ReadingDelta,
                  previous: ReadingDelta?): List<OcrEngine.Line> {
        if (previous == null || old.isEmpty() || rows === old) return rows
        val result = rows.toMutableList()
        val boxes = rows.map { it.region() }
        val retained = rows.associateBy { it.box }
        val claimed = mutableSetOf<Int>()
        for (prior in old.take(160)) {
            if (retained[prior.box] === prior || prior.text.count(Char::isLetter) < 2) continue
            val region = prior.region()
            if (!delta.sameLabel(previous, region)) continue
            val overlap = boxes.indices.filter { region.substantialOverlap(boxes[it]) }
            if (overlap.isEmpty()) {
                if ((prior.observations >= 2 || prior.confidence >= .82f) &&
                    result.none { Rect.intersects(it.box, prior.box) }) result.add(prior)
                continue
            }
            val i = overlap.singleOrNull() ?: continue
            val current = rows[i]
            if (current === prior || !claimed.add(i) ||
                !delta.sameLabel(previous, boxes[i]) ||
                kotlin.math.abs(current.box.width() - prior.box.width()) > prior.box.width() / 5) continue
            if (current.text == prior.text) {
                result[i] = current.copy(observations = minOf(3, prior.observations + 1),
                    confidence = maxOf(current.confidence, prior.confidence))
            } else if (preferPrevious(Read(prior.text, prior.confidence), Read(current.text, current.confidence),
                    prior.observations)) {
                result[i] = prior
            }
        }
        return if (result.size == rows.size) result else result.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private fun safe(before: String, after: String): Boolean {
        if (before == after || after.isBlank() || noise(after) > noise(before)) return false
        if (before.filter(Char::isDigit) != after.filter(Char::isDigit)) return false
        if (before.any(Char::isDigit) &&
            before.filter { it.isDigit() || it in ".,:-+/%" } != after.filter { it.isDigit() || it in ".,:-+/%" }) return false
        if (before.any(::han) && !after.any(::han) ||
            before.any(::latin) && !after.any(::latin) ||
            ScreenOcr.kanaCount(before) > 0 && ScreenOcr.kanaCount(after) == 0 ||
            before.any { it in '가'..'힣' } && after.none { it in '가'..'힣' }) return false
        if (before.length < 6) return before.length == after.length &&
            before.indices.count { before[it] != after[it] } == 1
        return OcrEngine.preferRefined(before, after)
    }

    fun choose(first: Read, enhanced: Read?, alternate: Read?): Read {
        val agreement = enhanced != null && enhanced.text == alternate?.text
        for (other in listOfNotNull(enhanced, alternate)) {
            if (!safe(first.text, other.text)) continue
            val cleaner = noise(other.text) < noise(first.text)
            val stronger = first.confidence > 0 && other.confidence >= .84f &&
                other.confidence >= first.confidence + .16f
            if (cleaner || agreement && first.confidence < .86f ||
                stronger && other === enhanced && first.text.length >= 6 && alternate?.text != first.text) return other
        }
        return first
    }

    // Crop first, normalize locally, then enlarge. This prevents a bright adjacent
    // panel from setting the contrast of an unrelated dark label.
    fun enhance(pixels: IntArray, width: Int) {
        if (!GameTextImage.isolateOutlined(pixels, width)) GameTextImage.enhance(pixels)
    }

    private suspend fun readSheet(sheet: Bitmap, language: String): Map<Int, Read> {
        val extra = try {
            OcrEngine.recognizeFor(sheet, language)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyMap()
        }
        return extra.filter { it.box.top >= 0 && it.box.bottom <= sheet.height &&
            it.box.top / PITCH == (it.box.bottom - 1) / PITCH }
            .groupBy { it.box.centerY() / PITCH }.mapNotNull { (slot, rows) ->
                rows.singleOrNull()?.let { slot to Read(it.text.trim(), it.confidence) }
            }.toMap()
    }

    suspend fun review(frame: Bitmap, rows: List<OcrEngine.Line>, model: String, auto: Boolean,
                       skip: Set<Int> = emptySet()): List<OcrEngine.Line> {
        val candidates = rows.indices.filter { i ->
            val r = rows[i]
            i !in skip && r.box.width() in 20..996 && r.box.left >= 0 && r.box.top >= 0 &&
                r.box.right <= frame.width && r.box.bottom <= frame.height &&
                priority(r.text, r.confidence, r.box.height()) > 0
        }.sortedByDescending { i ->
            val r = rows[i]
            priority(r.text, r.confidence, r.box.height())
        }.take(LIMIT)
        if (candidates.isEmpty()) return rows
        val primary = when (OcrEngine.scriptFor(model, OcrEngine.Script.CHINESE)) {
            OcrEngine.Script.JAPANESE -> "ja"
            OcrEngine.Script.CHINESE -> "zh"
            OcrEngine.Script.KOREAN -> "ko"
            OcrEngine.Script.LATIN -> "en"
        }
        val second = if (auto) candidates.mapNotNull { alternate(rows[it].text, primary) }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key else null
        val sheet = Bitmap.createBitmap(WIDTH, candidates.size * PITCH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(sheet)
            canvas.drawColor(-1)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            for ((slot, i) in candidates.withIndex()) {
                val b = rows[i].box
                val src = Rect(b).apply { inset(-3, -2) }
                if (!src.intersect(0, 0, frame.width, frame.height)) continue
                val w = src.width()
                val h = src.height()
                val pixels = IntArray(w * h)
                frame.getPixels(pixels, 0, w, src.left, src.top, w, h)
                enhance(pixels, w)
                val scale = minOf(3f, (WIDTH - 16f) / w, maxOf(1f, 36f / b.height()))
                val y = slot * PITCH + (PITCH - (h * scale).toInt()) / 2
                val tile = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
                try {
                    canvas.drawBitmap(tile, null, Rect(8, y, 8 + (w * scale).toInt(), y + (h * scale).toInt()), paint)
                } finally {
                    tile.recycle()
                }
            }
            val enhanced = readSheet(sheet, primary)
            val cross = second?.let { readSheet(sheet, it) }.orEmpty()
            val result = rows.toMutableList()
            for ((slot, i) in candidates.withIndex()) {
                val row = rows[i]
                val other = cross[slot]?.takeIf { second == alternate(row.text, primary) }
                val chosen = choose(Read(row.text, row.confidence), enhanced[slot], other)
                if (chosen.text != row.text) result[i] = row.copy(text = chosen.text, confidence = chosen.confidence)
            }
            return result
        } finally {
            sheet.recycle()
        }
    }
}
