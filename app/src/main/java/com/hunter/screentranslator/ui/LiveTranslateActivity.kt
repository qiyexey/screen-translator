package com.hunter.screentranslator.ui

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.slider.Slider
import com.google.android.material.chip.Chip
import com.hunter.screentranslator.overlay.CaptionStyle
import com.hunter.screentranslator.overlay.LiveCaptionView
import kotlin.math.roundToInt
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.api.EngineReadiness
import com.hunter.screentranslator.databinding.ActivityLiveTranslateBinding
import com.hunter.screentranslator.databinding.LiveCropPreviewBinding
import com.hunter.screentranslator.service.LiveTranslateService
import com.hunter.screentranslator.util.EdgeToEdge
import com.hunter.screentranslator.util.LiveOverlayMode
import com.hunter.screentranslator.util.Roi
import kotlinx.coroutines.launch

/**
 * 实时屏幕翻译控制页（v1.15.0）。
 *
 * 只做三件事：**选区域**、**调节奏**、**开关**。
 * 播放期间真正要用的按钮（暂停 / 框选 / 停止）都挂在**通知栏**上——
 * 因为那时候用户在看游戏，切回 App 本身就是打断；而通知栏在游戏上方一拉就有。
 */
class LiveTranslateActivity : BaseActivity() {

    private lateinit var b: ActivityLiveTranslateBinding
    private lateinit var captionPreview: LiveCaptionView

    private val requestProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        handleProjectionResult(it.resultCode, it.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLiveTranslateBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)

        b.topAppBar.setNavigationOnClickListener { finish() }
        b.btnEngineSettings.setOnClickListener {
            startActivity(Intent(this, EngineSettingsActivity::class.java))
        }

        b.adjust.setOnClickListener {
            val expanded = b.adjustments.visibility != View.VISIBLE
            b.adjustments.visibility = if (expanded) View.VISIBLE else View.GONE
            b.adjust.setText(if (expanded) R.string.live_collapse else R.string.live_adjust)
        }
        setupCaptionPreview()
        setupSliders()
        setupSwitch()
        b.switchGameMemory.isChecked = App.prefs.gameMemory
        b.switchGameMemory.setOnCheckedChangeListener { _, enabled -> App.prefs.gameMemory = enabled }
        b.switchGameDialogue.isChecked = App.prefs.gameDialogue
        b.switchGameDialogue.setOnCheckedChangeListener { _, checked ->
            App.prefs.gameDialogue = checked
            refreshDisplayMode()
            LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_REPOSITION)
            b.seekInterval.value = msToStep(App.prefs.liveIntervalMs).toFloat()
            b.tvIntervalValue.text = getString(R.string.format_ms, App.prefs.liveIntervalMs)
            refresh()
        }

        b.btnStart.setOnClickListener { start() }
        b.btnStop.setOnClickListener {
            LiveTranslateService.stop(this)
            toast(getString(R.string.live_translate_t20))
            refresh()
        }
        b.btnPause.setOnClickListener {
            if (!LiveTranslateService.isRunning()) return@setOnClickListener
            LiveTranslateService.sendAction(
                this,
                if (LiveTranslateService.state.value.phase == LiveTranslateService.Phase.PAUSED) LiveTranslateService.ACTION_RESUME
                else LiveTranslateService.ACTION_PAUSE
            )
        }
        b.btnRetry.setOnClickListener {
            LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_RETRY)
        }
        b.btnPickRoi.setOnClickListener { pickRoi() }
        // v1.15.15：本机日文 OCR 自检 —— 决定"免费链路"可不可行
        b.btnOcrTest.setOnClickListener {
            if (!LiveTranslateService.isRunning()) {
                toast(getString(R.string.live_translate_t23))
                return@setOnClickListener
            }
            LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_OCR_TEST)
            moveTaskToBack(true)
        }
        // 调整时可连续拖动，点完成或超时恢复触摸穿透。
        b.btnDrag.setOnClickListener {
            if (!LiveTranslateService.isRunning()) {
                toast(getString(R.string.live_translate_t23))
                return@setOnClickListener
            }
            LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_DRAG)
            moveTaskToBack(true)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveTranslateService.state.collect { refresh() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        refreshLastCrop()
        refreshDisplayMode()
        b.switchTouchable.isChecked = App.prefs.liveOverlayTouchable
        captionPreview.applyStyle()
        val size = App.prefs.liveCaptionSp
        b.tvTextScaleValue.text = if (size > 0) "${size}sp" else
            String.format(java.util.Locale.getDefault(), "%.2f×", App.prefs.liveTextScale)
    }

    /**
     * 回显"最近一次实际送出去的图"（v1.15.6）。
     * 这是唯一能把"选区/坐标错"和"模型读错/编造"分开的证据 ——
     * 光看译文和游戏画面对不上，两种可能长得一模一样。
     */
    private var lastCrop: LiveCropPreviewBinding? = null

    private fun refreshLastCrop() {
        val f = java.io.File(cacheDir, LiveTranslateService.LAST_CROP_NAME)
        val bmp = if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.absolutePath) else null
        if (bmp == null) {
            lastCrop?.ivLastCrop?.setImageDrawable(null)
            lastCrop?.root?.visibility = View.GONE
            return
        }
        val preview = lastCrop ?: LiveCropPreviewBinding.bind(b.cropPreview.inflate()).also { lastCrop = it }
        preview.ivLastCrop.setImageBitmap(bmp)
        preview.root.visibility = View.VISIBLE
    }

    // ==================== 参数 ====================

    /**
     * 滑杆用 0..N 的整数位置映射到真实取值。
     *
     * 滑杆只有 0..N 的整数档位，而间隔是毫秒（步进 100）、阈值是 2..50 ——
     * 直接把真实值当 valueTo 会让间隔滑杆从 0 到 5000，前面 90% 的行程都在 500ms
     * 以内，手感很差。所以统一用"档位 → 值"的映射。
     *
     * v1.19.0：SeekBar → M3 Slider。Slider 的 value 越界抛异常（SeekBar 只静默
     * 钳制），因此每处初始化都补了 coerceIn(0f, valueTo)。
     */
    private fun setupSliders() {
        b.seekInterval.valueTo = (INTERVAL_STEPS).toFloat()
        b.seekInterval.value = (msToStep(App.prefs.liveIntervalMs)).toFloat().coerceIn(0f, 46f)
        b.tvIntervalValue.text = getString(R.string.format_ms, App.prefs.liveIntervalMs)
        b.seekInterval.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                val ms = stepToMs(progress)
                b.tvIntervalValue.text = getString(R.string.format_ms, ms)
                if (fromUser) App.prefs.liveIntervalMs = ms
            }
        })

        b.seekDiff.valueTo = (DIFF_MAX - DIFF_MIN).toFloat()
        b.seekDiff.value = (App.prefs.liveDiffThreshold - DIFF_MIN).toFloat().coerceIn(0f, 19f)
        b.tvDiffValue.text = "${App.prefs.liveDiffThreshold}"
        b.seekDiff.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                val v = progress + DIFF_MIN
                b.tvDiffValue.text = "$v"
                if (fromUser) App.prefs.liveDiffThreshold = v
            }
        })

        // 译文面板外观（v1.15.19）
        b.seekAlpha.valueTo = (((1f - 0.15f) * 100).toInt()).toFloat()  // 15% ~ 100%
        b.seekAlpha.value = ((App.prefs.liveOverlayAlpha - 0.15f) * 100).roundToInt().toFloat().coerceIn(0f, 85f)
        b.tvAlphaValue.text = getString(R.string.format_percentage, (App.prefs.liveOverlayAlpha * 100).toInt())
        b.seekAlpha.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                val v = 0.15f + progress / 100f
                b.tvAlphaValue.text = getString(R.string.format_percentage, (v * 100).toInt())
                if (fromUser) {
                    App.prefs.liveOverlayAlpha = v
                    captionPreview.applyStyle()
                    LiveTranslateService.sendAction(this@LiveTranslateActivity, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        })

        // 译文面板尺寸（0 = 自动/跟随选区）
        fun fmt(v: Int, unit: String) = if (v == 0) "自动" else "$v$unit"
        b.seekPanelW.valueTo = (100).toFloat()
        b.seekPanelW.value = (App.prefs.livePanelWPercent).toFloat().coerceIn(0f, 100f)
        b.tvPanelWValue.text = fmt(App.prefs.livePanelWPercent, "%")
        b.seekPanelW.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                b.tvPanelWValue.text = fmt(progress, "%")
                if (fromUser) {
                    App.prefs.livePanelWPercent = progress
                    LiveTranslateService.sendAction(this@LiveTranslateActivity, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        })

        b.seekPanelH.valueTo = 100f
        b.seekPanelH.value = App.prefs.livePanelHPercent.toFloat()
        b.tvPanelHValue.text = fmt(App.prefs.livePanelHPercent, "%")
        b.seekPanelH.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                b.tvPanelHValue.text = fmt(progress, "%")
                if (fromUser) {
                    App.prefs.livePanelHPercent = progress
                    LiveTranslateService.sendAction(this@LiveTranslateActivity, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        })

        b.seekTextScale.valueTo = 120f  // 0.6x ~ 1.8x
        b.seekTextScale.value = ((App.prefs.liveTextScale - 0.6f) * 100).roundToInt().toFloat().coerceIn(0f, 120f)
        b.tvTextScaleValue.text = String.format(java.util.Locale.getDefault(), "%.2f×", App.prefs.liveTextScale)
        b.seekTextScale.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                val v = 0.6f + progress / 100f
                b.tvTextScaleValue.text = String.format(java.util.Locale.getDefault(), "%.2f×", v)
                if (fromUser) {
                    App.prefs.liveCaptionSp = 0
                    App.prefs.liveTextScale = v
                    captionPreview.applyStyle()
                    LiveTranslateService.sendAction(this@LiveTranslateActivity, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        })

        // 位置微调：0 位对应进度 NUDGE_MAX，范围 -NUDGE_MAX .. +NUDGE_MAX
        b.seekNudgeX.valueTo = (NUDGE_MAX * 2).toFloat()
        b.seekNudgeX.value = (App.prefs.liveNudgeX + NUDGE_MAX).toFloat().coerceIn(0f, b.seekNudgeX.valueTo)
        b.tvNudgeXValue.text = getString(R.string.format_dp, App.prefs.liveNudgeX)
        b.seekNudgeX.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                val v = progress - NUDGE_MAX
                b.tvNudgeXValue.text = getString(R.string.format_dp, v)
                if (fromUser) {
                    App.prefs.liveNudgeX = v
                    // 立刻让叠层按新偏移就位（正在运行时也能马上看到效果）
                    LiveTranslateService.sendAction(this@LiveTranslateActivity, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        })

        b.seekNudgeY.valueTo = (NUDGE_MAX * 2).toFloat()
        b.seekNudgeY.value = (App.prefs.liveNudgeY + NUDGE_MAX).toFloat().coerceIn(0f, b.seekNudgeY.valueTo)
        b.tvNudgeYValue.text = getString(R.string.format_dp, App.prefs.liveNudgeY)
        b.seekNudgeY.addOnChangeListener(object : SimpleSliderListener() {
            override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
                val progress = value.toInt()
                val v = progress - NUDGE_MAX
                b.tvNudgeYValue.text = getString(R.string.format_dp, v)
                if (fromUser) {
                    App.prefs.liveNudgeY = v
                    LiveTranslateService.sendAction(this@LiveTranslateActivity, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        })
    }

    private fun refreshDisplayMode() {
        val prefs = App.prefs
        val mode = prefs.activeDisplay
        b.captionModes.visibility = if (prefs.gameDialogue) View.VISIBLE else View.GONE
        b.captionColors.visibility = if (mode == "panel") View.VISIBLE else View.GONE
        b.switchCoverMode.visibility = b.captionColors.visibility
        b.coverHint.visibility = b.captionColors.visibility
        b.seekAlpha.isEnabled = mode != "native"
        b.captionHint.setText(when (mode) {
            "native" -> R.string.caption_native_help
            "cinema" -> R.string.caption_cinema_help
            else -> R.string.caption_hint
        })
        captionPreview.applyStyle()
        b.seekPanelW.value = prefs.livePanelWPercent.toFloat()
        b.seekPanelH.value = prefs.livePanelHPercent.toFloat()
        b.seekNudgeX.value = (prefs.liveNudgeX + NUDGE_MAX).toFloat().coerceIn(0f, b.seekNudgeX.valueTo)
        b.seekNudgeY.value = (prefs.liveNudgeY + NUDGE_MAX).toFloat().coerceIn(0f, b.seekNudgeY.valueTo)
    }

    private fun setupCaptionPreview() {
        // XML inflation would keep the overlay class name in the release mapping.
        captionPreview = LiveCaptionView(this)
        b.captionPreviewHost.addView(captionPreview)
        val modes = listOf("panel" to R.string.caption_mode_panel, "native" to R.string.caption_mode_native,
            "cinema" to R.string.caption_mode_cinema)
        for ((mode, label) in modes) {
            val chip = Chip(this).apply {
                id = View.generateViewId()
                isCheckable = true
                setText(label)
            }
            b.captionModes.addView(chip)
            if (App.prefs.gameDisplay == mode) b.captionModes.check(chip.id)
            chip.setOnCheckedChangeListener { _, checked ->
                if (checked && App.prefs.gameDisplay != mode) {
                    App.prefs.gameDisplay = mode
                    refreshDisplayMode()
                    LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        }
        captionPreview.applyStyle()
        captionPreview.show(getString(R.string.caption_sample))
        val selected = CaptionStyle.entries.find { it.name == App.prefs.liveCaptionStyle } ?: CaptionStyle.MIST
        for (style in CaptionStyle.entries) {
            val chip = Chip(this).apply {
                id = View.generateViewId()
                isCheckable = true
                chipBackgroundColor = android.content.res.ColorStateList.valueOf(0xff000000.toInt() or style.end)
                chipStrokeColor = android.content.res.ColorStateList.valueOf(0x88000000.toInt() or style.accent)
                val ink = 0xff000000.toInt() or style.ink
                setTextColor(ink)
                isCheckedIconVisible = true
                checkedIconTint = android.content.res.ColorStateList.valueOf(ink)
                setText(when (style) {
                    CaptionStyle.MIST -> R.string.caption_mist
                    CaptionStyle.MINT -> R.string.caption_mint
                    CaptionStyle.LILAC -> R.string.caption_lilac
                    CaptionStyle.TIDE -> R.string.caption_tide
                    CaptionStyle.IRIS -> R.string.caption_iris
                    CaptionStyle.PAPER -> R.string.caption_paper
                    CaptionStyle.NIGHT -> R.string.caption_night
                })
            }
            b.captionColors.addView(chip)
            if (selected == style) b.captionColors.check(chip.id)
            chip.setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    App.prefs.liveCaptionStyle = style.name
                    captionPreview.applyStyle()
                    LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_REPOSITION)
                }
            }
        }
    }

    private fun setupSwitch() {
        // 原位覆盖 = 会闪；默认贴边不遮（不闪）
        b.switchCoverMode.isChecked = App.prefs.liveOverlayMode == LiveOverlayMode.COVER
        b.switchCoverMode.setOnCheckedChangeListener { _, checked ->
            App.prefs.liveOverlayMode = if (checked) LiveOverlayMode.COVER else LiveOverlayMode.EDGE
            captionPreview.applyStyle()
            // 立刻按新模式重摆叠层
            LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_REPOSITION)
            toast(if (checked) "原位覆盖：译文会压在原文上，代价是周期性闪烁" else "已切回贴边：不遮挡原文，不闪")
        }

        b.switchTouchable.isChecked = App.prefs.liveOverlayTouchable
        b.switchTouchable.setOnCheckedChangeListener { _, checked ->
            if (App.prefs.liveOverlayTouchable == checked) return@setOnCheckedChangeListener
            App.prefs.liveOverlayTouchable = checked
            LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_REPOSITION)
            toast(if (checked) "双指缩放，单指移动，轻点调整字号" else "叠层不再吃触摸")
        }
    }

    // ==================== 启动 ====================

    private fun start() {
        if (com.hunter.screentranslator.service.CaptionService.running) {
            toast(getString(R.string.v2_caption_busy))
            return
        }
        val readiness = App.prefs.readiness()
        if (readiness is EngineReadiness.NotReady) {
            AlertDialog.Builder(this)
                .setTitle("引擎尚未配置")
                .setMessage(readiness.reason)
                .setPositiveButton("去设置") { _, _ ->
                    startActivity(Intent(this, EngineSettingsActivity::class.java))
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        // v1.15.22：删掉"当前引擎不能读图"的拦截弹窗。
        // 那个提示是 v1.15.16 加的"警告但不拦"，但现在**已经过时**：
        // 引擎读不了图时会**自动改走「本机 OCR + 文本翻译」**（见 LiveTranslateService），
        // 根本不会失败。继续弹窗只会让人以为不能用（用户反馈"一直显示不能用图片翻译"）。
        requestCapture()
    }

    /** 第 2、3 步：悬浮窗权限 + 屏幕捕获授权（两条路径共用） */
    private fun requestCapture() {
        // 2. 悬浮窗权限：没有它叠层根本加不上，会出现"跑了但什么都看不到"
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要悬浮窗权限")
                .setMessage("译文要盖在游戏画面上，必须拿到悬浮窗权限。")
                .setPositiveButton("去授权") { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:$packageName")
                        )
                    )
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }

        // 3. 屏幕捕获授权（每次会话都要，Android 14+ 平台规定）
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        requestProjection.launch(mpm.createScreenCaptureIntent())
    }

    private fun handleProjectionResult(resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data == null) {
            toast(getString(R.string.live_translate_t22))
            return
        }
        try {
            LiveTranslateService.startCapture(this, resultCode, data)
            toast(getString(R.string.live_translate_t21))
        } catch (e: RuntimeException) {
            toast("启动失败：${e.message ?: "请重新授权屏幕捕获"}")
        }
        refresh()
    }

    /**
     * 框选：把本页退到后台，让游戏画面露出来，再由服务铺一层全屏遮罩。
     *
     * 之所以要退后台，是因为遮罩是全屏悬浮窗，如果本页还在前台，用户看到的
     * 是自己的设置页，框选出来的是设置页上的区域 —— 毫无意义。
     */
    private fun pickRoi() {
        if (!LiveTranslateService.isRunning()) {
            toast(getString(R.string.live_translate_t23))
            return
        }
        LiveTranslateService.sendAction(this, LiveTranslateService.ACTION_PICK_ROI)
        moveTaskToBack(true)
    }

    // ==================== 状态刷新 ====================

    private fun refresh() {
        val contextual = com.hunter.screentranslator.util.Experience.contextual
        b.switchGameMemory.visibility = if (App.prefs.gameDialogue) View.VISIBLE else View.GONE
        b.gameMemoryHint.visibility = b.switchGameMemory.visibility
        b.switchGameMemory.isEnabled = contextual
        b.gameMemoryHint.setText(if (contextual) R.string.game_memory_hint else R.string.game_memory_disabled)
        val phase = LiveTranslateService.state.value.phase
        val running = phase != LiveTranslateService.Phase.STOPPED
        val busy = phase == LiveTranslateService.Phase.STARTING || phase == LiveTranslateService.Phase.STOPPING
        b.tvRunStatus.text = when (phase) {
            LiveTranslateService.Phase.STOPPED -> "未运行"
            LiveTranslateService.Phase.STARTING -> "正在启动"
            LiveTranslateService.Phase.STOPPING -> "正在停止"
            LiveTranslateService.Phase.PAUSED -> "已暂停"
            LiveTranslateService.Phase.PICKING -> "正在框选"
            LiveTranslateService.Phase.RETRYING -> "等待自动重试"
            LiveTranslateService.Phase.RUNNING -> "运行中"
        }
        b.btnStart.visibility = if (running) View.GONE else View.VISIBLE
        b.btnPause.visibility = if (running) View.VISIBLE else View.GONE
        b.btnStop.visibility = if (running) View.VISIBLE else View.GONE
        b.btnPause.text = if (phase == LiveTranslateService.Phase.PAUSED) "继续" else "暂停"
        b.btnPause.isEnabled = running && !busy
        b.btnStop.isEnabled = running && phase != LiveTranslateService.Phase.STOPPING
        b.btnPickRoi.isEnabled = running && !busy
        b.btnOcrTest.visibility = if (running) View.VISIBLE else View.GONE
        b.btnDrag.visibility = if (running) View.VISIBLE else View.GONE
        b.btnRetry.visibility = if (running) View.VISIBLE else View.GONE
        b.btnRetry.isEnabled = running && !busy && phase != LiveTranslateService.Phase.PAUSED &&
            phase != LiveTranslateService.Phase.PICKING

        // v1.15.26：这条状态原来写的是"不支持图片输入，无法使用" —— 已经**过时且误导**。
        // 引擎读不了图时会自动改走「本机 OCR + 文本翻译」，两种引擎都能用，只是链路不同。
        // 已配置时写出实际链路；尚未配置则展示共享判据给出的原因。
        val engine = TranslationEngine.fromKey(App.prefs.engine)
        val readiness = App.prefs.readiness(engine)
        b.tvEngineStatus.text = if (readiness is EngineReadiness.NotReady) {
            "「${engine.displayName}」· ${readiness.reason}"
        } else if (App.prefs.acceptsImage(engine) && !App.prefs.gameDialogue) {
            "「${engine.displayName}」· 读图模式：画面直接交给模型识别并翻译（按次计费）"
        } else {
            "「${engine.displayName}」· 本机识别 + 文本翻译（图片不出设备）"
        }
        b.tvEngineStatus.setTextColor(resColor(if (readiness is EngineReadiness.Ready) R.color.md_success else R.color.md_error))

        // 选区状态：解析不出来 / 在当前屏幕下失效，都要如实说，不能让用户
        // 对着一句"已框选"发呆却永远等不到译文
        val roi = Roi.parse(App.prefs.liveRoi)
        b.tvRoiStatus.text = when {
            roi == null -> "启动后可从通知栏框选区域"
            !Roi.isValidOnScreen(roi, resources.displayMetrics) ->
                "已有选区 ${roi.width()}×${roi.height()}，但当前屏幕下已失效，请重新框选"
            else -> "已框选 ${roi.width()}×${roi.height()} @ (${roi.left}, ${roi.top})"
        }
    }

    // ==================== 小工具 ====================

    /**
     * Slider 的"只关心 onValueChange"基类。
     *
     * 原来是 SeekBar.OnSeekBarChangeListener（要写满 onProgressChanged /
     * onStartTrackingTouch / onStopTrackingTouch 三个回调，其中两个是空的）；
     * Slider.OnChangeListener 只有一个抽象方法，直接就是想要的最小接口。
     */
    private abstract class SimpleSliderListener : Slider.OnChangeListener

    private fun msToStep(ms: Int): Int =
        ((ms - INTERVAL_MIN_MS) / INTERVAL_STEP_MS).coerceIn(0, INTERVAL_STEPS)

    private fun stepToMs(step: Int): Int =
        (INTERVAL_MIN_MS + step * INTERVAL_STEP_MS).coerceIn(400, 5000)

    companion object {
        private const val INTERVAL_MIN_MS = 400
        private const val INTERVAL_STEP_MS = 100
        private const val INTERVAL_STEPS = 46          // 400 + 46*100 = 5000ms
        /** 与 Prefs 里 coerceIn(1, 20) 保持一致（v1.15.11 重新定标后收窄了范围） */
        private const val DIFF_MIN = 1
        private const val DIFF_MAX = 20
        /** 与 Prefs.NUDGE_LIMIT_DP 保持一致（滑杆 1 格 = 1dp） */
        private const val NUDGE_MAX = com.hunter.screentranslator.util.Prefs.NUDGE_SLIDER_DP
    }
}
