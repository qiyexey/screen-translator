package com.hunter.screentranslator.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.hunter.screentranslator.util.Experience
import kotlin.math.roundToInt

/** The settings sample and non-interactive video window share the same typography. */
class VideoSubtitleView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun line(primary: Boolean) = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        typeface = if (primary) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        setLineSpacing(dp(2).toFloat(), 1f)
        textDirection = TEXT_DIRECTION_FIRST_STRONG
        this@VideoSubtitleView.addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    private val source = line(false)
    private val translation = line(true)
    private var appearance = -1
    private var targetSp = 20
    private val measuringPaint = android.text.TextPaint()

    // Auto-size on a WRAP_CONTENT TextView can stick to the previous short line's
    // width. Fit against the available video width before wrapping the window.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screen = resources.displayMetrics
        val limit = minOf(screen.widthPixels - dp(24), dp(760)).coerceAtLeast(1)
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> limit
            else -> minOf(MeasureSpec.getSize(widthMeasureSpec), limit)
        }
        val content = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        fun fit(view: TextView, maxSp: Int, minSp: Int) {
            if (view.visibility == GONE) return
            val paint = measuringPaint
            paint.set(view.paint)
            for (sp in maxSp downTo minSp) {
                paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp.toFloat(), screen)
                val lines = android.text.StaticLayout.Builder.obtain(view.text, 0, view.length(), paint, content)
                    .setMaxLines(3).build().lineCount
                if (lines <= 2 || sp == minSp) {
                    if (view.textSize != paint.textSize) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, paint.textSize)
                    break
                }
            }
        }
        fit(source, targetSp - 3, maxOf(12, targetSp - 7))
        fit(translation, targetSp, targetSp - 4)
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), heightMeasureSpec)
    }
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(7), dp(14), dp(8))
        (translation.layoutParams as LayoutParams).topMargin = dp(3)
    }

    fun show(original: String, translated: String, bilingual: Boolean) {
        val style = Experience.subtitleStyle
        val size = Experience.subtitleSize
        val key = style * 10 + size
        if (appearance != key) {
            appearance = key
            background = when (style) {
                1 -> null
                else -> GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat()
                    setColor(if (style == 2) 0xFA080A0D.toInt() else 0xBF101723.toInt())
                    if (style == 0) setStroke(1, 0x28FFFFFF)
                }
            }
            targetSp = 17 + size * 3
            requestLayout()
            source.setTextColor(if (style == 0) 0xFFD1E4F5.toInt() else Color.WHITE)
            translation.setTextColor(if (style == 2) 0xFFFFE88C.toInt() else Color.WHITE)
            for (view in listOf(source, translation)) {
                view.setShadowLayer(dp(if (style == 1) 4 else 2).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
            }
        }
        val distinct = translated.isNotBlank() && original != translated && original.isNotBlank()
        source.visibility = if (bilingual && distinct) VISIBLE else GONE
        source.text = if (source.visibility == VISIBLE) original else ""
        translation.text = translated.ifBlank { original }
    }
}
