package com.hunter.screentranslator.ui

import android.content.Intent
import android.content.res.Configuration
import android.widget.LinearLayout
import android.view.ViewGroup
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.hunter.screentranslator.api.SOURCE_AUTO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.databinding.ActivityTranslateInputBinding
import com.hunter.screentranslator.util.EdgeToEdge
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 输入翻译（v1.6.0）：打字停顿 600ms 即自动翻译。
 * 复用现有引擎体系（11 家）与目标语言配置；源语言自动识别。
 * 入口：主界面「输入翻译」按钮 / 悬浮球长按。
 */
class TranslateInputActivity : ThemedActivity() {

    private lateinit var b: ActivityTranslateInputBinding
    private val model by viewModels<InputTranslationModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityTranslateInputBinding.inflate(layoutInflater)
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            b.panels.orientation = LinearLayout.HORIZONTAL
            for (pane in b.panels.children) {
                pane.updateLayoutParams<LinearLayout.LayoutParams> {
                    width = 0
                    height = ViewGroup.LayoutParams.MATCH_PARENT
                }
            }
            b.tvInputCount.visibility = View.GONE
        }
        setContentView(b.root)
        EdgeToEdge.install(this)

        val engine = TranslationEngine.fromKey(App.prefs.engine)
        b.topAppBar.subtitle = engine.displayName
        val source = App.prefs.sourceLang
        val target = App.prefs.targetLang
        val sourceLabel = if (source == SOURCE_AUTO) getString(R.string.main_tv_src_lang) else LANG_DISPLAY[source] ?: source
        b.tvSourceLabel.text = getString(R.string.ui_source_label, sourceLabel)
        b.tvTargetLabel.text = getString(R.string.ui_target_label, LANG_DISPLAY[target] ?: target)
        b.tvInputCount.text = getString(R.string.ui_count, 0)
        showResult(getString(R.string.common_tv_result))
        val clipboard = getSystemService(ClipboardManager::class.java)
        b.btnPaste.setOnClickListener {
            val clip = clipboard.primaryClip
            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
            if (text.isNullOrBlank()) {
                Toast.makeText(this, R.string.ui_no_clip, Toast.LENGTH_SHORT).show()
            } else {
                val input = b.etInput
                val start = input.selectionStart.coerceAtLeast(0)
                val end = input.selectionEnd.coerceAtLeast(0)
                val tail = input.length() - maxOf(start, end)
                input.text?.replace(minOf(start, end), maxOf(start, end), text)
                input.setSelection((input.length() - tail).coerceIn(0, input.length()))
            }
        }
        b.btnCopy.setOnClickListener {
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.common_t07), b.tvResult.text.toString()))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.ui_copied, Toast.LENGTH_SHORT).show()
        }

        b.topAppBar.setNavigationOnClickListener { finish() }
        // v1.19.0："清空"从顶栏按钮改为 app bar 的菜单动作（M3 工具栏动作的标准位置）
        b.topAppBar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_clear) {
                b.etInput.setText("")
                true
            } else {
                false
            }
        }

        val configuration = App.prefs.translationConfiguration()
        b.etInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, t: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, t: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString()?.trim().orEmpty()
                val count = Character.codePointCount(text, 0, text.length)
                b.tvInputCount.text = getString(R.string.ui_count, count)
                model.submit(text, configuration)
            }
        })
        lifecycleScope.launch {
            // Android may restore the EditText after onStart. Replay the result only
            // once that text is available, even if the model didn't change.
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.state.collect { state ->
                    if (state.text != b.etInput.text?.toString()?.trim().orEmpty()) return@collect
                    val result = state.result
                    val translated = result?.getOrNull()
                    when {
                        state.text.isEmpty() -> showResult(getString(R.string.common_tv_result))
                        result == null -> {
                            showResult(getString(R.string.common_t11))
                            b.translationProgress.visibility = View.VISIBLE
                        }
                        !translated.isNullOrBlank() -> showResult(translated, success = true)
                        else -> showResult("翻译失败：${result.exceptionOrNull()?.message ?: "没有收到译文"}", error = true)
                    }
                }
            }
        }

        // v1.29.0：从别的 App「分享 → 翻译」进来时，把分享的文字填进输入框（随即自动翻译）
        if (savedInstanceState == null) sharedText(intent)?.let { b.etInput.setText(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedText(intent)?.let { b.etInput.setText(it) }
    }

    private fun sharedText(intent: Intent?): String? =
        intent?.takeIf { it.action == Intent.ACTION_SEND }
            ?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun showResult(message: String, success: Boolean = false, error: Boolean = false) {
        b.translationProgress.visibility = View.GONE
        b.btnCopy.isEnabled = success
        b.tvResult.setTextColor(com.google.android.material.color.MaterialColors.getColor(b.tvResult, when {
            error -> androidx.appcompat.R.attr.colorError
            success -> com.google.android.material.R.attr.colorOnSecondaryContainer
            else -> com.google.android.material.R.attr.colorOnSurfaceVariant
        }))
        b.tvResult.text = message
        b.scrollResult.scrollTo(0, 0)
    }
}

/** Restoring an EditText after rotation must not submit another billable request. */
internal class InputTranslationModel : ViewModel() {
    class State(val text: String, val result: Result<String>? = null)
    private val current = MutableStateFlow(State(""))
    val state = current.asStateFlow()
    private var configuration: Map<String, Any?>? = null
    private var job: Job? = null

    fun submit(text: String, settings: Map<String, Any?>, request: suspend (String) -> Result<String> = {
        TranslatorFactory.current().translate(it, App.prefs.targetLang, App.prefs.sourceLang)
    }) {
        if (text == state.value.text && configuration == settings) return
        configuration = settings
        job?.cancel()
        current.value = State(text)
        if (text.isEmpty()) return
        job = viewModelScope.launch {
            delay(600)
            val result = try {
                request(text)
            } catch (e: Exception) {
                Result.failure(e)
            }
            ensureActive()
            current.value = State(text, result)
        }
    }
}
