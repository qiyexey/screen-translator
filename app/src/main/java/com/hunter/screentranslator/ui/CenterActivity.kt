package com.hunter.screentranslator.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.View
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.TinyAsr
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.EngineReadiness
import com.hunter.screentranslator.api.HyMtDeviceSupport
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.api.Usage
import com.hunter.screentranslator.databinding.ActivityCenterBinding
import com.hunter.screentranslator.service.CaptionService
import com.hunter.screentranslator.service.LiveTranslateService
import com.hunter.screentranslator.service.OverlayService
import com.hunter.screentranslator.util.EdgeToEdge
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.HyMtModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep the exact export chosen by the user across picker rotations, in memory only. */
internal class SubtitleExportModel : ViewModel() {
    private var snapshot = ""

    fun prepare(text: String): Boolean {
        snapshot = text
        return text.isNotEmpty()
    }

    fun take(): String = snapshot.also { snapshot = "" }
}

class CenterActivity : BaseActivity() {
    private lateinit var b: ActivityCenterBinding
    private val config = Experience
    private val routes by lazy { resources.getStringArray(R.array.v2_routes) }
    private val scripts by lazy { resources.getStringArray(R.array.v2_scripts) }
    private val tones by lazy { resources.getStringArray(R.array.v2_tones) }
    private var playback = false
    private val pendingExport by viewModels<SubtitleExportModel>()
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) authorize() else toast(getString(R.string.v2_caption_error))
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK && it.data != null) startAudio(it.data)
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        val content = pendingExport.take()
        if (uri != null) lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    check(content.isNotEmpty())
                    requireNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(content) }
                }.isSuccess
            }
            toast(getString(if (ok) R.string.v2_caption_saved else R.string.v2_caption_save_error))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCenterBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }
        playback = savedInstanceState?.getBoolean("play") ?: false
        val pages = listOf(b.reading, b.audio, b.engines)
        fun show(index: Int) {
            pages.forEachIndexed { i, view -> view.visibility = if (i == index) View.VISIBLE else View.GONE }
            b.scroll.scrollTo(0, 0)
            update()
        }
        listOf(R.string.v2_tab1, R.string.v2_tab2, R.string.v2_tab3).forEach {
            b.tabs.addTab(b.tabs.newTab().setText(it))
        }
        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = show(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = show(tab.position)
        })
        b.tabs.getTabAt(savedInstanceState?.getInt("tab") ?: intent.getIntExtra("tab", 0))?.select()
        b.rules.setOnClickListener {
            startActivity(Intent(this, AppFilterActivity::class.java).putExtra("rules", true))
        }
        b.smartLayout.isChecked = config.smartLayout
        b.smartLayout.setOnCheckedChangeListener { _, enabled -> config.smartLayout = enabled }
        b.sceneAdaptation.isChecked = config.sceneAdaptation
        b.sceneAdaptation.setOnCheckedChangeListener { _, enabled -> config.sceneAdaptation = enabled }
        b.hybridReading.isEnabled = Build.VERSION.SDK_INT >= 30
        b.hybridReading.isChecked = b.hybridReading.isEnabled && config.hybridReading
        if (!b.hybridReading.isEnabled) b.hybridHelp.setText(R.string.reading_hybrid_unavailable)
        b.hybridReading.setOnCheckedChangeListener { _, enabled -> config.hybridReading = enabled }
        b.contextual.isChecked = config.contextual
        b.contextual.setOnCheckedChangeListener { _, enabled ->
            config.contextual = enabled
            b.captionContext.isEnabled = enabled
        }
        b.shortcuts.isChecked = App.prefs.ballQuickMenu && App.prefs.floatingBall
        b.shortcuts.setOnCheckedChangeListener { _, enabled ->
            App.prefs.ballQuickMenu = enabled
            if (enabled) {
                App.prefs.floatingBall = true
                App.prefs.overlayEnabled = true
                if (!Settings.canDrawOverlays(this) || !isAccessibilityEnabled()) {
                    startActivity(Intent(this, PermissionActivity::class.java))
                } else runCatching { OverlayService.setBallEnabled(this, true) }
            }
        }
        b.reply.setOnClickListener {
            choose(R.string.v2_reply, LANG_DISPLAY.values.toTypedArray()) { config.reply = LANG_DISPLAY.keys.elementAt(it) }
        }
        b.tone.setOnClickListener {
            choose(R.string.v2_tone, tones) { config.store.edit().putInt("tone", it).apply() }
        }
        b.ocr.setOnClickListener { choose(R.string.v2_ocr, scripts) { config.script = it } }
        b.local.setOnClickListener { models() }
        b.route.setOnClickListener {
            choose(R.string.v2_route, routes) {
                if (it in 2..4 && (!HyMtDeviceSupport.isSupported ||
                        App.prefs.readiness(TranslationEngine.HYMT_LOCAL) !is EngineReadiness.Ready)) {
                    toast(getString(R.string.v2_choose_local))
                    models()
                } else config.routing = it
            }
        }
        b.speech.isChecked = config.deviceSpeech
        b.speech.setOnCheckedChangeListener { button, enabled ->
            if (enabled && (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this))) {
                button.isChecked = false
                toast(getString(R.string.v2_speech_missing))
            } else {
                config.deviceSpeech = enabled
                if (enabled) App.prefs.voiceEngine = "system"
                update()
            }
        }
        b.price.setOnClickListener {
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(java.text.NumberFormat.getNumberInstance().apply { isGroupingUsed = false }.format(config.store.getFloat("rate", 0f)))
                selectAll()
            }
            MaterialAlertDialogBuilder(this).setTitle(R.string.v2_rate).setView(input)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val rate = input.text.toString().replace(',', '.').toFloatOrNull()
                    if (rate != null && rate.isFinite() && rate >= 0) {
                        config.store.edit().putFloat("rate", rate).apply()
                        update()
                    }
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        b.stats.setOnClickListener { update() }
        b.reset.setOnClickListener {
            MaterialAlertDialogBuilder(this).setMessage(R.string.v2_reset_note)
                .setPositiveButton(R.string.v2_reset) { _, _ -> Usage.reset(); update() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        (b.videoPreview.parent as View).clipToOutline = true
        b.bilingual.isChecked = config.bilingual
        b.bottom.isChecked = config.bottom
        b.bilingual.setOnCheckedChangeListener { _, on -> config.bilingual = on; preview() }
        b.bottom.setOnCheckedChangeListener { _, on -> config.bottom = on; preview() }
        b.captionContext.setOnCheckedChangeListener { _, on -> config.captionContext = on }
        b.captionTerms.setOnClickListener {
            startActivity(Intent(this, GlossaryActivity::class.java).putExtra("topic", "caption"))
        }
        b.videoSource.setOnClickListener { selectLanguage(true) }
        b.videoTarget.setOnClickListener { selectLanguage(false) }
        b.subtitleStyle.setOnClickListener {
            choose(R.string.video_style, resources.getStringArray(R.array.subtitle_styles)) { config.subtitleStyle = it }
        }
        b.subtitleSize.setOnClickListener {
            choose(R.string.video_size, resources.getStringArray(R.array.subtitle_sizes)) { config.subtitleSize = it }
        }
        b.asr.setOnClickListener { startActivity(Intent(this, AsrSettingsActivity::class.java)) }
        b.play.isEnabled = Build.VERSION.SDK_INT >= 29
        b.play.setOnClickListener { begin(true) }
        b.mic.setOnClickListener { begin(false) }
        b.stop.setOnClickListener { stopService(Intent(this, CaptionService::class.java)) }
        b.drain.setOnClickListener {
            runCatching { startService(Intent(this, CaptionService::class.java).setAction("drain")) }
                .onFailure { toast(getString(R.string.v2_caption_error)) }
        }
        b.clear.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(R.string.v2_caption_clear)
                .setPositiveButton(android.R.string.ok) { _, _ -> CaptionService.track.clear() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        b.export.setOnClickListener {
            if (!pendingExport.prepare(CaptionService.track.export())) toast(getString(R.string.v2_no_notes))
            else export.launch("subtitles.srt")
        }
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(CaptionService.observing, CaptionService.draining,
                CaptionService.skipped) { on, ending, dropped -> Triple(on, ending, dropped) }
                .collect { (on, ending, dropped) ->
                val state = getString(when {
                    ending -> R.string.caption_draining
                    on -> R.string.v2_live_on
                    else -> R.string.video_ready
                })
                b.status.text = if (dropped == 0) state else state + "\n" + getString(R.string.caption_dropped, dropped)
                b.drain.visibility = if (on && !ending) View.VISIBLE else View.GONE
                b.export.isEnabled = !ending
                b.stop.visibility = if (on) View.VISIBLE else View.GONE
                b.mic.visibility = if (on) View.GONE else View.VISIBLE
                b.play.visibility = if (on) View.GONE else View.VISIBLE
                b.audioHelp.setText(if (on) R.string.v2_caption_stop_hint else R.string.v2_caption_help)
                b.videoSource.isEnabled = !on
                b.videoTarget.isEnabled = !on
                b.asr.isEnabled = !on
                b.play.isEnabled = !on && Build.VERSION.SDK_INT >= 29
                b.mic.isEnabled = !on
            }
        }
        if (savedInstanceState == null && intent.getBooleanExtra("video_quick", false) &&
            Build.VERSION.SDK_INT >= 29 && !CaptionService.running) {
            begin(true)
        }
    }

    private fun selectLanguage(source: Boolean) {
        val tiny = App.prefs.useTinyAsr
        val codes = when {
            !source -> LANG_DISPLAY.keys.toList()
            tiny -> TinyAsr.languages
            else -> listOf("auto") + LANG_DISPLAY.keys
        }
        val options = listOf(getString(R.string.video_follow)) + codes.map { LANG_DISPLAY[it] ?: getString(R.string.video_auto) }
        choose(if (source) R.string.video_listen else R.string.video_target, options.toTypedArray()) {
            config.store.edit().putString(if (source) "subtitle.from.$tiny" else "subtitle.to", codes.getOrNull(it - 1)).apply()
        }
    }

    private fun preview() {
        b.subtitleStyle.text = resources.getStringArray(R.array.subtitle_styles)[config.subtitleStyle]
        b.subtitleSize.text = resources.getStringArray(R.array.subtitle_sizes)[config.subtitleSize]
        val params = b.videoPreview.layoutParams as android.widget.FrameLayout.LayoutParams
        params.gravity = android.view.Gravity.CENTER_HORIZONTAL or
            (if (config.bottom) android.view.Gravity.BOTTOM else android.view.Gravity.TOP)
        b.videoPreview.layoutParams = params
        b.videoPreview.show(getString(R.string.video_sample_source), getString(R.string.video_sample_target), config.bilingual)
    }

    private fun choose(title: Int, items: Array<String>, action: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(title).setItems(items) { _, i -> action(i); update() }.show()
    }

    private fun models() {
        startActivity(Intent(this, EngineSettingsActivity::class.java).putExtra("engine", TranslationEngine.HYMT_LOCAL.key))
    }

    private fun begin(internal: Boolean) {
        if (CaptionService.running || LiveTranslateService.state.value.phase != LiveTranslateService.Phase.STOPPED) {
            toast(getString(R.string.v2_caption_busy))
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(this, PermissionActivity::class.java))
            return
        }
        val readiness = App.prefs.readiness()
        if (readiness is EngineReadiness.NotReady) {
            toast(readiness.reason)
            return
        }
        val tiny = App.prefs.useTinyAsr
        val code = config.subtitleSource(tiny)
        if (tiny && !TinyAsr.ready(this, code)) {
            val bytes = TinyAsr.remaining(this, code)
            if (bytes == 0) return toast(getString(R.string.tiny_unavailable))
            MaterialAlertDialogBuilder(this).setTitle(getString(R.string.tiny_missing, LANG_DISPLAY[code] ?: code))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(getString(R.string.tiny_download, bytes / 1_000_000.0)) { _, _ ->
                    lifecycleScope.launch {
                        b.play.isEnabled = false
                        b.mic.isEnabled = false
                        b.videoSource.isEnabled = false
                        try {
                            TinyAsr.download(applicationContext, code) { b.play.text = getString(R.string.tiny_progress, it) }
                            toast(getString(R.string.tiny_ready))
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { toast(getString(R.string.voice_transcription_error, e.message?.take(80))) }
                        finally {
                            b.play.setText(R.string.v2_play)
                            b.play.isEnabled = !CaptionService.running && Build.VERSION.SDK_INT >= 29
                            b.mic.isEnabled = !CaptionService.running
                            b.videoSource.isEnabled = !CaptionService.running
                        }
                    }
                }.show()
            return
        }
        if (!tiny && App.prefs.asrApiKey.isBlank() &&
            App.prefs.asrBaseUrl.trim().trimEnd('/') == "https://api.openai.com/v1") {
            b.asr.performClick()
            return
        }
        playback = internal
        fun requestAudio() {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.RECORD_AUDIO) else authorize()
        }
        // Only skip our own repeat notice for local playback. Never skip Android consent.
        val localNotice = "subtitle.notice." + App.prefs.engine
        if (internal && tiny && config.store.getBoolean(localNotice, false)) return requestAudio()
        MaterialAlertDialogBuilder(this).setTitle(if (internal) R.string.v2_play else R.string.v2_microphone)
            .setMessage((if (tiny) getString(R.string.tiny_intro, LANG_DISPLAY[code] ?: code)
                else getString(R.string.v2_audio_intro)) + "\n" + getString(if (internal) R.string.video_notice else R.string.v2_caption_stop_hint))
            .setPositiveButton(R.string.v2_caption_start) { _, _ ->
                if (internal && tiny) config.store.edit().putBoolean(localNotice, true).apply()
                requestAudio()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun authorize() {
        if (playback) {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection.launch(manager.createScreenCaptureIntent())
        } else startAudio(null)
    }

    private fun startAudio(grant: Intent?) {
        val intent = Intent(this, CaptionService::class.java).setAction(if (grant != null) "playback" else "mic")
        if (grant != null) intent.putExtra("grant", grant)
        runCatching { startForegroundService(intent) }
            .onSuccess { if (this.intent.getBooleanExtra("video_quick", false)) finish() }
            .onFailure { toast(getString(R.string.v2_caption_error)) }
    }

    private fun update() {
        b.captionContext.isEnabled = config.contextual
        b.captionContext.isChecked = config.captionContext
        val tiny = App.prefs.useTinyAsr
        b.audioIntro.setText(if (tiny) R.string.video_tiny else R.string.video_whisper)
        b.videoSource.text = LANG_DISPLAY[config.subtitleSource(tiny)] ?: getString(R.string.video_auto)
        b.videoTarget.text = LANG_DISPLAY[config.subtitleTarget] ?: config.subtitleTarget
        b.bilingual.isChecked = config.bilingual
        b.bottom.isChecked = config.bottom
        preview()
        fun summary(title: Int, value: String) = getString(R.string.v2_status, getString(title), value)
        b.reply.text = summary(R.string.v2_reply, LANG_DISPLAY[config.reply] ?: config.reply)
        b.tone.text = summary(R.string.v2_tone, tones[config.store.getInt("tone", 0)])
        b.route.text = summary(R.string.v2_route, routes[config.routing])
        b.routeDesc.setText(when (config.routing) {
            3 -> R.string.route_balanced_info
            4 -> R.string.route_economy_info
            else -> R.string.v2_route_desc
        })
        b.speech.text = summary(R.string.v2_speech, getString(if (config.deviceSpeech) R.string.v2_speech_on else R.string.v2_speech_off))
        b.ocr.text = summary(R.string.v2_ocr, scripts[config.script])
        b.models.text = getString(R.string.v2_models, HyMtModelStore.readyQuants().size, HyMtModelStore.usedBytes() / 1048576.0)
        val calls = Usage.value("calls")
        val remote = Usage.value("cloud")
        val rate = config.store.getFloat("rate", 0f)
        val priced = config.store.contains("rate")
        val cost = if (priced) getString(R.string.v2_yuan, remote * rate.toDouble() / 1e6) else getString(R.string.v2_unset)
        b.price.text = if (priced) summary(R.string.v2_price, rate.toString()) else getString(R.string.v2_rate)
        b.count.text = getString(R.string.v2_count, calls, Usage.value("images"), Usage.value("hits"),
            Usage.value("errors"), Usage.value("ms") / maxOf(1L, calls), Usage.value("chars"), remote, cost)
    }

    override fun onResume() {
        super.onResume()
        update()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tab", b.tabs.selectedTabPosition)
        outState.putBoolean("play", playback)
        super.onSaveInstanceState(outState)
    }
}
