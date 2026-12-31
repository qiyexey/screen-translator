package com.hunter.screentranslator.ui

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.TinyAsr
import com.hunter.screentranslator.api.TinyAsrNative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.databinding.ActivityAsrSettingsBinding
import com.hunter.screentranslator.util.EdgeToEdge

/**
 * 语音翻译与实时字幕共用的 TinyASR 模型和 Whisper 配置。
 *
 * 走 OpenAI 兼容的 /v1/audio/transcriptions，与"翻译引擎"是两套独立配置 ——
 * 拆页后终于不用在一堆翻译 Key 里找它。
 */
class AsrSettingsActivity : BaseActivity() {

    private lateinit var b: ActivityAsrSettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAsrSettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }

        val prefs = App.prefs
        fun refresh() {
            val code = prefs.tinyAsrLanguage
            b.tinyLanguage.text = getString(R.string.tiny_language, LANG_DISPLAY[code] ?: code)
            val bytes = TinyAsr.remaining(this, code)
            b.tinyLanguage.isEnabled = true
            b.tinyDownload.isEnabled = TinyAsrNative.available
            b.tinyDownload.text = when {
                !TinyAsrNative.available -> getString(R.string.tiny_unavailable)
                bytes == 0 -> getString(R.string.tiny_redownload)
                else -> getString(R.string.tiny_download, bytes / 1_000_000.0)
            }
        }
        b.switchTinyAsr.isChecked = prefs.useTinyAsr
        b.switchTinyAsr.setOnCheckedChangeListener { _, enabled ->
            prefs.useTinyAsr = enabled
            if (enabled) prefs.voiceEngine = "tinyasr"
            else if (prefs.voiceEngine == "tinyasr") prefs.voiceEngine = "system"
        }
        b.tinyLanguage.setOnClickListener {
            val codes = TinyAsr.languages
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tiny_title)
                .setSingleChoiceItems(codes.map { LANG_DISPLAY[it] ?: it }.toTypedArray(),
                    codes.indexOf(prefs.tinyAsrLanguage)) { dialog, index ->
                    prefs.tinyAsrLanguage = codes[index]
                    refresh()
                    dialog.dismiss()
                }.show()
        }
        fun download(code: String, repair: Boolean) {
            b.tinyLanguage.isEnabled = false
            b.tinyDownload.isEnabled = false
            b.tinyDownload.text = getString(R.string.tiny_progress, 0)
            lifecycleScope.launch {
                try {
                    TinyAsr.download(applicationContext, code, repair) {
                        b.tinyDownload.text = getString(R.string.tiny_progress, it)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toast(getString(R.string.voice_transcription_error, e.message?.take(80)))
                } finally {
                    refresh()
                }
            }
        }
        b.tinyDownload.setOnClickListener {
            val code = prefs.tinyAsrLanguage
            if (TinyAsr.remaining(this, code) > 0) download(code, false)
            else MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.tiny_repair, TinyAsr.repairBytes(code) / 1_000_000.0))
                .setPositiveButton(android.R.string.ok) { _, _ -> download(code, true) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        refresh()
        b.etAsrKey.setText(App.prefs.asrApiKey)
        b.etAsrBaseUrl.setText(App.prefs.asrBaseUrl)
        b.etAsrModel.setText(App.prefs.asrModel)

        b.btnSave.setOnClickListener {
            App.prefs.asrApiKey = b.etAsrKey.text.toString().trim()
            App.prefs.asrBaseUrl = b.etAsrBaseUrl.text.toString().trim()
                .ifBlank { "https://api.openai.com/v1" }
            App.prefs.asrModel = b.etAsrModel.text.toString().trim()
                .ifBlank { "whisper-1" }
            toast(getString(if (prefs.hasTemporarySecrets) R.string.secret_session else R.string.common_t10))
        }
    }
}
