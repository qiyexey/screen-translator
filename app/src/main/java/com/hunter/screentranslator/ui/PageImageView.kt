package com.hunter.screentranslator.ui

import android.content.Context
import android.graphics.*
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.HapticFeedbackConstants
import android.view.ScaleGestureDetector
import android.view.View
import com.hunter.screentranslator.util.OcrEngine
import kotlin.math.min

/** One shared viewport for the two page images, including while translation is arriving. */
internal class PageImageView(context: Context) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pageBounds = Rect()
    private var sheet: Bitmap? = null
    private var before: Bitmap? = null
    private var split = .5f
    private var movingDivider = false
    private val density = resources.displayMetrics.density
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val accent = com.google.android.material.color.MaterialColors.getColor(this,
        androidx.appcompat.R.attr.colorPrimary, Color.DKGRAY)
    private val visibleLeft get() = maxOf(x, 0f)
    private val visibleRight get() = min(width.toFloat(), x + pageBounds.width() * fit * zoom)
    private val divider get() = visibleLeft + split * (visibleRight - visibleLeft)
    private var rows = emptyList<OcrEngine.Line>()
    var onLinePressed: ((Int) -> Unit)? = null
    private var zoom = 1f
    private var x = 0f
    private var y = 0f
    private val fit: Float get() = sheet?.let { min(width.toFloat() / it.width, height.toFloat() / it.height) } ?: 1f

    fun show(bitmap: Bitmap?, textRows: List<OcrEngine.Line> = emptyList(), compareWith: Bitmap? = null) {
        rows = textRows
        if (bitmap === sheet && before === compareWith) return
        before = compareWith
        movingDivider = false
        if (bitmap == null) split = .5f
        sheet = bitmap
        if (bitmap != null) pageBounds.set(0, 0, bitmap.width, bitmap.height)
        if (bitmap == null) reset() else clamp()
        invalidate()
    }

    private fun reset() {
        zoom = 1f
        x = 0f
        y = 0f
        clamp()
    }

    private fun clamp() {
        val src = sheet ?: return
        fun bound(value: Float, viewport: Int, extent: Float): Float =
            if (extent < viewport) (viewport - extent) / 2 else value.coerceIn(viewport - extent, 0f)
        x = bound(x, width, src.width * fit * zoom)
        y = bound(y, height, src.height * fit * zoom)
        invalidate()
    }

    private fun scale(factor: Float, centerX: Float, centerY: Float) {
        val next = (zoom * factor).coerceIn(1f, 8f)
        x = centerX - (centerX - x) * next / zoom
        y = centerY - (centerY - y) * next / zoom
        zoom = next
        clamp()
    }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            scale(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })
    private var tapped = false
    private val drag = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!pinch.isInProgress) {
                x -= distanceX
                y -= distanceY
                clamp()
            }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (!isShown || pinch.isInProgress) return
            val index = lineAt(e.x, e.y) ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLinePressed?.invoke(index)
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1f) reset() else scale(2.5f, e.x, e.y)
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tapped = true
            return true
        }
    })

    // Invert the very same transform used by onDraw, including letterboxing and pan.
    internal fun lineAt(viewX: Float, viewY: Float): Int? {
        val scale = fit * zoom
        if (scale <= 0f || rows.isEmpty() || before != null && viewX < divider) return null
        val px = (viewX - x) / scale
        val py = (viewY - y) / scale
        var best: Int? = null
        var distance = Float.POSITIVE_INFINITY
        for ((i, row) in rows.withIndex()) {
            val box = row.box
            val padding = min(box.height() * .3f, 6f * resources.displayMetrics.density / scale)
            if (px < box.left - padding || px >= box.right + padding ||
                py < box.top - padding || py >= box.bottom + padding) continue
            val delta = kotlin.math.abs(py - box.exactCenterY()) +
                kotlin.math.abs(px - px.coerceIn(box.left.toFloat(), box.right.toFloat()))
            if (delta < distance) {
                distance = delta
                best = i
            }
        }
        return best
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            movingDivider = before != null && kotlin.math.abs(event.x - divider) <= 24f * density
        }
        if (movingDivider) {
            val span = visibleRight - visibleLeft
            if (event.actionMasked == MotionEvent.ACTION_MOVE && span > 0 && event.pointerCount == 1) {
                split = ((event.x - visibleLeft) / span).coerceIn(.03f, .97f)
                invalidate()
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                movingDivider = false
            }
            return true
        }
        tapped = false
        drag.onTouchEvent(event)
        if (tapped) performClick()
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val src = sheet
        if (src == null || oldw == 0 || oldh == 0 || zoom == 1f) return reset()
        val ratio = fit / min(oldw.toFloat() / src.width, oldh.toFloat() / src.height)
        x = w / 2f + (x - oldw / 2f) * ratio
        y = h / 2f + (y - oldh / 2f) * ratio
        clamp()
    }

    private fun drawPage(canvas: Canvas, src: Bitmap) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(fit * zoom, fit * zoom)
        // Explicit pixel bounds avoid applying the display density a second time.
        canvas.drawBitmap(src, null, pageBounds, paint)
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        val src = sheet ?: return
        val original = before ?: return drawPage(canvas, src)
        val dx = divider
        canvas.save()
        canvas.clipRect(0f, 0f, dx, height.toFloat())
        drawPage(canvas, original)
        canvas.restore()
        canvas.save()
        canvas.clipRect(dx, 0f, width.toFloat(), height.toFloat())
        drawPage(canvas, src)
        canvas.restore()

        val top = maxOf(0f, y)
        val bottom = min(height.toFloat(), y + src.height * fit * zoom)
        val cy = (top + bottom) / 2
        grip.color = Color.WHITE
        grip.strokeWidth = density * 4
        canvas.drawLine(dx, top, dx, bottom, grip)
        canvas.drawCircle(dx, cy, 16 * density, grip)
        grip.color = accent
        grip.strokeWidth = density * 2
        canvas.drawLine(dx, top, dx, bottom, grip)
        canvas.drawCircle(dx, cy, 14 * density, grip)
        grip.color = Color.WHITE
        for (side in intArrayOf(-1, 1)) {
            val unit = side * density
            canvas.drawLine(dx + 3 * unit, cy - 4 * density, dx + 7 * unit, cy, grip)
            canvas.drawLine(dx + 7 * unit, cy, dx + 3 * unit, cy + 4 * density, grip)
        }
    }
}
