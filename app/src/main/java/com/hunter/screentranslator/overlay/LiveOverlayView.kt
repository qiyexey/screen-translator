package com.hunter.screentranslator.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.util.Log
import com.hunter.screentranslator.App

/**
 * 实时翻译的**原位**译文叠层（v1.15.0）。
 *
 * 窗口精确盖在用户框选的翻译区域上，把译文压在日本原文上面——就是 v1.14.0
 * 拍照翻译"译文盖住原文"那套视觉，只是这里跟随实时取帧持续更新。
 *
 * ## 自捕获回环（这个类存在的主要理由之一）
 *
 * 叠层窗口**也会被 MediaProjection 截进去**。如果放着不管，会变成这样：
 * 截到原文 → 翻译 → 叠层盖上 → 下一帧截到的是**自己的译文** → 判定"画面变了"
 * → 再翻译译文 → 叠层换成另一段中文 → 再触发……无限自我翻译，且疯狂烧额度。
 *
 * 系统没有"本窗口不参与截屏"的开关（FLAG_SECURE 是反过来的：它会把该区域
 * 在截图里涂黑——而那块恰好就是我们要截的选区，等于自废武功）。
 *
 * 所以走 [setCaptureHidden]：取帧前把整个窗口的 alpha 置 0，等合成器翻过
 * 一两帧后再抓，抓完恢复。窗口 alpha 是合成器层面的属性，2~3 帧（约 50ms）
 * 就生效，用户看不到闪烁（低于闪烁融合阈值的"消失一帧"基本无感），
 * 但抓到的帧一定是**干净的游戏画面**。代价只有每次取帧多等 50ms。
 */
internal class LiveOverlayView @JvmOverloads constructor(
    ctx: Context,
    private val wm: WindowManager = ctx.getSystemService(WindowManager::class.java),
    save: (CaptionBox) -> Unit = {}
) : LinearLayout(ctx) {

    private val caption = LiveCaptionView(ctx)
    private var lastBody = ""

    private var hiddenForCapture = false

    /**
     * 叠层当前是否盖着内容。
     * 用 volatile 字段而不是去读视图内容 —— 取帧在主循环的子线程上跑，
     * 从子线程读 TextView 的文本属于跨线程访问 UI 状态，虽然能跑但不该依赖。
     */
    @Volatile private var contentShown = true

    private fun visibilityForDialogue(visible: Boolean) {
        if (visible == contentShown) return
        contentShown = visible
        wmParams.alpha = if (visible && !hiddenForCapture) 1f else 0f
        refreshMode()
    }

    fun waitForDialogue() {
        if (editor.editing) return
        lastBody = ""
        caption.show("")
        visibilityForDialogue(false)
    }

    private val editor = CaptionEditor(ctx, wm, caption, onMode = ::refreshMode,
        onMove = ::move, onSave = save)
    val adjusting get() = editor.busy
    fun overlapsSource() = editor.overlapsSource()
    fun edit(enabled: Boolean) {
        if (enabled && !contentShown) showMessage("双指缩放，单指移动")
        editor.edit(enabled)
    }

    private fun refreshMode() {
        applyTouchable()
        updateWindow(wm, "调整译文框")
        invalidate()
    }

    val wmParams: WindowManager.LayoutParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        width = WindowManager.LayoutParams.WRAP_CONTENT
        height = WindowManager.LayoutParams.WRAP_CONTENT
        x = 0
        y = 0
    }

    init {
        orientation = VERTICAL
        setOnClickListener { editor.edit(!editor.editing) }
        addView(caption, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        caption.show("实时翻译 · 待机", true)
        applyTouchable()
        applyStyle()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return editor.touch(event) { performClick() }
    }

    override fun performClick(): Boolean = super.performClick()

    fun attachToWindow() = wm.addView(this, wmParams)

    fun detachFromWindow() {
        editor.detach()
        runCatching { wm.removeView(this) }
    }

    fun applyGeometry(area: Rect, source: Rect, screenW: Int, screenH: Int) {
        val box = CaptionBox(area.left, area.top, area.width(), area.height()).fit(screenW, screenH)
        move(box)
        editor.place(box, CaptionBox(source.left, source.top, source.width(), source.height()), screenW, screenH)
    }

    private fun move(box: CaptionBox) {
        wmParams.x = box.x
        wmParams.y = box.y
        wmParams.width = box.width
        wmParams.height = box.height
        updateWindow(wm, "设置叠层位置")
    }

    /**
     * 提交窗口参数（独立成方法，便于统一处理线程与错误）。
     *
     * v1.15.4 之前这里直接 `runCatching { wm.updateViewLayout(...) }`，把异常**吞掉了**。
     * 而 updateViewLayout 会触碰视图层级，**必须在 UI 线程调用**；从主循环的
     * 工作线程调用可能抛 CalledFromWrongThreadException —— 一旦如此，"位置没更新"
     * 或"叠层没隐藏"就会**静默失效**，日志里连一行痕迹都没有。现在改成：
     * 统一 post 到 UI 线程，失败写日志。
     */
    private fun updateWindow(wm: WindowManager, what: String) {
        val job = Runnable {
            runCatching { wm.updateViewLayout(this, wmParams) }
                .onFailure { Log.w(TAG, "$what 失败: $it") }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) job.run() else post(job)
    }

    /** Notification editing temporarily enables gestures even in click-through mode. */
    fun applyTouchable() {
        val base = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val touchable = contentShown && (editor.editing || App.prefs.liveOverlayTouchable)
        wmParams.flags = if (touchable) base else base or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    }

    // Reserve the entire frame for translated text. Only transient notices need a label.
    fun showResult(translated: String) {
        post {
            visibilityForDialogue(true)
            lastBody = translated
            caption.show(translated)
        }
    }

    fun showMessage(status: String, text: String = "") {
        post {
            visibilityForDialogue(true)
            lastBody = text
            caption.show(if (text.isBlank()) status else "$status\n$text", true)
        }
    }

    fun setStatus(status: String) {
        post {
            visibilityForDialogue(true)
            caption.show(if (lastBody.isBlank()) status else "$status\n$lastBody", true)
        }
    }

    /**
     * 取帧前把窗口藏起来（见类注释的自捕获回环）。
     * 通过**窗口** alpha 而不是 View alpha：前者由合成器直接处理，不受绘制时机影响。
     */
    fun setCaptureHidden(hidden: Boolean, wm: WindowManager, fullScreen: Boolean = false) {
        editor.hide(hidden && (fullScreen || editor.toolsOverlap()))
        if (hiddenForCapture == hidden) return
        hiddenForCapture = hidden
        wmParams.alpha = if (hidden || !contentShown) 0f else 1f
        updateWindow(wm, if (hidden) "隐藏叠层" else "恢复叠层")
    }

    /**
     * 当前叠层是否"盖着东西"。
     * 没盖东西时取帧前不必隐藏——省掉那 50ms，也让启动瞬间更快出第一屏译文。
     */
    fun hasContent(): Boolean = contentShown

    fun matchSource(value: com.hunter.screentranslator.util.GameAppearance, sameDialogue: Boolean) =
        caption.matchSource(value, sameDialogue)
    fun applyStyle() = caption.applyStyle()

    companion object {
        private const val TAG = "ScreenTranslator"

    }

}
