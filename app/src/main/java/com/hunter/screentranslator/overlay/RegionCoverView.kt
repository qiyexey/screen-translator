package com.hunter.screentranslator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import com.hunter.screentranslator.util.OverlayInk
import com.hunter.screentranslator.util.TranslatedLabel
import com.hunter.screentranslator.util.SourceType
import com.hunter.screentranslator.util.ReadingRole
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 框选翻译的「覆盖原文」呈现（v1.29.2）：全屏透明窗口，把每行译文盖在原文所在位置。
 *
 * 视觉与图片翻译的原位覆盖一致（不透明贴片、宽高不小于原文框、明暗随原文底色），
 * 但这里是在**别的 App 上面**盖，所以多两件事：
 *  - 坐标直接用屏幕绝对坐标（与 [RegionSelectView] 同一套窗口参数，FLAG_LAYOUT_IN_SCREEN 铺满）；
 *  - 沉浸模式使用不可触摸的无障碍浮层，贴片裁到控件范围，保留原应用交互。
 *  - 普通框选窗口会拦截触摸：**点一下关闭**、**按住看原文**（松手恢复），不会误点到下面的 App。
 */
class RegionCoverView(
    ctx: Context,
    private val immersive: Boolean = false,
    private val projection: Boolean = false,
    private val onDismiss: () -> Unit
) : FrameLayout(ctx) {
    constructor(context: Context) : this(context, false, false, {})


    /** 一行：屏幕坐标 + 采样得到的原文底色 */
    data class Line(
        val box: Rect,
        val ink: OverlayInk,
        val button: Boolean = false,
        val centered: Boolean = false,
        val fill: Bitmap? = null,
        val extra: Int = 0,
        val source: SourceType? = null,
        val role: ReadingRole = ReadingRole.NORMAL,
        val translationKey: String = "",
        val original: String = "",
        val readingSize: Int? = null
    )

    val wmParams: WindowManager.LayoutParams = WindowManager.LayoutParams().apply {
        type = if (immersive && !projection) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (immersive) {
            if (projection) {
                // Ordinary application overlays must respect the platform touch opacity limit.
                alpha = if (android.os.Build.VERSION.SDK_INT >= 31) {
                    context.getSystemService(android.hardware.input.InputManager::class.java)
                        .maximumObscuringOpacityForTouch.coerceAtMost(0.8f)
                } else 1f
            }
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        gravity = Gravity.TOP or Gravity.START
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        // 关掉窗口动画：出现/消失都要干脆，否则关闭后立刻再框选会截到半透明的旧贴片
        windowAnimations = 0
    }

    private var lines: List<Line> = emptyList()
    private val chips = HashMap<Int, TranslatedLabel>()
    internal var readingStyle = com.hunter.screentranslator.util.ReadingStyle()
    internal fun pairs() = chips.keys.sorted().mapNotNull { i ->
        val line = lines.getOrNull(i) ?: return@mapNotNull null
        if (line.original.isBlank()) null else line to chips.getValue(i).translation
    }
    private var peeking = false

    private val pendingStroke = Paint().apply {
        color = Color.parseColor("#CC1E88E5")
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.5f)
        isAntiAlias = true
    }
    private val drawRect = RectF()
    private val pendingFill = Paint().apply {
        color = Color.parseColor("#331E88E5")
        style = Paint.Style.FILL
    }

    private val tvStatus = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        textSize = 13f
        setPadding(dp(16), dp(8), dp(16), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.parseColor("#CC1C1C1E"))
        }
    }

    private val hideStatus = Runnable { tvStatus.visibility = GONE }
    private val startPeek = Runnable { setPeek(true) }

    init {
        if (immersive) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            tvStatus.visibility = GONE
        }
        setWillNotDraw(immersive)
        addView(tvStatus, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(48)
        })
    }

    fun attachToWindow(wm: WindowManager) {
        wm.addView(this, wmParams)
    }

    fun detachFromWindow(wm: WindowManager) {
        removeCallbacks(hideStatus)
        removeCallbacks(startPeek)
        runCatching { wm.removeView(this) }
    }

    /** 设定要盖的行（先画出待翻译的框），旧贴片全部清掉 */
    fun setLines(newLines: List<Line>) {
        if (immersive) {
            if (childCount > 1) removeViews(1, childCount - 1)
        } else chips.values.forEach { removeView(it) }
        chips.clear()
        lines = newLines
        invalidate()
    }

    /** Keep existing views attached while the source list moves or inserts rows. */
    internal fun retainRows(boxes: List<Rect>, matches: Map<Int, Int>) {
        val before = chips.toMap()
        val previous = lines
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        chips.clear()
        lines = boxes.mapIndexed { index, box ->
            val old = matches[index]
            val chip = before[old]
            if (old == null || chip == null) return@mapIndexed Line(box, OverlayInk.fallback)
            val line = previous[old]
            if (line.box.top != box.top) {
                val params = chip.layoutParams as LayoutParams
                params.topMargin = box.top - origin[1]
                chip.layoutParams = params
            }
            chips[index] = chip
            if (line.box == box) line else line.copy(box = box)
        }
        val kept = chips.values.toSet()
        before.values.filterNot { it in kept }.forEach { removeView(it) }
    }

    internal fun retainedLine(index: Int): Line? = if (chips.containsKey(index)) lines[index] else null

    /** Exact screen bounds requested by showInline, before the next layout pass. */
    internal fun pendingChipBounds(index: Int): Rect? {
        val params = chips[index]?.layoutParams as? LayoutParams ?: return null
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        val left = origin[0] + if (layoutDirection == LAYOUT_DIRECTION_RTL) {
            width - params.marginStart - params.width
        } else params.marginStart
        val top = origin[1] + params.topMargin
        return Rect(left, top, left + params.width, top + params.height)
    }

    /** The measured label may use only part of the expansion space beside the source. */
    internal fun visibleChipBounds(index: Int): Rect? {
        val chip = chips[index] ?: return null
        if (!chip.isShown || chip.width <= 0 || chip.height <= 0) return null
        val pos = IntArray(2)
        chip.getLocationOnScreen(pos)
        return Rect(pos[0], pos[1], pos[0] + chip.width, pos[1] + chip.height)
    }

    internal fun updateLines(updated: List<Line>) {
        check(updated.size == lines.size)
        lines = updated
    }

    internal fun publish(index: Int, line: Line, value: String) {
        if (index !in lines.indices) return
        lines = lines.toMutableList().apply { set(index, line) }
        showChip(index, value)
    }

    val hasTranslations: Boolean get() = chips.isNotEmpty()
    internal var incomplete = 0
        private set

    internal fun updateIncomplete(count: Int) {
        val notify = count > 0 && incomplete == 0
        incomplete = count
        if (notify) android.widget.Toast.makeText(context,
            "有 $count 行未翻译，双击悬浮球可重试", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 把第 [index] 行的译文盖上去 */
    fun showChip(index: Int, translated: String) {
        val line = lines.getOrNull(index) ?: return
        if (immersive) {
            showInline(index, line, translated)
            return
        }
        val box = line.box
        chips.remove(index)?.let { removeView(it) }

        val screenW = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val screenH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val visible = Rect(box)
        if (!visible.intersect(0, 0, screenW, screenH)) return
        val chip = TranslatedLabel(context, translated, line.ink, visible.height())
        chip.visibility = if (peeking) INVISIBLE else VISIBLE
        val bounds = chip.fittedBox(visible, screenW, screenH, lines.asSequence().map { it.box })
        addView(chip, LayoutParams(bounds.width(), bounds.height()).apply {
            leftMargin = bounds.left
            topMargin = bounds.top
        })
        chips[index] = chip
        // 状态条始终在最上层，不被贴片挡住
        tvStatus.bringToFront()
        invalidate()
    }

    // Use the actual window origin (including cutouts), never expand over adjacent controls.
    private fun showInline(index: Int, line: Line, translated: String) {
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        val box = Rect(line.box).apply { offset(-origin[0], -origin[1]) }
        if (!box.intersect(0, 0, width, height) || box.width() < dp(10)) return
        if (!fitsInlineHeight(projection, line.box.height(), box.height(), dp(10))) return
        val chip = TranslatedLabel(context, translated, line.ink, box.height(), line.centered, line.button,
            line.fill, line.source, line.role, readingStyle, line.original, line.readingSize)
        chip.visibility = if (peeking) INVISIBLE else VISIBLE
        box.right += chip.extraWidth(minOf(line.extra, width - box.right), box.width())
        chip.fitInline(box.width(), box.height())
        val existing = chips.remove(index)
        existing?.let { removeView(it) }
        // Animation inside a captured display would count as frame movement.
        if (!projection && existing == null && !peeking && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            chip.alpha = 0.35f
            chip.animate().alpha(1f).setDuration(105L).start()
        }
        chips[index] = chip
        addView(chip, LayoutParams(box.width(), box.height(), Gravity.TOP or Gravity.START).apply {
            marginStart = if (this@RegionCoverView.layoutDirection == LAYOUT_DIRECTION_RTL) {
                this@RegionCoverView.width - box.right
            } else box.left
            topMargin = box.top
        })
    }

    /** 顶部状态条；[autoHideMs] > 0 时到点自动收起 */
    fun setStatus(text: String, autoHideMs: Long = 0) {
        removeCallbacks(hideStatus)
        tvStatus.text = text
        tvStatus.visibility = VISIBLE
        tvStatus.bringToFront()
        if (autoHideMs > 0) postDelayed(hideStatus, autoHideMs)
    }

    internal fun setPeek(active: Boolean) {
        if (peeking == active) return
        peeking = active
        chips.values.forEach { it.visibility = if (active) INVISIBLE else VISIBLE }
        invalidate()
    }

    private val drawOrigin = IntArray(2)
    private val ball = Rect()

    override fun dispatchDraw(canvas: Canvas) {
        if (!immersive || !com.hunter.screentranslator.service.OverlayService.ballBounds(ball, drawOrigin)) {
            super.dispatchDraw(canvas)
            return
        }
        getLocationOnScreen(drawOrigin)
        ball.offset(-drawOrigin[0], -drawOrigin[1])
        val save = canvas.save()
        canvas.clipOutRect(ball)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (peeking) return
        // 还没盖上译文的行画一个细框，让人知道"这几行正在翻"
        val r = dpF(3f)
        lines.forEachIndexed { i, line ->
            if (chips.containsKey(i)) return@forEachIndexed
            drawRect.set(line.box)
            canvas.drawRoundRect(drawRect, r, r, pendingFill)
            canvas.drawRoundRect(drawRect, r, r, pendingStroke)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                postDelayed(startPeek, ViewConfiguration.getLongPressTimeout().toLong())
            MotionEvent.ACTION_UP -> {
                removeCallbacks(startPeek)
                if (peeking) {
                    setPeek(false)  // 按住看完原文，松手恢复译文
                } else {
                    performClick()
                    onDismiss()     // 轻点：关闭覆盖层
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(startPeek)
                setPeek(false)
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )
}

// OCR bounds hug glyphs. A fully visible small line is not a clipped control.
internal fun fitsInlineHeight(projection: Boolean, original: Int, visible: Int, minimum: Int): Boolean =
    visible >= minimum || (projection && visible >= maxOf(6, minimum / 2) && visible * 10 >= original * 9)
