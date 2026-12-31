package com.hunter.screentranslator.ui

import com.hunter.screentranslator.util.ReadingMode
import android.Manifest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hunter.screentranslator.service.LiveTranslateService
import com.hunter.screentranslator.service.CaptionService
import com.hunter.screentranslator.service.LiveTranslateService.Phase
import kotlinx.coroutines.launch
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.SOURCE_AUTO
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.databinding.ActivityMainBinding
import com.hunter.screentranslator.util.EdgeToEdge

/**
 * v1.12.0 主页瘦身。
 *
 * 这一页回答三个问题：**「翻什么语言」**、**「用什么方式」**、
 * **「现在能不能用」**。语言对、当前引擎、功能入口和关键权限状态都是高频上下文，
 * 必须直接可见；只有 API Key、模型参数、外观细节等低频表单留在专属设置页。
 *
 * 改造前这一页是 1423 行布局、74 个控件，其中「翻译引擎与密钥」一张卡就 890 行；
 * v1.12.0 又矫枉过正，把几乎所有东西都藏进设置。v1.21.0 的边界是：
 * **高频选择前移，低频表单分组，不在主页复制复杂配置。**
 */
class MainActivity : BaseActivity() {

    private lateinit var b: ActivityMainBinding

    private fun refreshLangRow() {
        b.tvSrcLang.text = LANG_DISPLAY[App.prefs.sourceLang] ?: getString(R.string.main_tv_src_lang)
        b.tvTargetLang.text = LANG_DISPLAY[App.prefs.targetLang] ?: App.prefs.targetLang
        b.tvSrcLang.contentDescription = getString(R.string.home_action_label, getString(R.string.home_source), b.tvSrcLang.text)
        b.tvTargetLang.contentDescription = getString(R.string.home_action_label, getString(R.string.home_target), b.tvTargetLang.text)
    }

    private fun chooseLanguage(source: Boolean) {
        val choices = linkedMapOf<String, String>()
        if (source) choices[SOURCE_AUTO] = getString(R.string.main_tv_src_lang)
        choices.putAll(LANG_DISPLAY)
        val current = if (source) App.prefs.sourceLang else App.prefs.targetLang
        dialog().setTitle(if (source) R.string.home_source else R.string.home_target)
            .setSingleChoiceItems(choices.values.toTypedArray(), choices.keys.indexOf(current)) { picker, index ->
                val code = choices.keys.elementAt(index)
                if (source) App.prefs.sourceLang = code else App.prefs.targetLang = code
                refreshLangRow()
                picker.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingSmart = savedInstanceState?.getBoolean("smart_capture") == true
        pendingProfile = savedInstanceState?.getString("ocr_profile")
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)

        // ---- 主要功能入口 ----
        b.btnInputTranslate.setOnClickListener {
            startActivity(Intent(this, TranslateInputActivity::class.java))
        }
        b.btnReadingBook.setOnClickListener {
            startActivity(Intent(this, ReadingBookActivity::class.java))
        }
        b.btnFaceTalk.setOnClickListener {
            startActivity(Intent(this, FaceTalkActivity::class.java))
        }
        b.btnVoiceTranslate.setOnClickListener {
            startActivity(Intent(this, VoiceTranslateActivity::class.java))
        }
        b.btnImageTranslate.setOnClickListener {
            startActivity(Intent(this, ImageTranslateActivity::class.java))
        }
        b.btnCameraTranslate.setOnClickListener {
            startActivity(Intent(this, CameraTranslateActivity::class.java))
        }
        b.btnPalette.setOnClickListener { showPalettePicker() }
        b.btnHistory.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        // v1.15.0：实时屏幕翻译。与「图片翻译」的区别是"常驻闭环"而不是"抓一帧"——
        // 适合模拟器/游戏这类画面一直在变、但文字反复出现的场景。
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveTranslateService.state.collect { state ->
                    refreshHero()
                    val capturing = LiveTranslateService.ocrRunning()
                    b.tvLiveState.text = if (capturing) getString(R.string.mode_ocr_active) else when (state.phase) {
                        Phase.STOPPED -> getString(R.string.main_live_desc)
                        Phase.STARTING -> "正在启动"
                        Phase.RUNNING -> "翻译中 · ${state.requests} 次请求"
                        Phase.PAUSED -> "已暂停"
                        Phase.PICKING -> "正在框选"
                        Phase.RETRYING -> "等待重试"
                        Phase.STOPPING -> "正在停止"
                    }
                    val idle = !capturing && state.phase == Phase.STOPPED
                    b.tvLiveState.setTextColor(themeColor(if (idle) com.google.android.material.R.attr.colorOnSurfaceVariant
                        else androidx.appcompat.R.attr.colorPrimary))
                    val action = getString(if (idle) R.string.main_live_action else R.string.ui_manage)
                    b.btnLiveTranslate.contentDescription = getString(R.string.home_action_label, action, b.tvLiveState.text)
                }
            }
        }
        b.btnLiveTranslate.setOnClickListener {
            if (LiveTranslateService.ocrRunning()) showImmersiveGuide()
            else startActivity(Intent(this, LiveTranslateActivity::class.java))
        }

        // v1.21.0：引擎是翻译行为的核心上下文，不应只能从“设置索引 → 引擎”
        // 两层菜单进入。首页给一个当前值入口，点击直接进配置页。
        b.btnEngineQuick.setOnClickListener {
            startActivity(Intent(this, EngineSettingsActivity::class.java))
        }

        b.tvSrcLang.setOnClickListener { chooseLanguage(true) }
        b.tvTargetLang.setOnClickListener { chooseLanguage(false) }
        refreshLangRow()

        b.btnSwapLang.setOnClickListener {
            // 自动检测不能作为目标语言。默认译成英语，原目标为英语时改用简体中文。
            val src = App.prefs.sourceLang
            val tgt = App.prefs.targetLang
            App.prefs.sourceLang = tgt
            App.prefs.targetLang = when {
                src != SOURCE_AUTO -> src
                tgt == FALLBACK_LANG -> "zh"
                else -> FALLBACK_LANG
            }
            refreshLangRow()
        }

        // ---- 设置与权限 ----
        b.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        b.btnCenter.setOnClickListener { startActivity(Intent(this, CenterActivity::class.java)) }
        b.btnCaptions.setOnClickListener {
            startActivity(Intent(this, CenterActivity::class.java).putExtra("tab", 1))
        }
        b.btnImmersive.setOnClickListener { showImmersiveGuide() }
        b.btnPermission.setOnClickListener {
            startActivity(Intent(this, PermissionActivity::class.java))
        }

        openPickerIfRequested(intent)

        // v1.13.0：首次启动自动进引导。
        // 只出现一次 —— 跳过与走完都会置位 onboardingDone；想再看走
        // 设置 → 关于与用法 →「重新查看引导」。
        if (!App.prefs.onboardingDone) {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }

        // Android 13+ 请求通知权限（前台服务通知 + 开机重开提醒需要）
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    private fun immersiveReady() = App.prefs.floatingBall && App.prefs.ballQuickMenu &&
        App.prefs.overlayEnabled && isAccessibilityEnabled() && Settings.canDrawOverlays(this)

    private var pendingSmart = false
    private var pendingProfile: String? = null

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("smart_capture", pendingSmart)
        outState.putString("ocr_profile", pendingProfile)
        super.onSaveInstanceState(outState)
    }

    private val capturePermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val smart = pendingSmart
        val profile = pendingProfile
        pendingProfile = null
        pendingSmart = false
        if (result.resultCode != RESULT_OK || data == null) {
            toast(getString(R.string.live_translate_t22))
        } else if (CaptionService.running) {
            toast(getString(R.string.v2_caption_busy))
        } else if (Settings.canDrawOverlays(this) && LiveTranslateService.state.value.phase == Phase.STOPPED) {
            runCatching {
                LiveTranslateService.startCapture(this, result.resultCode, data, ocr = true, profile = profile)
                ReadingMode.selected = if (smart) ReadingMode.SMART else ReadingMode.OCR
                refreshHero()
                updateStatus()
                toast(getString(R.string.mode_ocr_wait))
            }.onFailure { toast(getString(R.string.mode_ocr_error)) }
        } else toast(getString(R.string.mode_ocr_error))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPickerIfRequested(intent)
    }

    private fun openPickerIfRequested(source: Intent) {
        if (source.getBooleanExtra("reading_picker", false)) {
            source.removeExtra("reading_picker")
            if (ReadingMode.selected == ReadingMode.SMART && recommendOcr() && !LiveTranslateService.ocrRunning()) {
                showOcrGuide(smart = true)
            } else showImmersiveGuide()
        }
    }

    private fun recommendOcr() = ReadingMode.recommendation(isAccessibilityEnabled()) == ReadingMode.OCR

    private fun refreshHero() {
        b.tvImmersive.setText(when {
            LiveTranslateService.ocrRunning() -> R.string.mode_ocr_active
            ReadingMode.selected == ReadingMode.SMART -> when {
                recommendOcr() -> R.string.smart_ocr_ready
                immersiveReady() -> R.string.smart_nodes_ready
                else -> R.string.smart_setup
            }
            ReadingMode.selected == ReadingMode.OCR -> R.string.mode_ocr_idle
            ReadingMode.disconnected && !isAccessibilityEnabled() -> R.string.mode_lost
            ReadingMode.selected == ReadingMode.COMPAT -> R.string.mode_compat
            immersiveReady() -> R.string.immersive_ready
            else -> R.string.immersive_hint
        })
        b.heroAction.setText(if (LiveTranslateService.ocrRunning()) R.string.mode_ocr_end else R.string.mode_choose)
    }

    private fun dialog() = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)

    private fun showImmersiveGuide() {
        if (LiveTranslateService.ocrRunning()) {
            dialog().setTitle(R.string.mode_ocr_notify)
                .setPositiveButton(R.string.mode_ocr_end) { _, _ -> LiveTranslateService.stop(this) }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        val useOcr = recommendOcr()
        val labels = ReadingMode.entries.map { mode ->
            getString(when (mode) {
                ReadingMode.SMART -> if (useOcr) R.string.smart_ocr else R.string.smart_nodes
                ReadingMode.STANDARD -> R.string.mode_standard
                ReadingMode.COMPAT -> R.string.mode_compat
                ReadingMode.OCR -> R.string.mode_ocr
            })
        }.toTypedArray()
        dialog().setTitle(R.string.immersive_title)
            .setSingleChoiceItems(labels, ReadingMode.selected.ordinal) { picker, index ->
                picker.dismiss()
                val mode = ReadingMode.entries[index]
                when {
                    mode == ReadingMode.OCR -> showOcrGuide(smart = false)
                    mode == ReadingMode.SMART && useOcr -> showOcrGuide(smart = true)
                    else -> showNodeGuide(mode, labels[index])
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showNodeGuide(mode: ReadingMode, label: String) {
        val help = if (mode == ReadingMode.COMPAT) R.string.mode_compat_help else R.string.mode_standard_help
        val needsPermission = !isAccessibilityEnabled() || !Settings.canDrawOverlays(this)
        val action = when {
            needsPermission -> R.string.immersive_permission
            immersiveReady() -> R.string.mode_confirm
            else -> R.string.immersive_setup
        }
        val intro = if (mode == ReadingMode.SMART) getString(R.string.smart_intro) + "\n\n" else ""
        dialog().setTitle(label).setMessage(intro + getString(help) + "\n\n" + getString(R.string.immersive_help))
            .setPositiveButton(action) { _, _ ->
                ReadingMode.selected = mode
                refreshHero()
                updateStatus()
                if (needsPermission) b.btnPermission.performClick()
                else if (!immersiveReady()) {
                    App.prefs.overlayEnabled = true
                    App.prefs.floatingBall = true
                    App.prefs.ballQuickMenu = true
                    runCatching { com.hunter.screentranslator.service.OverlayService.setBallEnabled(this, true) }
                        .onSuccess { refreshHero() }
                        .onFailure { toast(getString(R.string.immersive_unavailable)) }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showOcrGuide(smart: Boolean) {
        if (CaptionService.running) {
            toast(getString(R.string.v2_caption_busy))
            return
        }
        if (LiveTranslateService.state.value.phase != Phase.STOPPED) {
            toast(getString(R.string.mode_ocr_conflict))
            return
        }
        val profiles = com.hunter.screentranslator.util.ReadingProfiles.choices()
        val readiness = App.prefs.readiness()
        if (profiles.isEmpty() && readiness is com.hunter.screentranslator.api.EngineReadiness.NotReady) {
            dialog().setMessage(readiness.reason).setPositiveButton(R.string.mode_engine) { _, _ ->
                b.btnEngineQuick.performClick()
            }.setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        val allowed = Settings.canDrawOverlays(this)
        val intro = if (smart) getString(R.string.smart_ocr_reason) + "\n\n" else ""
        val picker = if (profiles.isEmpty() || !allowed) null else android.widget.Spinner(this).apply {
            val options = listOf("本次 OCR · 全局设置") + profiles.map { pkg ->
                val name = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)) }
                    .getOrDefault(pkg)
                "$name · ${com.hunter.screentranslator.util.ReadingProfiles.engineLabel(pkg)}"
            }
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            contentDescription = "本次 OCR 阅读方案"
        }
        val guide = dialog().setTitle(if (smart) R.string.smart_ocr else R.string.mode_ocr)
            .setMessage(intro + getString(R.string.mode_ocr_help))
        if (picker != null) guide.setView(android.widget.FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(picker, -1, pad * 3)
        })
        if (smart) {
            guide.setNeutralButton(R.string.smart_reset) { _, _ ->
                showNodeGuide(ReadingMode.STANDARD, getString(R.string.mode_standard))
            }
        }
        guide
            .setPositiveButton(if (allowed) R.string.mode_ocr_start else R.string.immersive_permission) { _, _ ->
                if (!Settings.canDrawOverlays(this)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
                } else {
                    val manager = getSystemService(android.media.projection.MediaProjectionManager::class.java)
                    val selected = profiles.getOrNull((picker?.selectedItemPosition ?: 0) - 1)
                    val status = com.hunter.screentranslator.util.ReadingProfiles.readiness(selected)
                    if (status is com.hunter.screentranslator.api.EngineReadiness.NotReady) {
                        toast(status.reason)
                        return@setPositiveButton
                    }
                    if (CaptionService.running) {
                        toast(getString(R.string.v2_caption_busy))
                        return@setPositiveButton
                    }
                    pendingSmart = smart
                    pendingProfile = selected
                    capturePermission.launch(manager.createScreenCaptureIntent())
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        refreshHero()
        // 回到前台时若权限齐全，确保悬浮窗服务在跑
        maybeStartOverlay()

        // v1.20.1：设置页里也能改语言（「翻译引擎与语言」那两个下拉）。
        // 从那里改完返回主页时，这里必须重新同步一次，
        // 否则主页还显示旧的 —— 同一个设置有两个入口，就得有两个出口都刷新。
        if (::b.isInitialized) {
            refreshLangRow()
            refreshEngineQuickEntry()
        }
    }

    /**
     * 首页引擎快捷入口显示“当前引擎 · 切换或配置”。
     *
     * 不把引擎下拉直接复制到主页：不同引擎的 Key、Base URL、模型字段差异很大，
     * 强行展开只会把首页重新做成旧版 1423 行巨页。主页只显示上下文和入口，
     * 复杂字段仍留在专属页面，这是“前移高频选择，不复制低频表单”的边界。
     */
    private fun refreshEngineQuickEntry() {
        val engine = TranslationEngine.fromKey(App.prefs.engine)
        b.tvHomeEngine.text = engine.displayName
    }

    /** 只显示两个最关键的权限状态：一眼看出这 App 现在能不能干活 */
    private fun updateStatus() {
        val ok = resColor(R.color.md_success)
        val bad = resColor(R.color.md_warning)

        val enabled = isAccessibilityEnabled()
        val optional = ReadingMode.usesOcr(enabled)
        b.tvMainAccessStatus.setText(when {
            enabled -> R.string.ui_ready
            optional -> R.string.smart_ocr_optional
            else -> R.string.ui_required
        })
        b.tvMainAccessStatus.setTextColor(if (enabled || optional) ok else bad)
        // 记住用户开启过无障碍（开机被 ROM 关掉时发提醒）
        if (enabled) App.prefs.accessibilityEverOn = true

        val overlayOk = Settings.canDrawOverlays(this)
        b.tvMainOverlayStatus.text = getString(if (overlayOk) R.string.ui_granted else R.string.ui_denied)
        b.tvMainOverlayStatus.setTextColor(if (overlayOk) ok else bad)
    }

    private companion object {
        /**
         * 交换语言时"自动识别"的替身。
         *
         * 目标语言不能是 auto —— 没有"翻译成自动识别"这回事。
         * 源语言是 auto 而用户点了交换时，把目标语言落成英语：
         * 这是绝大多数用户的中转语言，且所有 13 个引擎都支持，
         * 不会出现"换一下语言对就报不支持该语言"的情况。
         */
        const val FALLBACK_LANG = "en"
    }
}
