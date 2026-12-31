package com.hunter.screentranslator.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.EditorInfo
import com.hunter.screentranslator.util.MemoryKey
import com.hunter.screentranslator.util.TranslationMemory
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.Paper
import com.hunter.screentranslator.util.ReadingArea
import com.hunter.screentranslator.util.ReadingProfiles
import com.hunter.screentranslator.util.ReadingStyle
import com.hunter.screentranslator.util.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Modal snapshot. The owning session suspends capture/reading until this window closes. */
internal class ReadingPanel(
    private val ctx: Context,
    private val cover: RegionCoverView,
    private val pkg: String?,
    private val target: String,
    private val area: ReadingArea?,
    private val cache: MutableMap<String, String>,
    private val resume: (ReadingArea?) -> Unit,
    private val stop: () -> Unit,
    private val chooseProfile: ((String?) -> Unit)? = null,
    private val rescan: ((ReadingArea) -> Unit)? = null,
    private val captureDisplay: (() -> com.hunter.screentranslator.util.ReadingDisplay?)? = null
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val rows = cover.pairs()
    private val source = Experience.source(pkg)
    private var editor: View? = null
    val editing get() = editor != null
    private val rechecking = mutableSetOf<String>()
    private val root = FrameLayout(ctx)
    private val body = column()
    private val scroll = ScrollView(ctx)
    private var window: View? = null
    private var style = cover.readingStyle
    private var local = pkg != null && Experience.store.contains("reader.style.$pkg")
    private var speaking = false
    private val type = cover.wmParams.type
    private val accent = 0xff9ce8d8.toInt()
    private val muted = 0xffc0cbda.toInt()
    private fun dp(value: Int) = (value * ctx.resources.displayMetrics.density).toInt()
    private fun surface(color: Int, radius: Int = 14) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Int = 15, color: Int = -1) = TextView(ctx).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    private fun LinearLayout.actions(vararg items: Pair<String, () -> Unit>) {
        val row = LinearLayout(ctx)
        for ((title, click) in items) {
            val action = label(title, 14, accent).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                background = surface(0xff293748.toInt())
                setOnClickListener { click() }
            }
            row.addView(action, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        addView(row)
    }

    fun show() {
        root.apply {
            setBackgroundColor(0x60000000)
            setOnClickListener { finish() }
        }
        val sheet = column().apply {
            isClickable = true
            background = surface(0xff172130.toInt(), 22)
            setPadding(dp(10), dp(12), dp(10), dp(12))
            actions("双语对照" to { compare() }, "译文样式" to { customize() }, "返回阅读" to { finish() })
            scroll.addView(body)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(sheet, FrameLayout.LayoutParams(minOf(dp(540), cover.width - dp(20)),
            (cover.height * 0.76f).toInt(), Gravity.CENTER))
        val params = WindowManager.LayoutParams(-1, -1, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT)
        compare()
        try {
            wm.addView(root, params)
            window = root
        } catch (_: RuntimeException) {
            Toast.makeText(ctx, "无法打开阅读面板", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun compare() {
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        if (cover.incomplete > 0) {
            body.actions("重试未译的 ${cover.incomplete} 行" to {
                (cache as? com.hunter.screentranslator.util.ReadingCache)?.retryMissing = true
                finish()
            })
        }
        body.actions("只翻选区" to { select(false) }, "排除区域" to { select(true) }, "整屏" to { finish(null) })
        val mode = when (area?.exclude) {
            true -> "已排除选区"
            false -> "仅翻选区"
            null -> "整屏"
        }
        val saved = ReadingProfiles.area(pkg)
        val state = when {
            saved == null -> "本次阅读有效"
            saved == area -> "已记住区域"
            else -> "下次恢复已保存区域"
        }
        body.addView(label("$mode · $state · 框选时请包含完整文字", 12, muted))
        if (pkg != null && (area != null || saved != null)) {
            val remove = area == null || area == saved
            body.actions((if (remove) "忘记已存区域" else "记住区域") to {
                ReadingProfiles.saveArea(pkg, if (remove) null else area)
                compare()
            })
        }
        if (chooseProfile != null) {
            body.actions("方案 · ${pkg?.let(::appName) ?: "全局"}" to { profiles() },
                "局部重识别" to { select(false, true) })
            body.actions("停止屏幕捕获" to { close(); stop() })
        }
        else body.actions("翻译草稿" to {
            close()
            stop()
            com.hunter.screentranslator.service.ScreenReaderService.instance?.editDraft()
        }, "结束沉浸翻译" to { close(); stop() })
        if (rows.isEmpty() && cover.incomplete > 0) body.addView(label("未收到译文，请检查网络和翻译引擎后重试。", 14, muted))
        else if (rows.isEmpty()) body.addView(label("暂无译文，回到页面等翻译完成后再打开。", 14, muted))
        else body.addView(label("当前画面 · 点一句可纠错、复制、朗读或重译", 13, accent))
        for ((line, value) in rows) {
            val block = column()
            val original = label(line.original, 14, muted)
            val translated = label(cache[line.translationKey] ?: value, 17)
            translated.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            val tools = column()
            block.addView(original)
            block.addView(translated)
            block.addView(tools)
            tools.visibility = View.GONE
            block.setOnClickListener {
                tools.visibility = if (tools.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            tools.actions("复制原文" to { copy(line.original) }, "复制译文" to { copy(translated.text.toString()) })
            tools.actions("纠错" to {
                if (line.translationKey !in rechecking) correct(line, translated.text.toString())
                else Toast.makeText(ctx, "正在重译，请稍候", Toast.LENGTH_SHORT).show()
            }, "朗读译文" to {
                speaking = true
                Speaker.speak(ctx, translated.text.toString(), target)
            }, "重译本句" to {
                if (rechecking.add(line.translationKey)) scope.launch {
                    translated.alpha = 0.5f
                    try {
                        val result = withContext(Dispatchers.IO) {
                            TranslatorFactory.reading(line.role, pkg, useCache = false)
                                .translate(line.original, target, sourceLang = source).getOrThrow()
                        }.trim()
                        check(result.isNotEmpty())
                        translated.text = result
                        cache[line.translationKey] = result
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Toast.makeText(ctx, "重译失败，已保留当前译文", Toast.LENGTH_SHORT).show()
                    } finally {
                        rechecking.remove(line.translationKey)
                        translated.alpha = 1f
                    }
                }
            })
            body.addView(block)
            body.addView(View(ctx).apply { setBackgroundColor(0xff354359.toInt()) }, -1, dp(1))
        }
    }

    private fun dismissEditor() {
        val view = editor ?: return
        runCatching { ctx.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0) }
        runCatching { wm.removeViewImmediate(view) }
        editor = null
    }

    private fun correct(line: RegionCoverView.Line, current: String) {
        if (editing) return
        val key = MemoryKey(source, target, line.original.trim())
        val saved = TranslationMemory.find(key.original, source, target, pkg)
        val input = EditText(ctx).apply {
            setText(current)
            setTextColor(-1)
            setHintTextColor(muted)
            hint = "输入译文"
            textSize = 17f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = surface(0xff293748.toInt())
            minLines = 2
            maxLines = 5
            setSingleLine(false)
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSelection(text.length)
        }
        fun applyChange(remember: Boolean, appOnly: Boolean = false) {
            val value = input.text.toString().trim()
            if (value.isEmpty() || value.length > 2000 || (remember && key.original.length > 2000)) {
                input.error = "原文和译文需为 1 至 2000 个字符"
                return
            }
            if (remember) {
                TranslationMemory.save(key.copy(pkg = if (appOnly) pkg else null), value, null)
                // A new key will be generated for the saved translation on resume.
                rows.filter { it.first.original.trim() == key.original }.forEach { cache.remove(it.first.translationKey) }
            } else cache[line.translationKey] = value
            Toast.makeText(ctx, if (remember) "已记住译法" else "已应用到本次阅读", Toast.LENGTH_SHORT).show()
            finish()
        }
        val form = column().apply {
            background = surface(0xff172130.toInt(), 22)
            setPadding(dp(14), dp(10), dp(14), dp(14))
            addView(label("修改译文", 18, accent))
            addView(label(line.original, 14, muted).apply { maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(input)
            val tip = if (saved != null) "已有记忆。应用记忆优先于全局记忆。" else "记住后，相同原文和语言设置会复用这条译法。"
            addView(label("「仅本次」只影响当前阅读中的相同上下文。$tip", 13, muted))
            actions("取消" to { dismissEditor() }, "仅本次" to { applyChange(false) },
                "全局记住" to { applyChange(true) })
            if (pkg != null) actions("只为「${appName(pkg)}」记住" to { applyChange(true, true) })
        }
        val host = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.keyCode != android.view.KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
                if (event.action == android.view.KeyEvent.ACTION_UP) dismissEditor()
                return true
            }
        }.apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            addView(ScrollView(ctx).apply { addView(form) },
                FrameLayout.LayoutParams(minOf(dp(500), cover.width - dp(20)), -2, Gravity.CENTER))
        }
        val params = WindowManager.LayoutParams(-1, -1, type, WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT).apply {
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        try {
            editor = host
            wm.addView(host, params)
            input.requestFocus()
            input.post {
                if (editor === host) ctx.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, 0)
            }
        } catch (_: RuntimeException) {
            dismissEditor()
            Toast.makeText(ctx, "无法打开纠错窗口，已保留原译文", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copy(text: String) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("轻译", text))
        Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
    }

    private fun customize() {
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        val preview = label("", 16)
        fun update() {
            val ink = style.paper.ink ?: Paper.LIGHT.ink!!
            preview.background = surface(ink.start).apply { alpha = style.opacity * 255 / 100 }
            preview.setTextColor(ink.text)
            preview.textSize = 16f * style.scale / 100
            preview.setLineSpacing(0f, style.spacing / 100f)
            preview.setText(if (style.paired) R.string.reading_sample_pair else R.string.reading_sample)
        }
        update()
        body.addView(preview)
        body.actions("原位覆盖" to { style = style.copy(paired = false); update() },
            "上下对照" to { style = style.copy(paired = true); update() })
        body.addView(label("空间不足时仅显示译文，可在双语对照里看完整内容。", 12, muted))
        fun slider(title: String, range: IntRange, initial: Int, change: (Int) -> Unit) {
            val caption = label(ctx.getString(R.string.reading_percent, title, initial), 14)
            body.addView(caption)
            body.addView(SeekBar(ctx).apply {
                max = range.last - range.first
                progress = initial - range.first
                contentDescription = title
                minimumHeight = dp(44)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                    override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
                        val n = progress + range.first
                        caption.text = ctx.getString(R.string.reading_percent, title, n)
                        change(n)
                        update()
                    }
                })
            })
        }
        slider("字号", 75..150, style.scale) { style = style.copy(scale = it) }
        slider("行距", 90..150, style.spacing) { style = style.copy(spacing = it) }
        slider("底色不透明度", 40..100, style.opacity) { style = style.copy(opacity = it) }
        val palette = label(ctx.getString(R.string.reading_paper, style.paper.title), 14)
        body.addView(palette)
        Paper.entries.chunked(2).forEach { choices ->
            body.actions(*choices.map { paper ->
                paper.title to { style = style.copy(paper = paper); palette.text = ctx.getString(R.string.reading_paper, paper.title); update() }
            }.toTypedArray())
        }
        if (pkg != null) {
            body.actions((if (local) "仅此应用 · 点按改为全局" else "全局样式 · 点按仅为此应用设置") to {
                local = !local
                if (!local) style = ReadingStyle.load(null)
                customize()
            })
        }
        body.actions("恢复默认" to { style = ReadingStyle(); customize() }, "保存样式" to {
            val editor = Experience.store.edit()
            if (local && pkg != null) editor.putString("reader.style.$pkg", style.encode())
            else {
                if (pkg != null) editor.remove("reader.style.$pkg")
                editor.putString("reader.style", style.encode())
            }
            editor.apply()
            cover.readingStyle = style
            finish()
        })
    }

    private fun appName(id: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(id, 0)).toString()
    }.getOrDefault(id)

    private fun profiles() {
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        body.addView(label("选择本次 OCR 阅读方案", 18, accent))
        body.addView(label("从「应用规则」配置语言、引擎和术语。选择后同时载入样式与已保存区域，替换当前选区。切换应用不会自动切换方案，也不会启用应用过滤。", 14, muted))
        fun use(id: String?) {
            val status = ReadingProfiles.readiness(id)
            if (status is com.hunter.screentranslator.api.EngineReadiness.NotReady) {
                Toast.makeText(ctx, status.reason, Toast.LENGTH_LONG).show()
                return
            }
            close()
            cache.clear()
            chooseProfile?.invoke(id)
        }
        body.actions("全局设置" to { use(null) })
        for (id in ReadingProfiles.choices()) {
            val engine = ReadingProfiles.engineLabel(id)
            body.actions("${appName(id)} · $engine\n$id" to { use(id) })
        }
    }

    private fun select(exclude: Boolean, enhance: Boolean = false) {
        removeWindow()
        val display = captureDisplay?.invoke()
        lateinit var picker: RegionSelectView
        picker = RegionSelectView(ctx, { rect ->
            val origin = IntArray(2)
            picker.getLocationOnScreen(origin)
            rect.offset(origin[0], origin[1])
            val selection = if (captureDisplay == null) ReadingArea(rect.left, rect.top, rect.right, rect.bottom,
                cover.width, cover.height, exclude) else display?.takeIf { it == captureDisplay.invoke() }
                ?.selection(com.hunter.screentranslator.util.RegionText("", rect.left, rect.top, rect.right, rect.bottom), exclude)
            if (selection == null) {
                finish()
                return@RegionSelectView
            }
            if (enhance) rescan?.invoke(selection)
            finish(if (enhance) area else selection)
        }, { finish() })
        picker.readingTip = if (enhance) "框住漏识别的文字 · 放大重读一次" else if (exclude) "拖动排除区域 · 轻点取消" else "拖动选择阅读区域 · 轻点取消"
        picker.wmParams.type = type
        try {
            wm.addView(picker, picker.wmParams)
            window = picker
        } catch (_: RuntimeException) {
            finish()
        }
    }

    private fun removeWindow() {
        window?.let { runCatching { wm.removeViewImmediate(it) } }
        window = null
    }

    private fun finish(next: ReadingArea? = area) {
        (cache as? com.hunter.screentranslator.util.ReadingCache)?.returning = next == area
        close()
        resume(next)
    }

    fun close() {
        dismissEditor()
        scope.cancel()
        if (speaking) Speaker.stop()
        removeWindow()
    }
}
