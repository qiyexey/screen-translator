package com.hunter.screentranslator.service

import com.hunter.screentranslator.util.ReadingMode
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.hunter.screentranslator.App
import com.hunter.screentranslator.overlay.BallMenu
import com.hunter.screentranslator.ui.CameraTranslateActivity
import com.hunter.screentranslator.ui.ImageTranslateActivity
import com.hunter.screentranslator.ui.LiveTranslateActivity
import com.hunter.screentranslator.ui.TranslateInputActivity
import com.hunter.screentranslator.ui.VoiceTranslateActivity
import com.hunter.screentranslator.overlay.OverlayBallView
import com.hunter.screentranslator.overlay.OverlayView
import com.hunter.screentranslator.overlay.RegionCoverView
import com.hunter.screentranslator.overlay.RegionSelectView
import com.hunter.screentranslator.util.Speaker

/**
 * 悬浮窗服务：前台保活 + 管理翻译面板（OverlayView）、悬浮球（OverlayBallView）
 * 和框选遮罩（RegionSelectView）。
 * v1.1.0 悬浮球：拖动松手 → ScreenReaderService.translateAt(球心坐标)
 * v1.5.0 双击悬浮球进入框选翻译：RegionSelectView 拖出矩形 → translateInRegion(rect)
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: OverlayView? = null
    private var ballView: OverlayBallView? = null
    private var regionSelectView: RegionSelectView? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        instance = this
        startForegroundCompat()
        addPanel()
        if (App.prefs.floatingBall) addBall()
        Log.i(TAG, "悬浮窗服务已启动（悬浮球: ${App.prefs.floatingBall}）")
    }

    private fun addPanel() {
        if (overlayView != null) return
        runCatching {
            overlayView = OverlayView(this).also { v ->
                v.attachToWindow(windowManager)
                // 静默设计：面板初始隐藏，有翻译结果才出现（25 秒后自动隐藏）
                // 平时屏幕上只有悬浮球，不会挂着旧内容
                v.visibility = View.GONE
            }
        }.onFailure { Log.e(TAG, "翻译面板添加失败: $it") }
    }

    private fun addBall() {
        if (ballView != null) return
        runCatching {
            ballView = OverlayBallView(
                this,
                onDrop = { x, y ->
                    ScreenReaderService.instance?.stopImmersive()
                    Log.d(TAG, "悬浮球落在 ($x, $y)")
                    // 等待本次内容和配色一起显示，避免短暂露出上一次的译文。
                    val svc = ScreenReaderService.instance
                    if (svc == null) {
                        update("⚠️ 无障碍服务未开启", "请到 App 里开启无障碍服务后再用悬浮球")
                    } else {
                        svc.translateAt(x, y)
                    }
                },
                onBallClick = {
                    // 单击球：切换翻译面板显隐（显示时带 25 秒自动隐藏）
                    if (CaptionService.running) showMenu()
                    else if (ScreenReaderService.instance?.stopImmersive() != true) overlayView?.toggleVisible()
                },
                onBallDoubleClick = {
                    if (immersiveActive) ScreenReaderService.instance?.readingPanel()
                    else startRegionSelect()
                },
                onBallLongPress = {
                    val reader = ScreenReaderService.instance
                    if (CaptionService.running) showMenu()
                    else if (reader?.handleChat() != true) {
                        reader?.stopImmersive()
                        if (App.prefs.ballQuickMenu) showMenu() else launchTool(TranslateInputActivity::class.java)
                    }
                },
                onBallTripleClick = { launchTool(ImageTranslateActivity::class.java) }
            ).also {
                it.markImmersive(immersiveActive)
                it.attachToWindow(windowManager)
                // v1.21.0：悬浮球是给“其他 App”用的，不该压在自己的主页/设置页上。
                // Application 的 ActivityLifecycleCallbacks 会维护 ownAppForeground；
                // 服务晚于 Activity 启动时也要在这里读取一次，否则刚创建的球会闪出来。
                if (ownAppForeground || LiveTranslateService.ocrRunning()) it.visibility = View.GONE
                else it.post { ScreenReaderService.instance?.checkAutomaticScene() }
            }
        }.onFailure { Log.e(TAG, "悬浮球添加失败: $it") }
    }

    private var menu: BallMenu? = null

    private fun launchTool(activity: Class<out android.app.Activity>) {
        ScreenReaderService.instance?.stopImmersive()
        runCatching { startActivity(Intent(this, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.e(TAG, "打开翻译工具失败", it) }
    }

    private fun showMenu() {
        if (menu != null || ownAppForeground) return
        runCatching {
            val view = BallMenu(this, ::dismissMenu) { action ->
                when (action) {
                    BallMenu.Action.DRAFT -> {
                        overlayView?.visibility = View.GONE
                        ScreenReaderService.instance?.editDraft() ?: android.widget.Toast.makeText(this,
                            com.hunter.screentranslator.R.string.immersive_unavailable, android.widget.Toast.LENGTH_LONG).show()
                    }
                    BallMenu.Action.IMMERSIVE -> {
                        overlayView?.visibility = View.GONE
                        closeCover()
                        val reader = ScreenReaderService.instance
                        if (reader != null && ReadingMode.effective != ReadingMode.OCR) {
                            reader.startImmersive()
                        } else {
                            val home = com.hunter.screentranslator.ui.MainActivity::class.java
                            runCatching {
                                startActivity(Intent(this, home).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    .putExtra("reading_picker", true))
                            }.onFailure { Log.w(TAG, "无法打开沉浸模式选择", it) }
                        }
                    }
                    BallMenu.Action.VIDEO, BallMenu.Action.VIDEO_SETTINGS -> {
                        overlayView?.visibility = View.GONE
                        val page = com.hunter.screentranslator.ui.CenterActivity::class.java
                        startActivity(Intent(this, page).putExtra("tab", 1)
                            .putExtra("video_quick", action == BallMenu.Action.VIDEO)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                    }
                    BallMenu.Action.VIDEO_STOP -> stopService(Intent(this, CaptionService::class.java))
                    BallMenu.Action.VIDEO_MODE, BallMenu.Action.VIDEO_POSITION,
                    BallMenu.Action.VIDEO_STYLE, BallMenu.Action.VIDEO_SIZE -> {
                        val config = com.hunter.screentranslator.util.Experience
                        when (action) {
                            BallMenu.Action.VIDEO_MODE -> config.bilingual = !config.bilingual
                            BallMenu.Action.VIDEO_POSITION -> config.bottom = !config.bottom
                            BallMenu.Action.VIDEO_SIZE -> config.subtitleSize = (config.subtitleSize + 1) % 3
                            else -> config.subtitleStyle = (config.subtitleStyle + 1) % 3
                        }
                    }
                    BallMenu.Action.REGION -> startRegionSelect()
                    BallMenu.Action.INPUT -> launchTool(TranslateInputActivity::class.java)
                    BallMenu.Action.LIVE -> launchTool(LiveTranslateActivity::class.java)
                    BallMenu.Action.IMAGE -> launchTool(ImageTranslateActivity::class.java)
                    BallMenu.Action.CAMERA -> launchTool(CameraTranslateActivity::class.java)
                    BallMenu.Action.VOICE -> launchTool(VoiceTranslateActivity::class.java)
                }
            }
            windowManager.addView(view, view.params)
            menu = view
        }.onFailure {
            Log.w(TAG, "快捷菜单不可用", it)
            launchTool(TranslateInputActivity::class.java)
        }
    }

    private fun dismissMenu() {
        menu?.let { runCatching { windowManager.removeView(it) } }
        menu = null
    }

    private fun removeBall() {
        ScreenReaderService.instance?.stopImmersive()
        dismissMenu()
        ballView?.detachFromWindow(windowManager)
        ballView = null
    }

    // ============================ 框选翻译（v1.5.0） ============================

    /** 双击悬浮球进入：全屏遮罩，拖出矩形翻译，单击取消 */
    private fun startRegionSelect() {
        ScreenReaderService.instance?.stopImmersive()
        if (regionSelectView != null) return
        ScreenReaderService.instance?.cancelRegion()
        closeCover()  // 上一次的覆盖层还在就先收掉，免得盖住新要框的内容
        runCatching {
            // 先收起面板，避免面板挡住要框选的内容
            overlayView?.visibility = View.GONE
            regionSelectView = RegionSelectView(
                this,
                onRegionSelected = { rect -> onRegionPicked(rect) },
                onDismiss = { endRegionSelect() }
            ).also { it.attachToWindow(windowManager) }
            Log.d(TAG, "进入框选模式")
        }.onFailure {
            Log.e(TAG, "框选遮罩添加失败: $it")
            regionSelectView = null
        }
    }

    private fun onRegionPicked(rect: Rect) {
        endRegionSelect()
        val svc = ScreenReaderService.instance
        if (svc == null) {
            overlayView?.showWithAutoHide()
            update("⚠️ 无障碍服务未开启", "请到 App 里开启无障碍服务后再用框选翻译")
            return
        }
        // v1.29.2：「覆盖原文」模式不弹面板，译文直接盖在原文上（失败时才用面板报错）
        val cover = App.prefs.regionCover
        svc.translateInRegion(rect, cover)
    }

    private fun endRegionSelect() {
        regionSelectView?.detachFromWindow(windowManager)
        regionSelectView = null
    }

    // ============================ 框选·覆盖原文（v1.29.2） ============================

    private var coverView: RegionCoverView? = null

    private fun openCover(): RegionCoverView? {
        closeCover()
        return runCatching {
            RegionCoverView(this, onDismiss = { ScreenReaderService.instance?.cancelRegion(); closeCover() })
                .also { it.attachToWindow(windowManager) }
        }.onFailure {
            Log.e(TAG, "覆盖层添加失败: $it")
        }.getOrNull().also { coverView = it }
    }

    private fun closeCover() {
        coverView?.detachFromWindow(windowManager)
        coverView = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> overlayView?.visibility = View.GONE
            ACTION_SHOW -> overlayView?.visibility = View.VISIBLE
            ACTION_BALL_SHOW -> addBall()
            ACTION_BALL_HIDE -> removeBall()
            ACTION_BALL_STYLE -> {
                // v1.5.0 悬浮球样式 + v1.5.1 面板透明度，一起刷新
                ballView?.updateStyle()
                overlayView?.applyPanelStyle()
            }
            ACTION_STOP -> stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // v1.8.0：服务销毁时停掉朗读，避免译文读一半服务没了
        runCatching { Speaker.stop() }
        ScreenReaderService.instance?.cancelRegion()
        endRegionSelect()
        closeCover()
        removeBall()
        overlayView?.detachFromWindow(windowManager)
        overlayView = null
        instance = null
        Log.w(TAG, "悬浮窗服务已销毁")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val channelId = "overlay_service"
        val channel = NotificationChannel(
            channelId, "翻译悬浮窗", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "保持翻译悬浮窗运行" }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
        val notif: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("轻译运行中")
            .setContentText("悬浮窗翻译已开启")
            .setSmallIcon(android.R.drawable.ic_menu_more)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    companion object {
        private const val TAG = "ScreenTranslator"
        private const val NOTIF_ID = 1001
        const val ACTION_HIDE = "com.hunter.screentranslator.HIDE"
        const val ACTION_SHOW = "com.hunter.screentranslator.SHOW"
        const val ACTION_STOP = "com.hunter.screentranslator.STOP"
        const val ACTION_BALL_SHOW = "com.hunter.screentranslator.BALL_SHOW"
        const val ACTION_BALL_HIDE = "com.hunter.screentranslator.BALL_HIDE"
        const val ACTION_BALL_STYLE = "com.hunter.screentranslator.BALL_STYLE"

        @Volatile
        private var instance: OverlayService? = null

        /**
         * v1.21.0：本应用是否正在前台。
         *
         * 悬浮球用于跨应用翻译，显示在自己的页面上只会遮住内容（尤其设置页顶端）。
         * Application 用 Activity 的 started 计数维护这个状态：第一个 Activity 进入时
         * 隐藏，最后一个 Activity 离开时恢复。这样 Activity→Activity 的内部跳转不会
         * 在中间闪一下球，进入系统权限页又能正常恢复。
         */
        @Volatile
        internal var ownAppForeground = false
            private set

        private var immersiveActive = false

        internal fun panelReady() = !immersiveActive && instance?.overlayView != null

        fun ballVisible() = instance?.ballView?.isShown == true

        internal fun captionStateChanged() {
            instance?.dismissMenu()
            instance?.ballView?.markImmersive(immersiveActive)
        }

        fun markImmersive(active: Boolean) {
            immersiveActive = active
            instance?.ballView?.markImmersive(active)
        }

        fun ballBounds(out: Rect, origin: IntArray): Boolean {
            val ball = instance?.ballView ?: return false
            if (!ball.isShown) return false
            ball.getLocationOnScreen(origin)
            out.set(origin[0], origin[1], origin[0] + ball.width, origin[1] + ball.height)
            return true
        }

        fun setOwnAppForeground(foreground: Boolean) {
            if (foreground) ScreenReaderService.instance?.leftApplication()
            ownAppForeground = foreground
            LiveTranslateService.ownForeground(foreground)
            val svc = instance ?: return
            svc.ballView?.post {
                svc.ballView?.visibility = if (foreground || LiveTranslateService.ocrRunning() || !App.prefs.floatingBall) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
                if (!foreground) ScreenReaderService.instance?.checkAutomaticScene()
                // 自己 App 在前台时翻译结果面板同样不应盖住表单。
                if (foreground) {
                    svc.dismissMenu()
                    svc.overlayView?.visibility = View.GONE
                }
            }
        }

        /** 更新翻译面板内容 */
        fun update(source: String, translated: String) {
            val svc = instance
            if (svc == null) {
                Log.w(TAG, "OverlayService 未运行，结果被丢弃")
                return
            }
            svc.overlayView?.post {
                if (!immersiveActive) svc.overlayView?.updateContent(source, translated)
            } ?: Log.w(TAG, "翻译面板不存在")
        }

        // 等待主线程提交，取消的任务不会把排队中的结果写到下一次框选。
        suspend fun updateAwait(source: String, translated: String, pageDark: Boolean? = null) = withContext(Dispatchers.Main.immediate) {
            if (!immersiveActive) instance?.overlayView?.updateContent(source, translated, pageDark)
        }

        suspend fun showDictAwait(entry: com.hunter.screentranslator.api.DictEntry, pageDark: Boolean? = null) = withContext(Dispatchers.Main.immediate) {
            if (!immersiveActive) instance?.overlayView?.showDictEntry(entry, pageDark)
        }

        /** 仅在主线程调用。截图完成后由结果或错误消息自行显示面板。 */
        fun hideForCapture(hidden: Boolean) {
            val svc = instance ?: return
            svc.ballView?.visibility =
                if (hidden || ownAppForeground || LiveTranslateService.ocrRunning() || !App.prefs.floatingBall) View.GONE else View.VISIBLE
            if (hidden) svc.overlayView?.visibility = View.GONE
        }

        suspend fun coverBegin(lines: List<RegionCoverView.Line>): Boolean = withContext(Dispatchers.Main.immediate) {
            instance?.openCover()?.also {
                it.setLines(lines)
                it.setStatus("翻译中…")
            } != null
        }

        suspend fun coverChip(index: Int, translated: String) = withContext(Dispatchers.Main.immediate) {
            instance?.coverView?.showChip(index, translated)
        }

        suspend fun coverStatus(text: String, autoHideMs: Long) = withContext(Dispatchers.Main.immediate) {
            instance?.coverView?.setStatus(text, autoHideMs)
        }

        suspend fun coverClose() = withContext(Dispatchers.Main.immediate) {
            instance?.closeCover()
        }

        fun start(ctx: android.content.Context) {
            val intent = Intent(ctx, OverlayService::class.java)
            ctx.startForegroundService(intent)
        }

        /** 切换悬浮球显示状态（配置保存时调用） */
        fun setBallEnabled(ctx: android.content.Context, enabled: Boolean) {
            val action = if (enabled) ACTION_BALL_SHOW else ACTION_BALL_HIDE
            val intent = Intent(ctx, OverlayService::class.java).setAction(action)
            ctx.startForegroundService(intent)
        }

        /** 悬浮球样式 / 面板透明度变化后刷新（v1.5.0，v1.5.1 扩展到面板） */
        fun refreshBallStyle(ctx: android.content.Context) {
            val intent = Intent(ctx, OverlayService::class.java).setAction(ACTION_BALL_STYLE)
            ctx.startForegroundService(intent)
        }

        fun stop(ctx: android.content.Context) {
            ctx.stopService(Intent(ctx, OverlayService::class.java))
        }
    }
}
