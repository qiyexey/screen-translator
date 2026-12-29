package com.hunter.screentranslator.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.suspendCoroutine
import kotlin.coroutines.resume

/**
 * v1.11.0 端侧 OCR（拍照翻译用）。
 *
 * **为什么用 ML Kit 的 bundled 变体，而不是 play-services 变体：**
 * bundled 把识别模型直接打进 APK，运行时**不需要 GMS**——与本项目"无 GMS 国产 ROM
 * 也能用"的取向一致（参见 v1.7.0 为同样原因做的 Whisper 引擎）。
 * 代价是 APK 体积（中文模型约 4~8MB）。play-services 变体体积小，但依赖 GMS
 * 在运行时下载模型，在国行机器上可能直接不可用。
 *
 * **中文识别器同时支持拉丁字母与数字**，所以中英混排只需要一个模型。
 * v1.15.15 加了日文、v1.29.0 加了韩文与拉丁模型，各入口按源语言挑模型，见 [recognizeFor]。
 *
 * 与屏幕截图那条路（[ScreenCapture] / MediaProjection）无关：本类的位图直接来自
 * 相机，因此不受 MediaProjection"每次会话都要重新授权"的限制，也不需要无障碍截图能力。
 */
object OcrEngine {

    private const val TAG = "ScreenTranslator"

    /** 一行识别结果：文本 + 在原图中的位置（供排版还原/框选使用） */
    data class Line(val text: String, val box: Rect, val bubble: Bubble? = null,
                    val confidence: Float = 0f, val observations: Int = 1)

    /** Comic typesetting may use verified blank space beyond the original lettering. */
    data class Bubble(
        val inkBounds: Rect, val glyphSize: Int, val vertical: Boolean, val bold: Boolean,
        val strokes: List<Rect> = emptyList(), val paper: Int? = null
    )

    // 识别器是重量级对象（持有 native 模型），进程内共用一个，勿每次新建。
    private val chineseRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 日文识别器（v1.15.15）。
     *
     * 与中文识别器**必须分开**：ML Kit 的识别模型是按脚本分的，中文模型认不了假名，
     * 这也是当初"识别不到日文"的根因（依赖里根本没装日文模型，不是参数问题）。
     */
    private val japaneseRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }

    /** 韩文识别器（v1.29.0）：中文/日文模型都不认谚文，必须单独一个 */
    private val koreanRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }

    /** 拉丁字母识别器（v1.29.0）：纯英/法/德/西文本用它最准，也最快 */
    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /** 按语言挑出的识别模型 */
    enum class Script { CHINESE, JAPANESE, KOREAN, LATIN }

    /**
     * 按源语言挑识别模型（v1.29.0）。
     *
     * 以前图片翻译 / 实时翻译固定用日文模型、拍照翻译固定用中文模型，
     * 源语言选韩文时根本认不出，选中文时日文模型会认错日文里没有的简体字。
     *
     * 源语言是「自动」时没法预知，按场景给默认：
     *  · [autoDefault] = JAPANESE：实时/图片翻译。日文模型同时认假名、汉字、拉丁字母，
     *    覆盖面最广，也是这两条链路此前的行为（老用户的游戏翻译不受影响）。
     *  · [autoDefault] = CHINESE：拍照翻译，沿用它此前的行为。
     * 俄文（西里尔字母）ML Kit 没有模型，退到拉丁模型，能认出的有限。
     */
    fun scriptFor(sourceLang: String, autoDefault: Script = Script.JAPANESE): Script = when (sourceLang) {
        "zh", "zh-TW" -> Script.CHINESE  // 中文模型简繁都认
        "ja" -> Script.JAPANESE
        "ko" -> Script.KOREAN
        "en", "fr", "de", "es", "ru", "vi", "id" -> Script.LATIN
        // 泰文、阿拉伯文 ML Kit 没有模型，只能按场景默认值凑合
        else -> autoDefault
    }

    /** 按源语言识别整张位图（v1.29.0 起各翻译入口统一走这里） */
    suspend fun recognizeFor(
        bitmap: Bitmap,
        sourceLang: String,
        autoDefault: Script = Script.JAPANESE,
        throwOnFailure: Boolean = false,
        splitColumns: Boolean = false
    ): List<Line> {
        val fallback = if (sourceLang == "auto") Script.entries.getOrNull(Experience.script - 1) ?: autoDefault
            else autoDefault
        val client = when (scriptFor(sourceLang, fallback)) {
            Script.CHINESE -> chineseRecognizer
            Script.JAPANESE -> japaneseRecognizer
            Script.KOREAN -> koreanRecognizer
            Script.LATIN -> latinRecognizer
        }
        return process(client, bitmap, throwOnFailure, splitColumns)
    }

    /** Game mode only uses text, so scaled coordinates never leave this method. */
    internal suspend fun recognizeDialogue(
        frame: Bitmap, source: String, appearance: ((GameAppearance) -> Unit)? = null
    ): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val w = frame.width
            val h = frame.height
            suspend fun pass(image: Bitmap, retry: Boolean, pixelScale: Int = 1): List<String> {
                val scale = if (pixelScale > 1) pixelScale.toFloat() else GameTextImage.scale(w, h, retry)
                val input = if (scale <= 1f) image else Bitmap.createScaledBitmap(
                    image, (w * scale).toInt(), (h * scale).toInt(), pixelScale == 1)
                try {
                    // ML Kit may still be using the bitmap after coroutine cancellation.
                    val rows = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        recognizeFor(input, source, throwOnFailure = true)
                    }
                    val lines = rows.map { row ->
                        with(row.box) {
                            GameDialogue.Row(row.text.trim(), (left / scale).toInt(), (top / scale).toInt(),
                                (right / scale).toInt(), (bottom / scale).toInt())
                        }
                    }.toMutableList()
                    if (!retry) {
                        val index = lines.indices.maxByOrNull { GameOcrQuality.penalty(lines[it].text) }
                        if (index != null && GameOcrQuality.penalty(lines[index].text) > 0) {
                            val line = lines[index]
                            lines[index] = line.copy(text = refineGameLine(frame, line, source))
                        }
                    }
                    if (appearance != null) {
                        lines.filter { it.text.any(Char::isLetter) }.maxByOrNull { it.width }?.let { row ->
                            val band = Rect(row.left, row.top, row.right, row.bottom)
                            band.inset(-8, -4)
                            if (band.intersect(0, 0, w, h) && band.width().toLong() * band.height() in 1..320_000L) {
                                val colors = IntArray(band.width() * band.height())
                                frame.getPixels(colors, 0, band.width(), band.left, band.top, band.width(), band.height())
                                appearance(GameAppearance.sample(colors, row, w, h))
                            }
                        }
                    }
                    return GameDialogue.ordered(lines)
                } finally {
                    if (input !== image) input.recycle()
                }
            }
            val initial = pass(frame, false)
            if (w.toLong() * h > 1_200_000 || GameDialogue.clean(initial).isNotEmpty())
                return@withContext initial
            val pixels = IntArray(w * h)
            frame.getPixels(pixels, 0, w, 0, 0, w, h)
            // A visible HP counter alone shouldn't block recovery of the actual dialogue.
            val pixelScale = GameTextImage.pixelScale(pixels, w, h)
            if (!GameTextImage.isolateOutlined(pixels, w)) {
                if (pixelScale == 1 && initial.any { line -> line.any(Char::isLetterOrDigit) }) return@withContext initial
                if (!GameTextImage.enhance(pixels) && pixelScale == 1) return@withContext initial
            }
            val enhanced = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            try {
                pass(enhanced, true, pixelScale)
            } finally {
                enhanced.recycle()
            }
        }

    /** At most one extra line per frame. A failed or ambiguous repair leaves the first read intact. */
    private suspend fun refineGameLine(frame: Bitmap, row: GameDialogue.Row, source: String): String {
        val box = Rect(row.left, row.top, row.right, row.bottom)
        box.inset(-5, -3)
        if (!box.intersect(0, 0, frame.width, frame.height)) return row.text
        val w = box.width()
        val h = box.height()
        if (w !in 10..1400 || h !in 6..140) return row.text
        val pixels = IntArray(w * h)
        frame.getPixels(pixels, 0, w, box.left, box.top, w, h)
        val pixelScale = GameTextImage.pixelScale(pixels, w, h)
        if (!GameTextImage.isolateOutlined(pixels, w)) GameTextImage.enhance(pixels)
        val scale = if (pixelScale > 1) pixelScale.toFloat() else minOf(2.5f, 2000f / w)
        val band = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        try {
            val enlarged = Bitmap.createScaledBitmap(band, (w * scale).toInt(), (h * scale).toInt(), pixelScale == 1)
            try {
                val other = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    recognizeFor(enlarged, source).singleOrNull()?.text
                } ?: return row.text
                return GameOcrQuality.choose(row.text, other)
            } finally {
                if (enlarged !== band) enlarged.recycle()
            }
        } finally {
            band.recycle()
        }
    }

    /** Overlapping portrait tiles retain small print. Only the middle seam needs deduplication. */
    suspend fun recognizeReading(frame: Bitmap, source: String, splitColumns: Boolean = false): List<Line> {
        val h = frame.height
        val w = frame.width
        if (h < 1800 || h < w * 1.35f) {
            return refineSmallText(frame, source, recognizeFor(frame, source, Script.CHINESE, true, splitColumns))
        }
        val split = h / 2
        val pad = h / 16
        val originals = mutableMapOf<RegionText, Line>()
        val tiles = mutableListOf<List<RegionText>>()
        for (top in listOf(0, split - pad)) {
            val tile = Bitmap.createBitmap(frame, 0, top, w, if (top == 0) split + pad else h - top)
            val rows = try {
                recognizeFor(tile, source, Script.CHINESE, true, splitColumns)
            } finally {
                tile.recycle()
            }
            tiles.add(rows.map { row ->
                val box = Rect(row.box).apply { offset(0, top) }
                box.region(row.text).also { originals[it] = row.copy(box = box) }
            })
        }
        val lines = joinTiles(tiles[0], tiles[1], split, pad).map(originals::getValue)
        return refineSmallText(frame, source, lines)
    }

    // The two recognitions may disagree on which side of the seam a line belongs
    // to, or one may miss it entirely. Prefer the primary side, then recover
    // complete unmatched rows from the overlap. Never keep a cut edge.
    internal fun joinTiles(upper: List<RegionText>, lower: List<RegionText>, split: Int, pad: Int): List<RegionText> {
        val top = upper.filter { it.bottom < split + pad }
        val bottom = lower.filter { it.top > split - pad }
        fun first(r: RegionText) = r.top + r.bottom < split * 2
        val kept = top.filterTo(mutableListOf(), ::first)
        fun add(rows: List<RegionText>) {
            for (row in rows) {
                if (row.top >= split + pad || row.bottom <= split - pad || kept.none { it.substantialOverlap(row) }) kept.add(row)
            }
        }
        add(bottom.filterNot(::first))
        add(top.filterNot(::first))
        add(bottom.filter(::first))
        return kept.sortedWith(compareBy({ it.top }, { it.left }))
    }

    private fun Rect.region(text: String) = RegionText(text, left, top, right, bottom)

    /** Only PDF pages need a pixel-accurate mask. Keep live screen OCR on its fast path. */
    internal suspend fun recognizePdf(frame: Bitmap, source: String): List<Line> =
        alignPdf(frame, recognizeReading(frame, source, splitColumns = true))

    internal fun alignPdf(frame: Bitmap, rows: List<Line>): List<Line> {
        val clipped = rows.mapNotNull { line ->
            val box = Rect(line.box)
            if (line.text.isBlank() || !box.intersect(0, 0, frame.width, frame.height)) null
            else Line(line.text.trim(), box)
        }
        return clipped.map { line ->
            val box = line.box
            if (box.height() !in 6..300 || box.width() < box.height() / 2) return@map line
            val margin = (box.height() / 3).coerceIn(3, 32)
            val area = Rect(box).apply { inset(-margin, -margin) }
            if (!area.intersect(0, 0, frame.width, frame.height)) return@map line
            // Bound the search by the midpoint of each gutter. Never pull in a neighbouring cell.
            for (other in clipped) {
                val b = other.box
                if (b === box || !Rect.intersects(area, b)) continue
                if (b.left < box.right && b.right > box.left) {
                    if (b.bottom <= box.top) area.top = maxOf(area.top, (b.bottom + box.top + 1) / 2)
                    if (b.top >= box.bottom) area.bottom = minOf(area.bottom, (b.top + box.bottom) / 2)
                }
                if (b.top < box.bottom && b.bottom > box.top) {
                    if (b.right <= box.left) area.left = maxOf(area.left, (b.right + box.left + 1) / 2)
                    if (b.left >= box.right) area.right = minOf(area.right, (b.left + box.right) / 2)
                }
            }
            val ink = frame.inkAt(area)
            if (ink.start != ink.end) return@map line
            val pixels = IntArray(area.width() * area.height())
            frame.getPixels(pixels, 0, area.width(), area.left, area.top, area.width(), area.height())
            val snap = PdfLayout.snap(box.region(line.text), area.region(""), pixels, ink.start)
            Line(line.text, Rect(snap.left, snap.top, snap.right, snap.bottom))
        }
    }

    /** Re-read a bounded sheet of small mixed-script labels with additional context. */
    private suspend fun refineSmallText(frame: Bitmap, source: String, lines: List<Line>): List<Line> {
        val candidates = lines.withIndex().filter { (_, line) ->
            line.box.height() in 9..32 && line.box.width() in 32..560 &&
                line.text.any { it in '\u3400'..'\u9fff' } && line.text.any { it in 'A'..'Z' || it in 'a'..'z' }
        }.take(12)
        if (candidates.isEmpty()) return lines
        val pitch = 112
        val width = candidates.maxOf { it.value.box.width() } * 2 + 48
        val sheet = Bitmap.createBitmap(width, candidates.size * pitch, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(-1)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for ((i, entry) in candidates.withIndex()) {
            val src = Rect(entry.value.box)
            src.inset(-6, -4)
            if (!src.intersect(0, 0, frame.width, frame.height)) continue
            val y = i * pitch + pitch / 2
            canvas.drawBitmap(frame, src, Rect(12, y - src.height(), 12 + src.width() * 2, y + src.height()), paint)
        }
        val refined = try {
            recognizeFor(sheet, source, Script.CHINESE)
        } finally {
            sheet.recycle()
        }.groupBy { it.box.centerY() / pitch }
        val updated = lines.toMutableList()
        for ((i, entry) in candidates.withIndex()) {
            val text = refined[i]?.singleOrNull()?.text ?: continue
            if (preferRefined(entry.value.text, text)) updated[entry.index] = entry.value.copy(text = text, confidence = 0f)
        }
        return updated
    }

    internal fun preferRefined(before: String, after: String): Boolean {
        val a = before.filterNot { it.isWhitespace() }
        val b = after.filterNot { it.isWhitespace() }
        if (a == b || b.length < a.length - 1 || b.length > a.length + 2) return false
        if (a.filter(Char::isDigit) != b.filter(Char::isDigit)) return false
        // Reject substantial rewrites or an adjacent line captured in the crop.
        if (a.length !in 6..100) return false
        val costs = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            var diagonal = costs[0]
            costs[0] = i + 1
            for (j in b.indices) {
                val previous = costs[j + 1]
                costs[j + 1] = minOf(previous + 1, costs[j] + 1, diagonal + if (a[i] == b[j]) 0 else 1)
                diagonal = previous
            }
        }
        return costs.last() <= 2 && b.count { it.isLetterOrDigit() } >= a.count { it.isLetterOrDigit() } &&
            b.count { !it.isLetterOrDigit() } <= a.count { !it.isLetterOrDigit() }
    }

    /** 识别失败默认返回空列表（一次失败不该升级成崩溃）；[throwOnFailure] 时把异常交给调用方 */
    private suspend fun process(
        client: TextRecognizer,
        bitmap: Bitmap,
        throwOnFailure: Boolean,
        splitColumns: Boolean
    ): List<Line> {
        val result = try {
            val image = InputImage.fromBitmap(bitmap, 0)
            awaitRecognition<com.google.mlkit.vision.text.Text> { finish ->
                client.process(image).addOnCompleteListener { task ->
                    if (task.isSuccessful) finish(Result.success(task.result))
                    else finish(Result.failure(task.exception ?: IllegalStateException("OCR cancelled")))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (throwOnFailure) throw e
            Log.w(TAG, "OCR failed", e)
            return emptyList()
        }
        val lines = ArrayList<Line>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val t = line.text
                if (t.isBlank()) continue
                if (splitColumns && line.elements.size > 1) {
                    val words = line.elements.mapNotNull { word ->
                        word.boundingBox?.let { it.region(word.text) }
                    }
                    for (part in PdfLayout.columns(box.region(t), words)) {
                        lines.add(Line(part.text, Rect(part.left, part.top, part.right, part.bottom), confidence = line.confidence))
                    }
                } else lines.add(Line(t, box, confidence = line.confidence))
            }
        }
        return lines
    }

    // The recognizer still owns the input bitmap after its coroutine is cancelled.
    // Wait for this single callback before callers can recycle it, then discard stale results.
    internal suspend fun <T> awaitRecognition(start: ((Result<T>) -> Unit) -> Unit): T {
        coroutineContext.ensureActive()
        val result = suspendCoroutine<Result<T>> { continuation -> start { continuation.resume(it) } }
        coroutineContext.ensureActive()
        return result.getOrThrow()
    }

    /**
     * 把识别结果拼成交给翻译引擎的纯文本。
     *
     * 按**行**拼接并保留换行，而不是按块合成整段：菜单、路牌、表单这类内容
     * 逐行独立，保留换行能让模型理解结构，译文也更贴合原排版。
     */
    fun toPlainText(lines: List<Line>): String =
        lines.joinToString("\n") { it.text }.trim()
}
