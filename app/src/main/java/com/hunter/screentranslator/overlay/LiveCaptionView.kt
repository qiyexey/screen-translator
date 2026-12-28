package com.hunter.screentranslator.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.hunter.screentranslator.App
import com.hunter.screentranslator.util.LiveOverlayMode
import com.hunter.screentranslator.util.GameAppearance
import kotlin.math.roundToInt

/** Shared by the actual window and its settings preview. Never intercept game touches. */
class LiveCaptionView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val indicator = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var body = ""
    private var notice = false
    private var scale = 1f
    private var fixedSp = 0
    var currentSp = 23
        private set
    private var block: StaticLayout? = null
    private var pages = emptyList<IntRange>()
    private var page = 0
    private val advance = Runnable {
        if (pages.size > 1) {
            page = (page + 1) % pages.size
            invalidate()
            schedule()
        }
    }

    private var mode = "panel"
    private var source = GameAppearance.preview

    internal fun matchSource(value: GameAppearance, sameDialogue: Boolean) {
        val next = if (sameDialogue) source.recolor(value) else value
        if (source == next) return
        val relayout = source.centered != next.centered || source.lineFraction != next.lineFraction
        source = next
        applyStyle()
        if (relayout) rebuild()
    }

    fun applyStyle() {
        val prefs = App.prefs
        val style = CaptionStyle.entries.find { it.name == prefs.liveCaptionStyle } ?: CaptionStyle.MIST
        val oldMode = mode
        mode = prefs.activeDisplay
        val colors = style.colors(prefs.liveOverlayAlpha, prefs.liveOverlayMode == LiveOverlayMode.COVER)
        background = when (mode) {
            "native" -> GradientDrawable().apply { setColor(0xff000000.toInt() or source.background) }
            "cinema" -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0, (prefs.liveOverlayAlpha * 95).roundToInt() shl 24, 0))
            else -> GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x66000000 or style.accent)
            }
        }
        paint.color = (0xff shl 24) or when (mode) {
            "native" -> source.ink
            "cinema" -> 0xffffff
            else -> style.ink
        }
        val shadow = if (mode == "panel" && style.light) 0xccffffff.toInt() else 0xd9000000.toInt()
        paint.setShadowLayer(1.8f * density, 0f, .6f * density, shadow)
        if (mode == "native" && !source.needsShadow) paint.clearShadowLayer()
        indicator.color = if (mode == "panel") (0xff shl 24) or style.accent else paint.color
        indicator.strokeWidth = 2 * density
        val previousFixed = fixedSp
        fixedSp = prefs.liveCaptionSp
        val previous = scale
        scale = prefs.liveTextScale
        if (oldMode != mode || previous != scale || previousFixed != fixedSp) rebuild() else invalidate()
    }

    fun show(text: String, isNotice: Boolean = false) {
        if (text == body && isNotice == notice) return
        body = text
        notice = isNotice
        contentDescription = text
        rebuild()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = rebuild()

    private fun rebuild() {
        removeCallbacks(advance)
        page = 0
        block = null
        pages = emptyList()
        invalidate()
        if (width <= 0 || height <= 0 || body.isBlank()) return
        val available = width - minOf(dp(28), width / 6)
        val room = height - minOf(dp(16), height / 5)
        val range = when {
            fixedSp > 0 -> fixedSp..fixedSp
            notice -> 13..18
            mode == "native" -> {
                val sizes = CaptionLayout.sizes(scale)
                val sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
                val target = (source.lineFraction * height * scale / sp).roundToInt()
                sizes.first..target.coerceIn(sizes)
            }
            else -> CaptionLayout.sizes(scale)
        }
        fun layout(size: Int, centered: Boolean = false): StaticLayout {
            paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                size.toFloat(), resources.displayMetrics)
            return StaticLayout.Builder.obtain(body, 0, body.length, paint, available)
                .setAlignment(if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .apply {
                    if (android.os.Build.VERSION.SDK_INT >= 29)
                        setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED)
                }
                .setIncludePad(false)
                .setLineSpacing(0f, 1.09f)
                .build()
        }

        // Prefer the largest size that fits a complete caption. Preserve the reading floor
        // for longer passages, except when the window can't even hold one line.
        var lo = range.first
        var hi = range.last
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (layout(mid).height <= room) lo = mid else hi = mid - 1
        }
        var text = layout(lo)
        while (lo > 10 && text.getLineTop(1) > room) text = layout(--lo)
        val center = when (mode) {
            "cinema" -> true
            "native" -> source.centered
            else -> text.lineCount <= 2 && '\n' !in body
        }
        if (center) text = layout(lo, true)
        currentSp = lo
        block = text
        pages = CaptionLayout.pages(text.lineCount, room, text::getLineTop)
        schedule()
    }

    private fun schedule() {
        removeCallbacks(advance)
        if (!isAttachedToWindow || pages.size < 2) return
        val text = block ?: return
        val lines = pages[page]
        val length = text.getLineEnd(lines.last) - text.getLineStart(lines.first)
        postDelayed(advance, CaptionLayout.dwellMs(length))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        schedule()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(advance)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val text = block ?: return
        val lines = pages[page]
        val top = text.getLineTop(lines.first)
        val bottom = text.getLineTop(lines.last + 1)
        canvas.save()
        canvas.translate((width - text.width) / 2f, (height - (bottom - top)) / 2f - top)
        canvas.clipRect(-dp(4), top, text.width + dp(4), bottom)
        if (mode == "cinema") {
            val fill = paint.color
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = maxOf(2f * density, paint.textSize * .115f)
            paint.style = Paint.Style.STROKE
            paint.color = 0xff000000.toInt()
            text.draw(canvas)
            paint.style = Paint.Style.FILL
            paint.color = fill
        }
        text.draw(canvas)
        canvas.restore()
        if (pages.size > 1) {
            val length = minOf(width * .55f, dp(100).toFloat())
            val start = (width - length) / 2
            val y = height - dp(4).toFloat()
            indicator.alpha = 70
            canvas.drawLine(start, y, start + length, y, indicator)
            indicator.alpha = 255
            val step = length / pages.size
            canvas.drawLine(start + page * step, y, start + (page + 1) * step, y, indicator)
        }
    }
}
