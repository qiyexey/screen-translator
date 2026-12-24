package com.hunter.screentranslator.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.hunter.screentranslator.App
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Only attach the font toolbar while editing. All gestures start on the caption itself. */
internal class CaptionEditor(
    private val ctx: Context,
    private val wm: WindowManager,
    private val caption: LiveCaptionView,
    private val onMode: () -> Unit,
    private val onMove: (CaptionBox) -> Unit,
    private val onSave: (CaptionBox) -> Unit
) {
    private fun dp(n: Int) = (ctx.resources.displayMetrics.density * n).roundToInt()
    private val tools = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(0xfa102b3c.toInt())
            setStroke(dp(1), 0xb382e1d2.toInt())
            cornerRadius = dp(18).toFloat()
        }
    }
    private val params = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        format = PixelFormat.TRANSLUCENT
        gravity = Gravity.TOP or Gravity.START
    }
    private var attached = false
    private var bounds: CaptionBox? = null
    private var source: CaptionBox? = null
    private var sw = 1
    private var sh = 1
    private var start: CaptionBox? = null
    private var anchor: CaptionBox? = null
    private var contacts = Contacts(0f, 0f)
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var moved = false
    private var sizeLabel: TextView? = null
    var editing = false
        private set
    val busy get() = start != null || (editing && toolsOverlap())
    private val timeout = Runnable { if (start == null) edit(false) }

    fun place(box: CaptionBox, roi: CaptionBox, screenW: Int, screenH: Int) {
        sw = screenW
        sh = screenH
        bounds = box.fit(sw, sh)
        source = roi
        start = null
        anchor = null
        position()
    }

    fun overlapsSource(): Boolean {
        val roi = source ?: return false
        return bounds?.overlaps(roi) == true || toolsOverlap()
    }

    fun toolsOverlap(): Boolean {
        val roi = source ?: return false
        return attached && CaptionBox(params.x, params.y, params.width, params.height).overlaps(roi)
    }

    private fun position() {
        val box = bounds ?: return
        val roi = source ?: return
        if (!editing) return
        val h = dp(44)
        val w = dp(278)
        val dock = box.dock(w, h, dp(3), sw, sh, roi)
        params.x = dock.x
        params.y = dock.y
        params.width = dock.width
        params.height = dock.height
        runCatching {
            if (attached) wm.updateViewLayout(tools, params) else {
                wm.addView(tools, params)
                attached = true
            }
        }.onFailure { Log.w("ScreenTranslator", "无法摆放译文工具", it) }
    }

    fun hide(hidden: Boolean) {
        tools.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    fun detach() {
        tools.removeCallbacks(timeout)
        if (attached) runCatching { wm.removeView(tools) }
        attached = false
    }

    private fun refreshTimeout() {
        tools.removeCallbacks(timeout)
        if (editing) tools.postDelayed(timeout, 20_000)
    }

    fun edit(active: Boolean) {
        if (active && bounds == null) return
        if (editing != active) {
            editing = active
            start = null
            if (active) {
                rebuild()
                position()
            } else detach()
            onMode()
        }
        refreshTimeout()
    }

    private fun button(label: String, description: String, weight: Float = 1f, click: () -> Unit): TextView {
        val button = TextView(ctx).apply {
            text = label
            contentDescription = description
            gravity = Gravity.CENTER
            textSize = 14f
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xffedfffb.toInt())
            setOnClickListener { refreshTimeout(); click() }
        }
        tools.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight))
        return button
    }

    private fun rebuild() {
        tools.removeAllViews()
        sizeLabel = null
        button("A−", "减小字号") { resizeText(-1) }
        sizeLabel = button("", "当前字号，点按恢复自动", 1.35f) { resizeText(0) }
        button("A+", "增大字号") { resizeText(1) }
        button("自动", "自动字号") { resizeText(0) }
        val direct = App.prefs.liveOverlayTouchable
        button(if (direct) "穿透" else "手势", if (direct) "开启触摸穿透" else "恢复直接手势") {
            App.prefs.liveOverlayTouchable = !direct
            edit(false)
            android.widget.Toast.makeText(ctx, if (direct) "已穿透，通知栏可调译文框" else "已恢复双指缩放",
                android.widget.Toast.LENGTH_SHORT).show()
        }
        button("完成", "结束调整") { edit(false) }.setTextColor(0xff82e1d2.toInt())
        updateSizeLabel()
    }

    private fun updateSizeLabel() {
        val sp = App.prefs.liveCaptionSp
        sizeLabel?.text = if (sp == 0) "自适应" else sp.toString() + "sp"
    }

    private fun resizeText(delta: Int) {
        val prefs = App.prefs
        val old = prefs.liveCaptionSp.takeIf { it > 0 } ?: caption.currentSp
        prefs.liveCaptionSp = if (delta == 0) 0 else (old + delta).coerceIn(10, 48)
        caption.applyStyle()
        updateSizeLabel()
    }

    // Use raw coordinates: the window itself moves and resizes underneath the fingers.
    // On POINTER_UP the lifted finger is still in the event, so exclude it when rebasing.
    private fun sample(e: MotionEvent): Contacts {
        val skip = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        val a = if (skip == 0) 1 else 0
        val b = if (skip == a + 1) a + 2 else a + 1
        val x = e.rawX + e.getX(a) - e.x
        val y = e.rawY + e.getY(a) - e.y
        if (b >= e.pointerCount) return Contacts(x, y)
        val dx = e.getX(b) - e.getX(a)
        val dy = e.getY(b) - e.getY(a)
        return Contacts(x + dx / 2, y + dy / 2, hypot(dx, dy).coerceAtLeast(slop.toFloat()))
    }

    fun touch(e: MotionEvent, click: () -> Unit): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = bounds ?: return false
                anchor = start
                contacts = sample(e)
                moved = false
                tools.removeCallbacks(timeout)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                anchor = bounds
                contacts = sample(e)
                moved = true
            }
            MotionEvent.ACTION_MOVE -> {
                val initial = anchor ?: return false
                val current = sample(e)
                if (!moved && hypot(current.x - contacts.x, current.y - contacts.y) <= slop) return true
                moved = true
                val box = initial.transform(contacts, current, sw, sh, dp(96), dp(48))
                if (bounds != box) {
                    bounds = box
                    onMove(box)
                    position()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                val initial = start ?: return false
                start = null
                anchor = null
                if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                    bounds = initial
                    onMove(initial)
                    position()
                } else if (!moved) click()
                else if (initial != bounds) bounds?.let(onSave)
                refreshTimeout()
            }
        }
        return true
    }
}
