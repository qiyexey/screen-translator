package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Only the live OCR reader uses this policy. Translation still uses the user's source language. */
internal object ScreenOcr {
    fun model(source: String, target: String, script: Int): String {
        if (source != "auto") return source
        return when (script) {
            1 -> "zh"
            2 -> "ja"
            3 -> "ko"
            4 -> "en"
            else -> if (target == "zh") "ja" else "auto"
        }
    }

    fun kanaCount(text: String) = text.count { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' }

    // Common non-simplified glyphs in short Japanese UI labels. Only use this
    // hint with corroborating kana elsewhere, never on an isolated Chinese page.
    private const val variants = "編設強闘戦備図鑑開閉進選択決戻機撃対応変換獲報売買贈読込録調節続発動転達績覧関確認練習職業拡張復帰連結隊階級総値詳細"
    fun menuKanji(text: String): Boolean {
        val word = text.trim(' ', '。', ',', '、')
        return word.length in 2..8 && word.all { it in '一'..'鿿' } && word.any { it in variants }
    }

    fun lightInk(pixel: Int, floor: Int): Int {
        // Cyan glow has bright blue and green but little red. Neutral strokes
        // remain bright in all three channels. Invert them onto a light field.
        val neutral = minOf(pixel shr 16 and 255, pixel shr 8 and 255, pixel and 255)
        val value = (255 - (neutral - floor) * 3).coerceIn(0, 255)
        return -0x1000000 or (value * 0x010101)
    }

    private fun isColorMenu(frame: Bitmap): Boolean {
        var dark = 0
        var vivid = 0
        var count = 0
        val row = IntArray(frame.width)
        for (y in 0 until frame.height step maxOf(1, frame.height / 32)) {
            frame.getPixels(row, 0, frame.width, 0, y, frame.width, 1)
            for (x in row.indices step maxOf(1, frame.width / 32)) {
                val p = row[x]
                val r = p shr 16 and 255
                val g = p shr 8 and 255
                val b = p and 255
                if (maxOf(r, g, b) < 100) dark++
                if (maxOf(r, g, b) - minOf(r, g, b) > 50) vivid++
                count++
            }
        }
        return dark * 3 >= count && vivid * 12 >= count
    }

    internal suspend fun <T> retryRead(read: suspend () -> T): T = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A transient recognizer failure must not immediately tear down projection.
        delay(160)
        read()
    }

    suspend fun recognize(frame: Bitmap, model: String, autoScript: Boolean = false): List<OcrEngine.Line> {
        val first = retryRead { readMenu(frame, model) }
        val rows = if (autoScript || OcrEngine.scriptFor(model) == OcrEngine.Script.LATIN) {
            withContext(Dispatchers.Default) {
                repairPanels(frame, first) { crop -> OcrEngine.recognizeFor(crop, "en", splitColumns = true) }
            }
        } else first
        if (rows.any { it.text.any(Char::isLetter) }) return rows
        return withContext(Dispatchers.Default) {
            val w = frame.width
            val h = frame.height
            if (w < 32 || h < 32 || w.toLong() * h > 3_000_000L) return@withContext rows
            // Only retry an empty reading. Preserve native resolution for small fonts.
            val pixels = IntArray(w * h)
            frame.getPixels(pixels, 0, w, 0, 0, w, h)
            if (!GameTextImage.enhance(pixels, 3_000_000)) return@withContext rows
            val enhanced = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            try {
                val extra = OcrEngine.recognizeFor(enhanced, model, OcrEngine.Script.CHINESE, splitColumns = true)
                if (extra.any { it.text.any(Char::isLetter) }) extra else rows
            } finally {
                enhanced.recycle()
            }
        }
    }

    internal suspend fun repairPanels(frame: Bitmap, first: List<OcrEngine.Line>,
                                      read: suspend (Bitmap) -> List<OcrEngine.Line>): List<OcrEngine.Line> {
        val row = IntArray(frame.width)
        val panels = DarkTextPanel.detect(frame.width, frame.height) { y ->
            frame.getPixels(row, 0, row.size, 0, y, row.size, 1)
            row
        }
        if (panels.isEmpty()) return first
        var lines = first.map { RegionText(it.text, it.box.left, it.box.top, it.box.right, it.box.bottom) }
        var remaining = 2_000_000
        for (panel in panels) {
            if (!panel.missing(lines)) continue
            val b = panel.box
            val w = b.right - b.left
            val h = b.bottom - b.top
            val pitch = panel.bands.map { it.last - it.first + 1 }.sorted()[panel.bands.size / 2]
            val scale = minOf((26f / pitch).coerceIn(1f, 3f), kotlin.math.sqrt(remaining.toFloat() / w / h))
            if (scale < .7f) continue
            val wide = (w * scale).toInt()
            val high = (h * scale).toInt()
            remaining -= wide * high
            val pixels = IntArray(w * h)
            frame.getPixels(pixels, 0, w, b.left, b.top, w, h)
            for (i in pixels.indices) pixels[i] = DarkTextPanel.invert(pixels[i])
            val original = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            val extra = try {
                val scaled = Bitmap.createScaledBitmap(original, wide, high, true)
                try {
                    read(scaled)
                } finally {
                    if (scaled !== original) scaled.recycle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue // Keep the first pass if the optional model is unavailable.
            } finally {
                original.recycle()
            }
            lines = panel.supplement(lines, extra.map { line ->
                val r = line.box
                fun x(i: Int) = b.left + (i.toFloat() * w / wide).roundToInt()
                fun y(i: Int) = b.top + (i.toFloat() * h / high).roundToInt()
                RegionText(line.text, x(r.left), y(r.top), x(r.right), y(r.bottom))
            })
        }
        return preserve(first, lines)
    }

    private fun preserve(first: List<OcrEngine.Line>, rows: List<RegionText>): List<OcrEngine.Line> {
        val originals = first.associateBy { RegionText(it.text, it.box.left, it.box.top, it.box.right, it.box.bottom) }
        return rows.map { originals[it] ?: OcrEngine.Line(it.text, Rect(it.left, it.top, it.right, it.bottom)) }
    }

    private suspend fun readMenu(frame: Bitmap, model: String): List<OcrEngine.Line> {
        val first = OcrEngine.recognizeReading(frame, model, splitColumns = true)
        if (model != "ja" || frame.width < 240 || frame.height < 96) return first
        return withContext(Dispatchers.Default) {
            if (!isColorMenu(frame)) return@withContext first
            val scale = minOf(1f, 1280f / maxOf(frame.width, frame.height))
            val w = (frame.width * scale).roundToInt()
            val h = (frame.height * scale).roundToInt()
            val small = Bitmap.createScaledBitmap(frame, w, h, true)
            val pixels = IntArray(w * h)
            try {
                small.getPixels(pixels, 0, w, 0, 0, w, h)
            } finally {
                if (small !== frame) small.recycle()
            }
            // Downsampling mixes more of the darker outline into the glyphs.
            val floor = (95 + scale * 30).roundToInt()
            for (i in pixels.indices) pixels[i] = lightInk(pixels[i], floor)
            val ink = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            val extra = try {
                OcrEngine.recognizeFor(ink, model, splitColumns = true)
            } finally {
                ink.recycle()
            }
            val repairs = extra.mapNotNull { line ->
                val text = line.text.trim().let {
                    if (it.startsWith('(') && ')' !in it) it.drop(1) else it
                }
                if ((kanaCount(text) < 2 && !menuKanji(text)) ||
                    text.any { it.isLetterOrDigit() && it.code < 128 }) return@mapNotNull null
                val r = line.box
                ImmersivePage.toScreen(RegionText(text, r.left, r.top, r.right, r.bottom), w, h, frame.width, frame.height)
            }
            val original = first.map { RegionText(it.text, it.box.left, it.box.top, it.box.right, it.box.bottom) }
            val merged = merge(original, repairs)
            preserve(first, recoverGlow(smallWidth = w, frame = frame, rows = merged))
        }
    }

    // Staggered rows of illuminated buttons can lose their shortest labels entirely.
    // Re-read at most one narrow strip, without increasing the full-screen resolution.
    internal fun buttonBand(rows: List<RegionText>, width: Int, height: Int): IntRange? {
        val radius = width / 21
        val labels = rows.filter {
            it.text.length in 2..5 && it.bottom - it.top in width / 48..width / 12 &&
                it.right - it.left < width / 4 && (menuKanji(it.text) || kanaCount(it.text) >= 2)
        }.take(40)
        fun center(row: RegionText) = (row.bottom + row.top) / 2
        for (label in labels) {
            val group = labels.filter { kotlin.math.abs(center(it) - center(label)) <= radius * 2 }
            if (group.size !in 2..6 || group.maxOf { it.right } - group.minOf { it.left } < width / 2) continue
            val top = maxOf(0, group.minOf(::center) - radius)
            val end = minOf(height, group.maxOf(::center) + radius + 1)
            if (end > top && end - top <= width / 5) return top until end
        }
        return null
    }

    private suspend fun recoverGlow(smallWidth: Int, frame: Bitmap, rows: List<RegionText>): List<RegionText> {
        val width = frame.width
        val band = buttonBand(rows, width, frame.height) ?: return rows
        val height = band.last - band.first + 1
        if (width.toLong() * height > 600_000) return rows
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, band.first, width, height)
        if (pixels.count {
                val red = it shr 16 and 255
                (it and 255) > 190 && (it shr 8 and 255) > red + 42
            } < pixels.size / 20) return rows
        for (i in pixels.indices) pixels[i] = lightInk(pixels[i], 140)
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val wide = minOf(smallWidth * 3, 1800)
        val high = maxOf(1, height * wide / width)
        val found = try {
            val scaled = Bitmap.createScaledBitmap(bitmap, wide, high, true)
            try {
                OcrEngine.recognizeFor(scaled, "ja", splitColumns = true)
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return rows
        } finally {
            bitmap.recycle()
        }
        val extra = found.mapNotNull { line ->
            val s = line.text.trim()
            val b = line.box
            if (s.length !in 2..6 || b.top <= 0 || b.bottom >= high || b.width() > wide / 4 ||
                !(menuKanji(s) || s.all { it in 'ァ'..'ヺ' || it == 'ー' } && kanaCount(s) >= 2)) return@mapNotNull null
            RegionText(s, b.left * width / wide, band.first + b.top * height / high,
                b.right * width / wide, band.first + b.bottom * height / high)
        }
        return merge(rows, extra)
    }

    // OCR padding can cross the empty gutter between two adjacent controls.
    // Split only shallow overlaps, leaving true duplicate/parent boxes to select().
    fun separate(rows: List<RegionText>): List<RegionText> {
        if (rows.size < 2 || rows.size > 400) return rows
        val result = rows.toMutableList()
        for (i in result.indices) for (j in i + 1 until result.size) {
            val a = result[i]
            val b = result[j]
            val x = minOf(a.right, b.right) - maxOf(a.left, b.left)
            val y = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
            if (x <= 0 || y <= 0) continue
            val h = minOf(a.bottom - a.top, b.bottom - b.top)
            val w = minOf(a.right - a.left, b.right - b.left)
            if (y * 6 <= h) {
                val mid = maxOf(a.top, b.top) + y / 2
                result[i] = if (a.top < b.top) a.copy(bottom = mid) else a.copy(top = mid)
                result[j] = if (a.top < b.top) b.copy(top = mid) else b.copy(bottom = mid)
            } else if (x * 6 <= minOf(w, h)) {
                val mid = maxOf(a.left, b.left) + x / 2
                result[i] = if (a.left < b.left) a.copy(right = mid) else a.copy(left = mid)
                result[j] = if (a.left < b.left) b.copy(left = mid) else b.copy(right = mid)
            }
        }
        return result
    }

    fun merge(original: List<RegionText>, repairs: List<RegionText>): List<RegionText> {
        fun hit(a: RegionText, b: RegionText): Boolean {
            val x = minOf(a.right, b.right) - maxOf(a.left, b.left)
            val y = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
            return x * 2 >= minOf(a.right - a.left, b.right - b.left) &&
                y * 2 >= minOf(a.bottom - a.top, b.bottom - b.top)
        }
        val result = original.toMutableList()
        for (row in repairs) {
            val matches = original.filter { hit(it, row) }
            if (matches.size > 1) continue
            val old = matches.singleOrNull()
            if (old != null) {
                val split = repairs.count { hit(it, old) } > 1
                val clean = old.text.none { it in "<>()" }
                val better = kanaCount(row.text) > kanaCount(old.text) ||
                    (row.text.length >= 6 && row.text.all { it in 'ァ'..'ヿ' } && row.text.length == old.text.length)
                if (!split && ((clean && !better) || row.text.length + 2 < old.text.length)) continue
                result.remove(old)
            }
            if (result.none { hit(it, row) }) result.add(row)
        }
        return result.sortedBy { it.top }
    }
}
