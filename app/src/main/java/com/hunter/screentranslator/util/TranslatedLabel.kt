package com.hunter.screentranslator.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import androidx.core.widget.TextViewCompat
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import androidx.appcompat.widget.AppCompatTextView
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Coordinates are exclusive at the right and bottom, including downscaled OCR captures. */
internal fun Bitmap?.inkAt(box: Rect): OverlayInk {
    val bitmap = this ?: return OverlayInk.fallback
    if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return OverlayInk.fallback
    val area = Rect(box)
    if (!area.intersect(0, 0, bitmap.width, bitmap.height)) return OverlayInk.fallback
    return OverlayInk.sample(area.width(), area.height()) { x, y ->
        bitmap.getPixel(area.left + x, area.top + y)
    }
}

internal fun Bitmap?.sourceType(box: Rect, ink: OverlayInk): SourceType? {
    val bmp = this ?: return null
    if (bmp.isRecycled || bmp.config == Bitmap.Config.HARDWARE ||
        !Rect(0, 0, bmp.width, bmp.height).contains(box)) return null
    val row = IntArray(box.width())
    return SourceType.measure(box.width(), box.height(), ink) { y ->
        bmp.getPixels(row, 0, row.size, box.left, box.top + y, row.size, 1)
        row
    }
}

/** Only extend into a verified flat strip. Never sample beyond the image or a known neighbour. */
internal fun Bitmap.blankRight(area: Rect, ink: OverlayInk, limit: Int): Int {
    if (ink.start != ink.end || area.isEmpty || area.height() > 160) return 0
    val span = minOf(limit, width, area.right + minOf(320, area.height() * 6)) - area.right
    if (span <= 2) return 0
    val strip = IntArray(span * area.height())
    getPixels(strip, 0, span, area.right, area.top, span, area.height())
    return (ink.clearColumns(strip, span) - 2).coerceAtLeast(0)
}

/** The same label renderer serves screen reading, selected regions, photos and camera frames. */
internal class TranslatedLabel(
    context: Context,
    val translation: String,
    ink: OverlayInk,
    private val sourceHeight: Int,
    centered: Boolean = false,
    private val button: Boolean = false,
    fill: Bitmap? = null,
    source: SourceType? = null,
    private val role: ReadingRole = ReadingRole.NORMAL,
    private val style: ReadingStyle = ReadingStyle(),
    original: String = ""
) : AppCompatTextView(context) {
    constructor(context: Context) : this(context, "", OverlayInk.fallback, 16)

    private val density = resources.displayMetrics.density
    private val minPx = minOf(9 * density, sourceHeight * 0.65f).roundToInt().coerceAtLeast(1)
    private val maxPx = minOf(source?.size?.toFloat() ?: (sourceHeight * 0.80f), density * when { button -> 18; role == ReadingRole.HEADING -> 34; role == ReadingRole.MESSAGE -> 21; else -> 28 })
        .times(style.scale / 100f).roundToInt().coerceAtLeast(minPx + 1)

    init {
        text = if (style.paired && !button && original.isNotBlank() && sourceHeight >= 36 * density)
            "$original\n$translation" else translation
        gravity = Gravity.CENTER_VERTICAL or if (centered || button) Gravity.CENTER_HORIZONTAL else Gravity.START
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_PX, maxPx.toFloat())
        if (source != null) {
            setLineSpacing(0f, source.spacing)
            if (!centered && !button) setPaddingRelative(source.inset, 0, 0, 0)
        }
        if (role == ReadingRole.BODY && source == null && sourceHeight > 42 * density) setLineSpacing(0f, 1.08f)
        if (role == ReadingRole.MESSAGE && !centered && !button && (source?.inset ?: 0) == 0) {
            val inset = minOf((3 * density).roundToInt(), sourceHeight / 10)
            setPaddingRelative(inset, 0, inset, 0)
        }
        if (role == ReadingRole.HEADING || source?.bold == true) typeface = Typeface.DEFAULT_BOLD
        else if (button) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            breakStrategy = if (role == ReadingRole.BODY) android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
                else android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        }
        ellipsize = TextUtils.TruncateAt.END
        if (style.spacing != 100) setLineSpacing(0f, lineSpacingMultiplier * style.spacing / 100f)
        applyInk(style.paper.ink ?: ink, if (style.paper == Paper.AUTO) fill else null)
        background.alpha = style.opacity * 255 / 100
    }

    fun applyInk(ink: OverlayInk, fill: Bitmap?) {
        setTextColor(ink.text)
        background = if (fill != null) BitmapDrawable(resources, fill).apply {
            gravity = Gravity.FILL
            isFilterBitmap = true
        } else GradientDrawable().apply {
            if (ink.start == ink.end) setColor(ink.start)
            else {
                orientation = if (ink.vertical) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.LEFT_RIGHT
                colors = intArrayOf(ink.start, ink.end)
            }
            if (button) cornerRadius = minOf(sourceHeight * 0.25f, 8 * density)
        }
    }

    /** Keep the compensation bitmap aligned to the original text even when the label grows. */
    fun extraWidth(available: Int, sourceWidth: Int): Int {
        if (available <= 0) return 0
        val extra = (ceil(paint.measureText(text.toString())).toInt() + 2 - sourceWidth).coerceIn(0, available)
        if (extra > 0) {
            background = InsetDrawable(background, 0, 0, extra, 0)
            setPadding(0, 0, 0, 0)
        }
        return extra
    }

    fun fitPair(width: Int, height: Int) {
        if (!style.paired || text.toString() == translation) return
        val measure = android.text.TextPaint(paint).apply { textSize = minPx.toFloat() }
        val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, measure,
            (width - paddingLeft - paddingRight).coerceAtLeast(1))
            .setLineSpacing(0f, lineSpacingMultiplier).setIncludePad(false).build()
        if (layout.height > height || (role == ReadingRole.HEADING && layout.lineCount > 2) ||
            layout.lineCount > (height / (minPx * 1.15f)).toInt()) text = translation
    }

    fun fit(heightPx: Int, lines: Int = Int.MAX_VALUE) {
        val limit = when (role) {
            ReadingRole.BUTTON -> 1
            ReadingRole.HEADING -> 2
            else -> lines
        }
        maxLines = (heightPx / (minPx * 1.15f)).toInt().coerceIn(1, minOf(lines, limit))
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX)
    }

    /** Expand only into available space, reserving neighbouring text even before it is translated. */
    fun fittedBox(source: Rect, width: Int, height: Int, neighbors: Sequence<Rect>): Rect {
        fun Rect.bounds() = LabelBounds(left, top, right, bottom)
        val wanted = ceil(paint.measureText(text.toString())).toInt() + 2
        val box = source.bounds().fit(width, height, wanted, lineHeight, neighbors.map { it.bounds() }.toList())
        fit(box.height, 4)
        return Rect(box.left, box.top, box.right, box.bottom)
    }
}
