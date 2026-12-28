package com.hunter.screentranslator.util

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.util.Locale

/** Lay out once in source pixels so the full page and editable overlay use identical breaks. */
internal class ComicLettering(row: OcrEngine.Line, value: String, textColor: Int) {
    private val box = row.box
    private val prose = ComicBreaks.clean(value)
    private val tokens = if (row.bubble?.vertical == true) ComicBreaks.verticalTokens(prose) else null
    private val vertical = tokens != null
    private val text = tokens?.let(ComicBreaks::cellText) ?: prose
    private val fixed = vertical || ComicBreaks.supported(text)
    private val emphasis = row.bubble?.bold == true || vertical && text.length <= 8 &&
        (row.text.any { it in "！!" } || prose.any { it in "！!" })
    private val step = if (vertical && text.length > 12) 1.04f else 1.08f
    private val column = if (vertical && text.length > 12) 1.19f else 1.28f
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = textColor
        typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.SANS_SERIF, if (emphasis) 700 else 500, false)
            else if (emphasis) Typeface.DEFAULT_BOLD
            else Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val preferred = (row.bubble?.glyphSize ?: minOf(box.width(), box.height())) * when {
        vertical && emphasis -> 1.27f
        vertical && text.length <= 5 -> 1.19f
        else -> 1.08f
    }
    private val width = (box.width() * .96f).toInt().coerceAtLeast(1)
    private val height = (box.height() * .96f).coerceAtLeast(1f)
    private val cells = if (fixed) cellLines() else emptyList()
    private val block = if (fixed) null else shapedText()
    private val bounds = Rect()

    fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(box)
        canvas.translate(box.exactCenterX(), box.exactCenterY())
        if (block != null) {
            val maxWidth = (0 until block.lineCount).maxOf { block.getLineWidth(it) }.coerceAtLeast(1f)
            val scale = minOf(1f, height / block.height, width / maxWidth)
            canvas.scale(scale, scale)
            canvas.translate(-width / 2f, -block.height / 2f)
            block.draw(canvas)
        } else {
            val size = paint.textSize
            val longest = cells.maxOf { it.length }
            var index = 0
            for ((line, part) in cells.withIndex()) {
                val offset = (line - (cells.size - 1) / 2f) * size
                if (vertical) {
                    val span = if (longest - part.length > 1) part.length else longest
                    val first = (span - 1) / 2f
                    for (i in part.indices) {
                        drawVertical(canvas, tokens!![index++], -offset * column, (i - first) * size * step)
                    }
                } else {
                    // Centre the visible lettering, including the half-empty cell after a full stop.
                    paint.getTextBounds(part, 0, part.length, bounds)
                    canvas.drawText(part, -bounds.exactCenterX(),
                        offset * LEADING - (paint.ascent() + paint.descent()) / 2f, paint)
                }
            }
        }
        canvas.restore()
    }

    private fun drawVertical(canvas: Canvas, part: String, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        val ch = part.first()
        if (ch in "…—ー〜～「」『』（）【】《》〈〉：") canvas.rotate(90f)
        paint.getTextBounds(part, 0, part.length, bounds)
        if (part.length == 2) canvas.scale(minOf(1f, paint.textSize * .95f / bounds.width().coerceAtLeast(1)), 1f)
        if (ch in "，。、") {
            val inset = paint.textSize * .36f
            canvas.drawText(part, inset - bounds.right, -inset - bounds.top, paint)
        } else {
            canvas.drawText(part, -bounds.exactCenterX(), -bounds.exactCenterY(), paint)
        }
        canvas.restore()
    }

    private fun cellLines(): List<String> {
        val ends = BooleanArray(text.length + 1)
        val locale = if (text.any { it in 'ぁ'..'ヺ' }) Locale.JAPANESE else Locale.CHINESE
        val words = BreakIterator.getWordInstance(locale)
        words.setText(text)
        var index = words.first()
        while (index != BreakIterator.DONE) {
            ends[index] = true
            index = words.next()
        }
        var best = listOf(text)
        var score = 0f
        // Try compact and slightly more spacious breaks, keeping similar-sized dialogue consistent.
        val widths = sortedSetOf<Int>()
        for (n in 1..minOf(12, text.length)) {
            val span = (text.length + n - 1) / n
            widths.add(span)
            if (span < text.length) widths.add(span + 1)
        }
        if (vertical) text.forEachIndexed { i, ch ->
            if (ch in "，。、！？") widths.add(i + 1)
        }
        for (capacity in widths) {
            val lines = ComicBreaks.wrap(text, capacity, ends) ?: continue
            val longest = lines.maxOf { it.length }
            val w = if (vertical) 1f + (lines.size - 1) * column else longest.toFloat()
            val h = if (vertical) longest * step else lines.size * LEADING
            val size = minOf(preferred, width / w, height / h)
            val extra = if (vertical) .075f else .05f
            val quality = size / (1f + (lines.size - 1) * extra + ComicBreaks.breakPenalty(lines, ends))
            if (quality > score) {
                score = quality
                best = lines
                paint.textSize = size
            }
        }
        return best
    }

    /** Preserve shaping, direction and clusters for mixed-language text. Never ellipsize dialogue. */
    private fun shapedText(): StaticLayout {
        val prose = text.replace(Regex("(?i)(?<=\\d) +(?=[ap]m\\b)"), "\u00a0")
        fun layout(size: Float): StaticLayout {
            paint.textSize = size
            return StaticLayout.Builder.obtain(prose, 0, prose.length, paint, width)
                .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.04f)
                .apply {
                    if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true)
                    if (Build.VERSION.SDK_INT >= 29) setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED)
                }.build()
        }
        fun fits(block: StaticLayout) = block.height <= height &&
            (0 until block.lineCount).all { block.getLineWidth(it) <= width + .5f }
        val high = minOf(preferred, height)
        val initial = layout(high)
        if (fits(initial)) return initial
        var lo = 1f
        var hi = high
        repeat(9) {
            val mid = (lo + hi) / 2
            if (fits(layout(mid))) lo = mid else hi = mid
        }
        return layout(lo)
    }

    private companion object {
        const val LEADING = 1.23f
    }
}
