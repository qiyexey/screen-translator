package com.hunter.screentranslator.ui

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.hunter.screentranslator.util.ComicLettering
import com.hunter.screentranslator.util.OcrEngine
import com.hunter.screentranslator.util.PdfLayout
import com.hunter.screentranslator.util.RegionText
import com.hunter.screentranslator.util.appearance
import com.hunter.screentranslator.util.comicAppearance
import com.hunter.screentranslator.util.drawPaper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Draw on a copy. Keep background artwork and rules outside each OCR box intact. */
internal suspend fun translatedPage(
    src: Bitmap, rows: List<OcrEngine.Line>, values: List<String>, comics: Boolean = false
): Bitmap {
    require(rows.size == values.size)
    val result = src.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(result)
    val cover = Paint()
    val regions = if (comics) emptyList() else rows.map { (text, box) ->
        RegionText(text, box.left, box.top, box.right, box.bottom)
    }
    val runs = mutableListOf<(Canvas) -> Unit>()
    for ((i, row) in rows.withIndex()) {
        currentCoroutineContext().ensureActive()
        if (values[i].isBlank() || values[i] == row.text || row.box.isEmpty) continue
        val box = Rect(row.bubble?.inkBounds ?: row.box)
        if (!box.intersect(0, 0, src.width, src.height) || box.isEmpty) continue
        val surface = if (comics) src.comicAppearance(row) else src.appearance(box, matchSource = true)
        surface.drawPaper(canvas, box, cover)
        surface.fill?.recycle()
        if (comics) {
            runs.add(ComicLettering(row, values[i], surface.ink.text)::draw)
        } else {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = surface.ink.text
                isFakeBoldText = surface.type?.bold == true
                if (surface.ink.needsShadow) {
                    val radius = (box.height() * .04f).coerceIn(.5f, 4f)
                    setShadowLayer(radius, 0f, radius / 2, 0x99000000.toInt())
                }
            }
            val anchor = PdfLayout.anchor(regions[i], regions, src.width)
            runs.add(PdfRun(values[i], box, paint, anchor)::draw)
        }
    }
    // Cover all source glyphs first. A later overlapping mask cannot erase translated text.
    for (draw in runs) {
        currentCoroutineContext().ensureActive()
        draw(canvas)
    }
    return result
}

private class PdfRun(
    value: String,
    private val box: Rect,
    private val paint: TextPaint,
    private val anchor: PdfLayout.Anchor
) {
    private val text = value.trim().replace('\n', ' ').replace('\r', ' ')

    fun draw(canvas: Canvas) {
        // Use the ink bounds instead of the font metrics. Bidi and fallback fonts are laid out
        // by Android while the translated line stays on the original printed band.
        paint.textSize = box.height() * 1.25f
        val width = kotlin.math.ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val glyphs = Rect()
        paint.getTextBounds(text, 0, text.length, glyphs)
        if (glyphs.isEmpty || layout.lineCount != 1) glyphs.set(0, 0, width, layout.height)
        else glyphs.offset(layout.getLineLeft(0).toInt(), layout.getLineBaseline(0))
        val scale = minOf(1f, box.width().toFloat() / glyphs.width(), box.height().toFloat() / glyphs.height())
        val dx = when (anchor) {
            PdfLayout.Anchor.LEFT -> box.left - glyphs.left * scale
            PdfLayout.Anchor.RIGHT -> box.right - glyphs.right * scale
            PdfLayout.Anchor.CENTER -> box.exactCenterX() - glyphs.exactCenterX() * scale
        }
        canvas.save()
        canvas.clipRect(box)
        canvas.translate(dx, box.exactCenterY() - glyphs.exactCenterY() * scale)
        canvas.scale(scale, scale)
        layout.draw(canvas)
        canvas.restore()
    }
}
