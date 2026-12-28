package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.Dispatchers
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

    suspend fun recognize(frame: Bitmap, model: String): List<OcrEngine.Line> {
        val first = OcrEngine.recognizeReading(frame, model)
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
            merge(original, repairs).map { OcrEngine.Line(it.text, Rect(it.left, it.top, it.right, it.bottom)) }
        }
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
