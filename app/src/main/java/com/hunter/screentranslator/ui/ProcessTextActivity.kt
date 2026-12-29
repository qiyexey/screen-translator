package com.hunter.screentranslator.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.service.OverlayService
import com.hunter.screentranslator.service.WordLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 系统文字选择菜单入口。
 * 优先在悬浮窗显示。无权限或窗口不可用时，改用输入翻译页。
 */
class ProcessTextActivity : AppCompatActivity() {
    companion object {
        private var selection = 0L
        private var lookup: Job? = null

        private fun translateSelection(text: String) {
            // The transparent activity closes before the engine responds.
            lookup = App.appScope.launch {
                val preview = text.take(300)
                val translated = try {
                    if (WordLookup.tryShow(text, "[菜单划词]")) return@launch
                    ensureActive()
                    OverlayService.updateAwait(preview, "正在翻译…")
                    TranslatorFactory.current().translate(text, App.prefs.targetLang, App.prefs.sourceLang)
                        .getOrThrow().also { check(it.isNotBlank()) { "没有收到译文" } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "翻译失败：${e.message ?: "未知错误"}"
                }
                ensureActive()
                OverlayService.updateAwait(preview, translated)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim()

        if (text.isNullOrBlank()) {
            finish()
            return
        }

        lookup?.cancel()
        val id = ++selection
        lifecycleScope.launch {
            try {
                // A cached result can arrive before a cold foreground service is ready.
                val available = Settings.canDrawOverlays(this@ProcessTextActivity) &&
                    (OverlayService.panelReady() || startPanel())
                if (id != selection || isFinishing) return@launch
                if (available) translateSelection(text)
                else startActivity(Intent(this@ProcessTextActivity, TranslateInputActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                })
            } finally {
                finish()
            }
        }
    }

    private suspend fun startPanel(): Boolean {
        try {
            OverlayService.start(this)
        } catch (_: RuntimeException) {
            return false
        }
        return withTimeoutOrNull(1000L) {
            while (!OverlayService.panelReady()) delay(40L)
            true
        } ?: false
    }
}
