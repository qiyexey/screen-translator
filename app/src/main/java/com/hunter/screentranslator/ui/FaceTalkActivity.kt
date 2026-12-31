package com.hunter.screentranslator.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import com.hunter.screentranslator.api.TinyAsr
import com.hunter.screentranslator.util.TalkRecorder
import android.os.Bundle
import android.os.LocaleList
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.util.EdgeToEdge
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.Speaker
import kotlinx.coroutines.*

class FaceTalkActivity : BaseActivity() {
    private lateinit var top: Side
    private lateinit var bottom: Side
    private var pending: Side? = null
    private var active: Side? = null
    private var recorder: TalkRecorder? = null
    private var dictation: Job? = null
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val side = pending
        pending = null
        if (side != null && granted) dictate(side)
        else if (!granted) toast("麦克风权限未开启，仍可使用输入法")
    }

    private fun dictate(side: Side) {
        if (active != null) {
            if (active == side) recorder?.finish()
            return
        }
        val code = side.lang
        if (code !in TinyAsr.languages) return toast("该语言暂不支持 TinyASR，请使用输入法")
        if (!TinyAsr.ready(this, code)) {
            val size = TinyAsr.remaining(this, code)
            if (size == 0) return toast(getString(R.string.tiny_unavailable))
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.tiny_missing, LANG_DISPLAY[code] ?: code))
                .setMessage("仅下载本侧需要的模型，不改变其他页面的听写语言。下载完成后再点 TinyASR 开始。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(getString(R.string.tiny_download, size / 1_000_000.0)) { _, _ ->
                    runTurn(side) {
                        side.tiny.text = getString(R.string.talk_percent, 0)
                        TinyAsr.download(applicationContext, code) { side.tiny.text = getString(R.string.talk_percent, it) }
                        toast(getString(R.string.tiny_ready))
                    }
                }.show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pending = side
            microphone.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        Speaker.stop()
        WindowCompat.getInsetsController(window, side.input).hide(WindowInsetsCompat.Type.ime())
        runTurn(side) {
            val mic = TalkRecorder()
            recorder = mic
            side.tiny.isEnabled = true
            side.tiny.setText(R.string.talk_finish)
            val pcm = mic.capture()
            recorder = null
            side.tiny.isEnabled = false
            side.tiny.setText(R.string.talk_recognizing)
            val text = if (pcm.size < 3200) "" else TinyAsr.recognize(applicationContext, code, pcm)
            currentCoroutineContext().ensureActive()
            if (text.isBlank()) toast("没有听清，请再说一次")
            else {
                if (side.input.text.isNotBlank() && code !in listOf("zh", "zh-TW", "ja")) side.input.append(" ")
                side.input.append(text)
            }
        }
    }

    private fun runTurn(side: Side, action: suspend () -> Unit) {
        if (active != null) return
        active = side
        top.lock(true)
        bottom.lock(true)
        dictation = lifecycleScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(getString(R.string.voice_transcription_error, e.message?.take(80)))
            } finally {
                recorder = null
                active = null
                top.lock(false)
                bottom.lock(false)
            }
        }
    }

    override fun onPause() {
        if (recorder != null) {
            recorder?.finish()
            dictation?.cancel()
        }
        super.onPause()
    }
    private fun button(title: Int, filled: Boolean = false, click: () -> Unit) = MaterialButton(this, null,
        if (filled) com.google.android.material.R.attr.materialButtonStyle
        else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        if (!filled) strokeWidth = 0
        setText(title)
        minWidth = 0
        minHeight = dp(48)
        cornerRadius = dp(16)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconSize = dp(19)
        iconPadding = dp(5)
        textSize = 14f
        setPadding(dp(6), dp(5), dp(6), dp(5))
        setOnClickListener { click() }
    }

    private fun LinearLayout.cell(view: View) = addView(view,
        LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })

    private inner class Side(var lang: String) {
        val ctx = this@FaceTalkActivity
        val wrap = ScrollView(ctx).apply {
            isFillViewport = true
            setBackgroundResource(R.drawable.bg_v2_sheet)
            clipToOutline = true
        }
        private val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(8), dp(13), dp(10))
        }
        private val language = button(R.string.talk_title) { choose() }.apply {
            setIconResource(R.drawable.ic_expand)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val input = EditText(ctx).apply {
            setHint(R.string.talk_input_hint)
            minLines = 1
            maxLines = 3
            textSize = 16f
            setBackgroundResource(R.drawable.bg_v2_tool)
            setHintTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(52)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val output = TextView(ctx).apply {
            textSize = 24f
            setLineSpacing(dp(4).toFloat(), 1f)
            minHeight = dp(76)
            gravity = Gravity.CENTER_VERTICAL
            setHintTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setTextIsSelectable(true)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary))
            setHint(R.string.talk_output)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val submit = button(R.string.talk_submit, filled = true) {
            if (task?.isActive == true) cancelRequest() else translate()
        }.apply { setIconResource(R.drawable.ic_translate) }
        private val keyboard = button(R.string.talk_mic) { openKeyboard() }
        val tiny = button(R.string.talk_tiny) { dictate(this) }
        private val speak = button(R.string.talk_speak) {
            Speaker.speak(ctx, output.text.toString(), lang)
        }.apply {
            setIconResource(R.drawable.ic_volume)
            isEnabled = false
        }
        fun lock(busy: Boolean) {
            language.isEnabled = !busy
            speak.isEnabled = !busy && output.text.isNotBlank()
            tiny.isEnabled = !busy
            keyboard.isEnabled = !busy
            input.isEnabled = !busy
            submit.isEnabled = !busy
            if (!busy) tiny.setText(R.string.talk_tiny)
        }
        var task: Job? = null
        init {
            updateLanguage()
            input.doAfterTextChanged { if (task != null) cancelRequest() }
            wrap.addView(layout)
            val row = LinearLayout(ctx)
            row.cell(language)
            output.doAfterTextChanged {
                speak.isEnabled = active == null && !it.isNullOrBlank()
                val hasText = !it.isNullOrBlank()
                output.textSize = if (hasText) 24f else 16f
                output.gravity = if (hasText) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
                output.setBackgroundResource(if (hasText) R.drawable.bg_result_card else 0)
                output.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer))
                output.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    0, if (hasText) 0 else R.drawable.ic_conversation, 0, 0
                )
                output.compoundDrawablePadding = dp(8)
            }
            row.addView(speak)
            layout.addView(row)
            layout.addView(output, LinearLayout.LayoutParams(-1, -2, 1f).apply { setMargins(0, dp(4), 0, dp(8)) })
            layout.addView(input)
            val controls = LinearLayout(ctx)
            controls.setPadding(0, dp(6), 0, 0)
            controls.cell(keyboard)
            controls.cell(tiny)
            tiny.setIconResource(R.drawable.ic_mic)
            controls.cell(submit)
            layout.addView(controls)
        }
        private fun cancelRequest() {
            task?.cancel()
            task = null
            submit.setText(R.string.talk_submit)
        }
        fun reset() {
            cancelRequest()
            output.text = ""
        }
        private fun choose() {
            val other = if (this == top) bottom else top
            val list = LANG_DISPLAY.filterKeys { it != other.lang }
            MaterialAlertDialogBuilder(ctx).setTitle("选择这一侧的语言")
                .setItems(list.values.toTypedArray()) { _, i ->
                    val picked = list.keys.elementAt(i)
                    if (picked == lang) return@setItems
                    Speaker.stop()
                    top.reset()
                    bottom.reset()
                    lang = picked
                    updateLanguage()
                    Experience.store.edit().putString(if (this == top) "talk.top" else "talk.bottom", lang).apply()
                }.show()
        }
        private fun updateLanguage() {
            language.text = LANG_DISPLAY[lang]
            tiny.visibility = if (lang in TinyAsr.languages) View.VISIBLE else View.GONE
            input.imeHintLocales = LocaleList(Speaker.localeOf(lang))
        }
        private fun openKeyboard() {
            Speaker.stop()
            if (!input.requestFocus()) return
            input.setSelection(input.length())
            input.post {
                if (input.isAttachedToWindow && input.hasFocus()) {
                    WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
                }
            }
        }
        private fun translate() {
            val text = input.text.toString().trim()
            if (text.isBlank()) return toast("请先说话或输入文字")
            WindowCompat.getInsetsController(window, input).hide(WindowInsetsCompat.Type.ime())
            val other = if (this == top) bottom else top
            val from = lang
            val to = other.lang
            submit.setText(R.string.reader_stop)
            task = lifecycleScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val translated = withContext(Dispatchers.IO) {
                        TranslatorFactory.reading(com.hunter.screentranslator.util.ReadingRole.MESSAGE)
                            .translate(text, to, from).getOrThrow().trim()
                    }
                    ensureActive()
                    check(translated.isNotEmpty())
                    other.output.text = translated
                    other.wrap.smoothScrollTo(0, 0)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { toast("翻译失败，已保留原文，请检查引擎设置") }
                finally {
                    if (task == coroutineContext[Job]) {
                        task = null
                        submit.setText(R.string.talk_submit)
                    }
                }
            }
            task?.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = savedInstanceState
        val store = Experience.store
        val home = store.getString("talk.bottom", null)?.takeIf { it in LANG_DISPLAY } ?: App.prefs.targetLang
        val foreign = store.getString("talk.top", null)?.takeIf { it in LANG_DISPLAY && it != home }
            ?: App.prefs.sourceLang.takeIf { it in LANG_DISPLAY && it != home }
            ?: if (home == "en") "zh" else "en"
        top = Side(foreign)
        bottom = Side(home)
        fun restore(side: Side, key: String) {
            side.input.setText(state?.getString(key))
            side.output.text = state?.getString("$key.out")
        }
        restore(top, "top")
        restore(bottom, "bottom")
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val flip = button(R.string.talk_flip) {}.apply {
            setIconResource(R.drawable.ic_refresh)
            setPadding(dp(8), 0, dp(14), 0)
        }
        fun orient(reverse: Boolean) {
            top.wrap.rotation = if (reverse) 180f else 0f
            flip.setText(if (reverse) R.string.talk_unflip else R.string.talk_flip)
        }
        orient(store.getBoolean("talk.flip", true))
        flip.setOnClickListener {
            orient(top.wrap.rotation == 0f)
            store.edit().putBoolean("talk.flip", top.wrap.rotation != 0f).apply()
        }
        layout.addView(top.wrap, LinearLayout.LayoutParams(-1, 0, 1f))
        val guidance = TextView(this).apply {
            setText(R.string.talk_keyboard_help)
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setBackgroundResource(R.drawable.bg_v2_sheet)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        layout.addView(guidance, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) })
        layout.addView(bottom.wrap, LinearLayout.LayoutParams(-1, 0, 1f))
        // Keep the active input and submit button together when the keyboard reduces the viewport.
        ViewCompat.setOnApplyWindowInsetsListener(layout) { _, insets ->
            val typing = insets.isVisible(WindowInsetsCompat.Type.ime())
            top.wrap.visibility = if (typing && bottom.input.hasFocus()) View.GONE else View.VISIBLE
            bottom.wrap.visibility = if (typing && top.input.hasFocus()) View.GONE else View.VISIBLE
            guidance.visibility = if (typing) View.GONE else View.VISIBLE
            insets
        }
        setContentView(withTopAppBar(getString(R.string.talk_title), layout, flip, showBackground = true))
        EdgeToEdge.install(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        for ((key, side) in listOf("top" to top, "bottom" to bottom)) {
            outState.putString(key, side.input.text.toString().take(12000))
            outState.putString("$key.out", side.output.text.toString().take(12000))
        }
    }

    override fun onDestroy() {
        Speaker.stop()
        super.onDestroy()
    }
}
