package com.hunter.screentranslator.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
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
internal fun Bitmap?.inkAt(box: Rect, matchSource: Boolean = false): OverlayInk {
    val bitmap = this ?: return OverlayInk.fallback
    if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return OverlayInk.fallback
    val area = Rect(box)
    if (!area.intersect(0, 0, bitmap.width, bitmap.height)) return OverlayInk.fallback
    return OverlayInk.sample(area.width(), area.height(), matchSource) { x, y ->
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

internal data class LineAppearance(val ink: OverlayInk, val type: SourceType?, val fill: Bitmap?)

/** Paint only the source ink area, leaving any extra room used for layout untouched. */
internal fun LineAppearance.drawPaper(canvas: Canvas, box: Rect, paint: Paint) {
    if (fill != null) {
        canvas.drawBitmap(fill, null, box, null)
        return
    }
    paint.color = ink.start
    paint.shader = if (ink.start == ink.end) null else LinearGradient(
        box.left.toFloat(), box.top.toFloat(),
        (if (ink.vertical) box.left else box.right).toFloat(),
        (if (ink.vertical) box.bottom else box.top).toFloat(), ink.start, ink.end, Shader.TileMode.CLAMP)
    canvas.drawRect(box, paint)
}

internal fun Bitmap?.appearance(
    box: Rect, alpha: Float = 1f, immersive: Boolean = false, matchSource: Boolean = immersive
): LineAppearance {
    val base = inkAt(box, matchSource)
    val w = box.width()
    val h = box.height()
    if (this == null || isRecycled || config == Bitmap.Config.HARDWARE || box.isEmpty ||
        !Rect(0, 0, width, height).contains(box)) return LineAppearance(base.forOpacity(alpha), null, null)
    val inspect = w >= 16 && h >= 10 && w.toLong() * h <= 350_000
    if (!inspect && alpha >= 1f) return LineAppearance(base, sourceType(box, base), null)
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, box.left, box.top, w, h)
    val surface = if (inspect) ReadingSurface.inspect(pixels, w, base, immersive) else null
    val sampled = surface?.ink ?: base
    val ink = sampled.forOpacity(alpha)
    val restored = if (immersive && inspect) {
        ReadingBlend.glossy(pixels, w, ink) ?: ReadingBlend.shaded(pixels, w, ink)
            ?: ReadingBlend.horizontal(pixels, w, ink) ?: surface?.paper
    } else surface?.paper
    val type = surface?.type ?: sourceType(box, base)
    val outline = if (immersive && inspect && type != null) ReadingBlend.outline(pixels, w, ink) else null
    val paper = if (alpha < 1f) {
        ink.compensate(pixels, w, alpha, restored)
        pixels
    } else restored
    val fill = paper?.let { Bitmap.createBitmap(it, w, h, Bitmap.Config.ARGB_8888) }
    return LineAppearance(ink, if (outline == null) type else type?.copy(outlineColor = outline), fill)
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
    original: String = "",
    readingSize: Int? = null
) : AppCompatTextView(context) {
    constructor(context: Context) : this(context, "", OverlayInk.fallback, 16)

    private val outlineColor = source?.outlineColor?.takeIf { style.paper == Paper.AUTO }
    private val density = resources.displayMetrics.density
    private val minPx = minOf(9 * density, sourceHeight * 0.65f).roundToInt().coerceAtLeast(1)
    private val maxPx = (readingSize?.toFloat() ?: minOf(source?.size?.toFloat() ?: (sourceHeight * 0.80f), 28 * density))
        .times(style.scale / 100f).roundToInt().coerceAtLeast(minPx + 1)

    init {
        text = if (style.paired && !button && original.isNotBlank() && sourceHeight >= 36 * density)
            "$original\n$translation" else translation
        val right = source?.alignRight == true && !centered && !button
        val paragraph = (source?.lineCount ?: 1) >= 3 && !centered && !button
        val vertical = if (paragraph) Gravity.TOP else Gravity.CENTER_VERTICAL
        gravity = vertical or when {
            centered || button -> Gravity.CENTER_HORIZONTAL
            right -> Gravity.END
            else -> Gravity.START
        }
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_PX, maxPx.toFloat())
        if (source != null) {
            setLineSpacing(0f, source.spacing)
            if (right) setPaddingRelative(0, 0, source.inset, 0)
            else if (!centered && !button) setPaddingRelative(source.inset, 0, 0, 0)
        }
        if ((role == ReadingRole.BODY || role == ReadingRole.STORY) && source == null && sourceHeight > 42 * density) setLineSpacing(0f, 1.08f)
        if (role == ReadingRole.MESSAGE && !centered && !button && (source?.inset ?: 0) == 0) {
            val inset = minOf((3 * density).roundToInt(), sourceHeight / 10)
            setPaddingRelative(inset, 0, inset, 0)
        }
        val weight = source?.weight ?: when {
            role == ReadingRole.HEADING -> 700
            button -> 500
            else -> 400
        }
        typeface = when {
            android.os.Build.VERSION.SDK_INT >= 28 -> Typeface.create(Typeface.DEFAULT, weight, false)
            weight >= 700 -> Typeface.DEFAULT_BOLD
            weight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            weight <= 300 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            else -> Typeface.DEFAULT
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            breakStrategy = if (role == ReadingRole.BODY || role == ReadingRole.STORY) android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
                else android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        }
        ellipsize = TextUtils.TruncateAt.END
        if (style.spacing != 100) setLineSpacing(0f, lineSpacingMultiplier * style.spacing / 100f)
        applyInk(style.paper.ink ?: ink, if (style.paper == Paper.AUTO) fill else null)
        if (style.paper == Paper.AUTO && ink.needsShadow) {
            setShadowLayer(.75f * density, 0f, .35f * density, 0x99000000.toInt())
        }
        background.alpha = style.opacity * 255 / 100
    }

    override fun onDraw(canvas: Canvas) {
        val edge = outlineColor
        val block = layout
        if (edge != null && block != null && block.lineCount > 0) {
            val state = canvas.save()
            val color = paint.color
            val style = paint.style
            val join = paint.strokeJoin
            val width = paint.strokeWidth
            try {
                canvas.translate(compoundPaddingLeft.toFloat(), (baseline - block.getLineBaseline(0)).toFloat())
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = (textSize * .11f).coerceIn(1f, 2.5f * density)
                paint.color = edge
                block.draw(canvas)
            } finally {
                paint.color = color
                paint.style = style
                paint.strokeJoin = join
                paint.strokeWidth = width
                canvas.restoreToCount(state)
            }
        }
        super.onDraw(canvas)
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

    /** Preserve the measured type size before reducing it. Keep manual spacing intact. */
    fun fitInline(width: Int, height: Int) {
        fitPair(width, height)
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        if (text.length in 2..1600 && text.toString() == translation) {
            val single = paint.measureText(translation)
            if (single > available && !button && role != ReadingRole.BUTTON &&
                height >= maxPx * 1.9f && style.spacing == 100 && lineSpacingMultiplier > 1f) {
                val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, available)
                    .setBreakStrategy(breakStrategy).setIncludePad(false).build()
                val spacing = ReadingFit.spacing(lineSpacingMultiplier, height, layout.height, layout.lineCount)
                if (spacing < lineSpacingMultiplier) setLineSpacing(0f, spacing)
            }
            if (single > available && height < maxPx * 1.9f && text.length in 3..60 &&
                translation.all { it.code in 32..126 || it in '一'..'鿿' || it in 'ぁ'..'ヿ' }) {
                val tracking = (available - single) / (maxPx * (text.length - 1))
                if (tracking >= -.035f) letterSpacing = tracking
            }
        }
        fit(height)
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
