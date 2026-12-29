package com.hunter.screentranslator.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import com.google.android.material.tabs.TabLayout
import android.os.Bundle
import android.view.Gravity
import android.view.View
import com.hunter.screentranslator.api.LANG_DISPLAY
import android.widget.*
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ReadingBookActivity : BaseActivity() {
    private var source = App.prefs.sourceLang
    private var target = App.prefs.targetLang
    private var configuration = App.prefs.readerConfiguration()
    private var book: ReadingBook? = null
    private var page = 0
    private var job: Job? = null
    private val pageLock = Mutex()
    private var nextScan: Pair<Int, Deferred<List<OcrEngine.Line>?>>? = null
    private var comic = false
    private val cache = linkedMapOf<MemoryKey, String>()
    private val completed = linkedMapOf<Int, List<Pair<String, String>>>()
    private data class DocumentText(
        val lines: List<String>,
        val rows: List<OcrEngine.Line>,
        val values: List<String>,
        val contextEngine: TranslationEngine? = null
    )
    private val documentCache = LinkedHashMap<Int, DocumentText>(24, .75f, true)
    private val renderLock = Mutex()
    private lateinit var stage: FrameLayout
    private lateinit var tabs: TabLayout
    private lateinit var pageImage: PageImageView
    private var epub: EpubSheetView? = null
    private var webUnavailable = false
    private var original: Bitmap? = null
    private var translated: Bitmap? = null
    private var leaf: EpubLeaf? = null
    private var pictures = emptyMap<String, String>()
    private var originalHtml: String? = null
    private var translatedHtml: String? = null
    private var renderedComparison = false
    private var pageReady = false
    private var documentMode = 0
    private lateinit var retry: MaterialButton
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var changeFile: MaterialButton
    private lateinit var pageAction: MaterialButton
    private lateinit var nav: LinearLayout
    private lateinit var batch: MaterialButton
    private lateinit var counter: MaterialButton
    private lateinit var back: MaterialButton
    private lateinit var next: MaterialButton
    private val docs = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) open(uri)
    }
    private val photos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) {
            if (uris.size > 20) toast("一次最多选择 20 张图片")
            else if (comic) replace(ReadingBook.Comics(applicationContext, uris))
            else replace(ReadingBook.Images(applicationContext, uris))
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Int) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
        setPadding(dp(8), dp(6), dp(8), dp(6))
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private fun LinearLayout.action(title: String, click: () -> Unit): MaterialButton {
        val button = MaterialButton(this@ReadingBookActivity, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            strokeWidth = 0
            text = title
            minHeight = dp(48)
            textSize = 14f
            minWidth = 0
            setPadding(dp(4), dp(6), dp(4), dp(6))
            setOnClickListener { click() }
        }
        addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        return button
    }

    private val choices = intArrayOf(R.string.reader_docs, R.string.reader_images, R.string.reader_comics)
    private fun choose(index: Int) {
        when (index) {
            0 -> docs.launch(arrayOf("application/pdf", "application/epub+zip"))
            1 -> pick(false)
            2 -> pick(true)
        }
    }

    private fun showLibrary() {
        val icons = intArrayOf(R.drawable.v2_quick_book, R.drawable.v2_quick_image, R.drawable.v2_quick_comic)
        val hints = intArrayOf(R.string.reader_docs_hint, R.string.reader_images_hint, R.string.reader_comics_hint)
        val panel = column().apply {
            setBackgroundResource(R.drawable.bg_v2_sheet)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        fun heading(id: Int) = label(getString(id), 15).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary))
            setPadding(dp(12), dp(11), dp(12), dp(2))
        }
        panel.addView(heading(R.string.reader_library))
        choices.forEachIndexed { i, title ->
            if (i > 0) panel.addView(View(this).apply {
                setBackgroundResource(R.drawable.tool_divider)
            }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(70); marginEnd = dp(12) })
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                setBackgroundResource(R.drawable.tool_feedback)
                setPadding(dp(10), dp(14), dp(8), dp(14))
                setOnClickListener { choose(i) }
            }
            row.addView(ImageView(this).apply { setImageResource(icons[i]) })
            row.addView(column().apply {
                setPadding(dp(4), 0, 0, 0)
                addView(label(getString(title), 17).apply {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(dp(8), 0, dp(8), dp(3))
                })
                addView(label(getString(hints[i]), 14).apply {
                    setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    setPadding(dp(8), 0, dp(8), 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_chevron_right) })
            panel.addView(row)
        }
        content.addView(panel)
        content.addView(column().apply {
            setBackgroundResource(R.drawable.bg_v2_sheet)
            setPadding(dp(6), dp(6), dp(6), dp(8))
            addView(heading(R.string.reader_privacy_title))
            addView(label(getString(R.string.reader_privacy), 14).apply {
                setPadding(dp(12), dp(4), dp(12), dp(9))
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        comic = savedInstanceState?.getBoolean("comic") == true
        val gutter = resources.getDimensionPixelSize(R.dimen.home_gutter)
        val layout = column().apply { setPadding(gutter, dp(12), gutter, dp(8)) }
        changeFile = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            strokeWidth = 0
            setText(R.string.reader_change)
            visibility = View.GONE
            setOnClickListener {
                MaterialAlertDialogBuilder(this@ReadingBookActivity).setTitle(R.string.reader_pick)
                    .setItems(choices.map { getString(it) }.toTypedArray()) { _, i -> choose(i) }
                    .show()
            }
        }
        pageAction = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            strokeWidth = 0
            minWidth = 0
            setPadding(dp(8), 0, dp(8), 0)
            visibility = View.GONE
        }
        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(pageAction)
            addView(changeFile)
        }
        status = label("", 17).apply {
            text = languageHeading()
            gravity = Gravity.CENTER_VERTICAL
            val metrics = resources.configuration
            if (metrics.screenWidthDp >= 360 && metrics.screenHeightDp >= 540 && metrics.fontScale <= 1.2f) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.scene_book, 0)
                compoundDrawablePadding = dp(4)
            }
            setBackgroundResource(R.drawable.bg_live_feature)
            setPadding(dp(20), dp(10), dp(12), dp(10))
            setTextColor(android.graphics.Color.WHITE)
        }
        layout.addView(status)
        content = column()
        scroll = ScrollView(this).apply { addView(content) }
        tabs = TabLayout(this).apply {
            setBackgroundResource(R.drawable.bg_v2_sheet)
            visibility = View.GONE
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabSelected(tab: TabLayout.Tab) {
                    documentMode = tab.position
                    if (!pageReady) return
                    displayDocument()
                    update()
                    if (documentMode != 0 && (page !in documentCache || needsVisual()) && job?.isActive != true) {
                        loadDocument(page, reuse = true)
                    }
                }
            })
        }
        layout.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        pageImage = PageImageView(this).apply {
            visibility = View.GONE
            onLinePressed = { index ->
                if (pageReady && translated != null && (documentMode == 1 ||
                    documentMode == 2 && book is ReadingBook.Comics)) {
                    documentCache[page]?.values?.getOrNull(index)?.let { copyTranslation(it) }
                }
            }
        }
        stage = FrameLayout(this).apply {
            addView(scroll, -1, -1)
            addView(pageImage, -1, -1)
        }
        layout.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        showLibrary()
        nav = column().apply { setBackgroundResource(R.drawable.bg_v2_sheet) }
        nav.addView(LinearLayout(this).apply {
            back = action("上一页") { load(page - 1) }
            counter = action("页码") { jump() }
            next = action("下一页") { load(page + 1) }
        })
        nav.addView(LinearLayout(this).apply {
            retry = action(getString(R.string.reader_retry)) {
                if (book is ReadingBook.Comics && documentMode == 0 && pageReady) {
                    tabs.getTabAt(1)?.select()
                } else {
                    completed.remove(page)
                    documentCache.remove(page)
                    load(page)
                }
            }
            batch = action("翻译全部") {
                if (job?.isActive == true) {
                    stopTranslation()
                } else confirmBatch()
            }
        })
        nav.visibility = View.GONE
        layout.addView(nav, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        setContentView(withTopAppBar(getString(R.string.reader_title), layout, actions, showBackground = true))
        EdgeToEdge.install(this)
    }

    private fun languageHeading(): CharSequence {
        val languages = getString(R.string.reader_languages,
            LANG_DISPLAY[source] ?: getString(R.string.main_tv_src_lang), LANG_DISPLAY[target] ?: target)
        val direction = getString(R.string.reader_direction)
        return android.text.SpannableString("$direction\n$languages").apply {
            setSpan(android.text.style.RelativeSizeSpan(.77f), 0, direction.length, 0)
            setSpan(android.text.style.ForegroundColorSpan(themeColor(R.attr.heroAccent)), 0, direction.length, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), direction.length + 1, length, 0)
        }
    }

    override fun onResume() {
        super.onResume()
        val latest = App.prefs.readerConfiguration()
        if (latest == configuration) return
        configuration = latest
        source = App.prefs.sourceLang
        target = App.prefs.targetLang
        if (book == null) {
            if (job == null) status.text = languageHeading()
            return
        }
        // Do not send a page to a newly selected engine without another translation action.
        if (nav.visibility == View.VISIBLE) {
            job?.cancel()
            job = null
        }
        cancelNextScan()
        cache.clear()
        completed.clear()
        documentCache.clear()
        translated = null
        translatedHtml = null
        renderedComparison = false
        content.removeAllViews()
        if (book is ReadingBook.Sheets) {
            tabs.getTabAt(0)?.select()
            if (pageReady) displayDocument()
        }
        if (nav.visibility == View.VISIBLE) {
            status.setText(R.string.reader_translation_changed)
            update()
        }
    }

    private fun pick(manga: Boolean) {
        comic = manga
        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("comic", comic)
        super.onSaveInstanceState(outState)
    }

    private fun open(uri: Uri) {
        job?.cancel()
        cancelNextScan()
        pageAction.visibility = View.GONE
        status.text = "正在读取文档…"
        nav.visibility = View.GONE
        tabs.visibility = View.GONE
        job = lifecycleScope.launch {
            var opened: ReadingBook? = null
            try {
                withContext(Dispatchers.IO) { opened = ReadingBook.open(applicationContext, uri) }
                val ready = requireNotNull(opened)
                job = null
                opened = null
                replace(ready)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status.setText(R.string.reader_cannot_open)
                if (book != null) {
                    nav.visibility = View.VISIBLE
                    if (book is ReadingBook.Sheets) tabs.visibility = View.VISIBLE
                    update()
                }
            } finally {
                opened?.close()
                if (job == coroutineContext[Job]) {
                    job = null
                    update()
                }
            }
        }
    }

    private fun replace(value: ReadingBook) {
        job?.cancel()
        cancelNextScan()
        clearPage()
        documentCache.clear()
        cache.clear()
        book?.close()
        book = value
        configureReader(value)
        load(0)
    }

    private fun configureReader(value: ReadingBook) {
        if (value is ReadingBook.Sheets) {
            documentMode = 0
            tabs.removeAllTabs()
            val names = if (value is ReadingBook.Comics) listOf(R.string.reader_comic_original,
                R.string.reader_comic_translated, R.string.reader_parallel, R.string.reader_comic_dialogue)
                else listOf(R.string.reader_original, R.string.reader_translated, R.string.reader_parallel)
            for (name in names) tabs.addTab(tabs.newTab().setText(name))
            tabs.visibility = View.VISIBLE
        } else {
            tabs.visibility = View.GONE
            scroll.visibility = View.VISIBLE
        }
        changeFile.visibility = View.VISIBLE
        status.maxLines = if (value is ReadingBook.Sheets) 1 else Int.MAX_VALUE
        status.ellipsize = android.text.TextUtils.TruncateAt.END
        status.setCompoundDrawablesRelative(null, null, null, null)
        status.textSize = 14f
        status.setPadding(dp(16), dp(10), dp(16), dp(10))
        content.setBackgroundResource(R.drawable.bg_v2_sheet)
        content.setPadding(dp(9), dp(8), dp(9), dp(8))
        cache.clear()
        completed.clear()
        nav.visibility = View.VISIBLE
    }

    private fun needsVisual() = (documentMode == 1 || documentMode == 2 && book is ReadingBook.Comics) &&
        translated == null && translatedHtml == null && !documentCache[page]?.lines.isNullOrEmpty()

    private fun update() {
        val current = book ?: return
        back.isEnabled = page > 0
        next.isEnabled = page + 1 < current.size
        counter.text = getString(R.string.reader_position, page + 1, current.size)
        val active = job?.isActive == true
        val images = current is ReadingBook.Images
        val canCopy = if (images) page in completed else pageReady && !documentCache[page]?.values.isNullOrEmpty()
        val comics = current is ReadingBook.Comics
        retry.visibility = if (images || comics) View.VISIBLE else View.GONE
        retry.isEnabled = !active
        retry.setText(when {
            !comics || documentMode != 0 || !pageReady -> R.string.reader_retry
            canCopy -> R.string.reader_show_comic
            else -> R.string.reader_translate_comic
        })
        batch.isEnabled = !comics || pageReady
        batch.visibility = retry.visibility
        batch.setText(if (active) R.string.reader_stop else R.string.reader_all)

        // Changing tabs or completing a translation must not resize a zoomed PDF.
        fun action(title: Int, run: () -> Unit) {
            pageAction.setText(title)
            pageAction.setOnClickListener { run() }
            pageAction.visibility = View.VISIBLE
        }
        val emptyPdf = current is ReadingBook.Pdf && documentCache[page]?.lines?.isEmpty() == true
        when {
            current is ReadingBook.Document && active && pageReady && (page !in documentCache || needsVisual()) ->
                action(R.string.reader_stop, ::stopTranslation)
            current is ReadingBook.Document && !active &&
                (!pageReady || documentMode != 0 && (page !in documentCache || emptyPdf || needsVisual())) ->
                action(R.string.reader_retry) {
                    if (emptyPdf) documentCache.remove(page)
                    loadDocument(page, reuse = pageReady)
                }
            canCopy -> action(R.string.reader_copy, ::copyPage)
            else -> pageAction.visibility = View.GONE
        }
    }

    private fun stopTranslation() {
        job?.cancel()
        cancelNextScan()
        status.setText(R.string.reader_stopped)
        update()
    }

    private fun copyPage() {
        val text = if (book is ReadingBook.Images) {
            completed[page]?.joinToString("\n") { it.second } ?: return
        } else {
            if (!pageReady) return
            val values = documentCache[page]?.values ?: return
            leaf?.plainText(values) ?: values.joinToString("\n")
        }
        copyTranslation(text)
    }

    private fun copyTranslation(text: String) {
        if (text.isBlank()) return
        try {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(getString(R.string.reader_translated), text))
            // Newer Android versions already show the system copy confirmation.
            if (android.os.Build.VERSION.SDK_INT < 33) toast(getString(R.string.ui_copied))
        } catch (_: RuntimeException) {
            toast(getString(R.string.reader_copy_failed))
        }
    }

    private fun load(index: Int, all: Boolean = false) {
        val current = book ?: return
        if (index !in 0 until current.size) return
        if (current is ReadingBook.Comics && all) return translateComics(current)
        if (current is ReadingBook.Sheets) return loadDocument(index)
        if (current !is ReadingBook.Images) return
        job?.cancel()
        page = index
        if (!all) content.removeAllViews()
        job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            var failures = 0
            val work = if (all) (0 until current.size).toList() else listOf(index)
            try {
                for (i in work) {
                    ensureActive()
                    if (i !in completed) {
                        status.text = getString(R.string.reader_working, i + 1, current.size)
                        try {
                            val lines = pageLock.withLock {
                                withContext(Dispatchers.IO) { current.page(i, source) }
                            }
                            require(lines.isNotEmpty())
                            val slots = if (i == index) render(lines) else emptyList()
                            val translator = TranslatorFactory.current()
                            val translated = mutableListOf<String>()
                            for (group in PageText.pages(lines)) {
                                val offset = translated.size
                                translated += PageText.translate(group, translator, source, target, cache) { row, value ->
                                    if (i == index && value != group[row]) {
                                        slots[offset + row].apply {
                                            text = value
                                            visibility = View.VISIBLE
                                        }
                                    }
                                }
                            }
                            ensureActive()
                            if (completed.size >= 20) completed.remove(completed.keys.first())
                            completed[i] = lines.zip(translated)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failures++
                        }
                    } else if (i == index && !all) {
                        val pairs = completed.getValue(i)
                        render(pairs.map { it.first }, pairs.map { it.second })
                    }
                }
                status.text = when {
                    all -> "完成 ${completed.size}/${current.size} 张 · 失败 $failures 张，可翻页重试"
                    index !in completed -> "未识别到可翻译的文字或翻译失败，请检查源语言与引擎"
                    else -> "原文与译文 · 长按可选择文字，点页码可跳转"
                }
            } finally {
                if (job == coroutineContext[Job]) {
                    job = null
                    update()
                }
            }
        }
        job?.start()
        update()
    }

    private fun clearPage() {
        pageReady = false
        pageImage.visibility = View.GONE
        pageImage.show(null)
        epub?.apply { visibility = View.GONE; resetPage() }
        scroll.visibility = View.GONE
        content.removeAllViews()
        renderedComparison = false
        original = null
        translated = null
        originalHtml = null
        translatedHtml = null
        leaf = null
        pictures = emptyMap()
    }

    private fun displayDocument() {
        val cached = documentCache[page]
        val comics = book is ReadingBook.Comics
        val split = comics && documentMode == 2 && translated != null
        val compare = documentMode == (if (comics) 3 else 2) && !cached?.lines.isNullOrEmpty()
        val useTranslation = split || documentMode == 1 && (translated != null || translatedHtml != null)
        pageImage.visibility = if (!compare && original != null) View.VISIBLE else View.GONE
        epub?.visibility = View.GONE
        scroll.visibility = if (compare) View.VISIBLE else View.GONE
        when {
            compare -> {
                if (!renderedComparison) {
                    render(cached.lines, cached.values)
                    renderedComparison = true
                }
            }
            original != null -> {
                pageImage.show(if (useTranslation) translated ?: original else original,
                    if (useTranslation) cached?.rows.orEmpty() else emptyList(), if (split) original else null)
                pageImage.contentDescription = getString(when {
                    split -> R.string.reader_comic_divider
                    comics && useTranslation -> R.string.reader_comic_translated
                    comics -> R.string.reader_comic_original
                    useTranslation -> R.string.reader_translated
                    else -> R.string.reader_original
                })
            }
            originalHtml != null -> {
                if (epub == null && !webUnavailable) {
                    try {
                        epub = EpubSheetView(this).also { stage.addView(it, -1, -1) }
                    } catch (_: RuntimeException) {
                        webUnavailable = true
                    }
                }
                val view = epub
                if (view == null) {
                    // Some devices ship with the WebView provider disabled.
                    val words = if (useTranslation) cached?.values else leaf?.lines
                    scroll.visibility = View.VISIBLE
                    content.removeAllViews()
                    renderedComparison = false
                    content.addView(label(words.orEmpty().joinToString("\n"), 17).apply { setTextIsSelectable(true) })
                } else {
                    view.visibility = View.VISIBLE
                    view.show(if (useTranslation) 1 else 0, requireNotNull(if (useTranslation) translatedHtml else originalHtml))
                }
            }
        }
        status.setText(when {
            cached != null && cached.lines.isEmpty() -> R.string.reader_no_words
            compare -> R.string.reader_select_text
            webUnavailable && leaf != null -> R.string.reader_plain
            split -> R.string.reader_comic_compare
            comics && useTranslation -> R.string.reader_comic_copy
            comics && documentMode == 0 -> R.string.reader_comic_help
            useTranslation && original != null -> R.string.reader_pdf_help
            useTranslation -> R.string.reader_translated_help
            documentMode != 0 && job?.isActive == true -> R.string.reader_rendering
            else -> R.string.reader_original_help
        })
    }

    private fun loadDocument(index: Int, reuse: Boolean = false) {
        val current = book as? ReadingBook.Sheets ?: return
        job?.cancel()
        if (nextScan?.first != index) cancelNextScan()
        page = index
        if (!reuse) clearPage()
        job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!pageReady) {
                    status.setText(R.string.reader_rendering)
                    pageLock.withLock {
                        when (current) {
                            is ReadingBook.Comics -> original = withContext(Dispatchers.IO) { current.render(index) }
                            is ReadingBook.Pdf -> original = withContext(Dispatchers.IO) { current.render(index) }
                            is ReadingBook.Text -> {
                                val item = current.leaves[index]
                                leaf = item
                                val assets = withContext(Dispatchers.IO) { current.pictures(item) }
                                pictures = assets
                                originalHtml = withContext(Dispatchers.Default) { item.html(item.lines, assets) }
                            }
                        }
                    }
                    pageReady = true
                    displayDocument()
                    update()
                }
                val bitmap = original
                var data = documentCache[index]
                if (documentMode == 0) return@launch
                if (data == null) {
                    status.text = getString(R.string.reader_working, index + 1, current.size)
                    val rows = if (bitmap == null) emptyList() else recognizePage(current, bitmap)
                    if (current is ReadingBook.Comics) prepareNextScan(current, index)
                    data = translateRows(rows, leaf?.lines, current is ReadingBook.Comics, index)
                    // A page turn can cancel image rendering after the engine has already
                    // returned. Save the text first so returning doesn't repeat a paid call.
                    ensureActive()
                    documentCache[index] = data
                    if (current is ReadingBook.Document) {
                        trimDocumentPages(documentCache, index, 20, 2_000_000L) {
                            it.rows.size * 160L + (it.lines.sumOf(String::length) + it.values.sumOf(String::length)) * 2L
                        }
                    }
                }
                ensureActive()
                // Keep text and geometry across page turns, but rasterize only the current page.
                val item = leaf
                val visual = documentMode == 1 || documentMode == 2 && current is ReadingBook.Comics
                if (visual && bitmap != null && data.rows.isNotEmpty()) {
                    translated = renderLock.withLock {
                        withContext(Dispatchers.Default) {
                            translatedPage(bitmap, data.rows, data.values, current is ReadingBook.Comics)
                        }
                    }
                } else if (visual && item != null) {
                    val assets = pictures
                    translatedHtml = withContext(Dispatchers.Default) { item.html(data.values, assets) }
                }
                ensureActive()
                displayDocument()
                if (current is ReadingBook.Comics) prepareNextScan(current, index)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status.setText(if (pageReady) R.string.reader_translation_failed else R.string.reader_page_failed)
            } finally {
                if (job == coroutineContext[Job]) {
                    job = null
                    update()
                }
            }
        }
        job?.start()
        update()
    }

    private fun cancelNextScan() {
        nextScan?.second?.cancel()
        nextScan = null
    }

    // Overlap only local work with the visible page's network call. Retain no off-screen
    // bitmap and never send an unread page to a translation service without a batch request.
    private fun prepareNextScan(current: ReadingBook.Comics, index: Int) {
        val next = index + 1
        if (documentMode == 0 || next >= current.size || next in documentCache || nextScan?.first == next) return
        cancelNextScan()
        nextScan = next to lifecycleScope.async {
            try {
                scanOffscreen(current, next)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // The normal page load can retry a transient decode failure.
            }
        }
    }

    private suspend fun scanOffscreen(current: ReadingBook.Comics, index: Int) = pageLock.withLock {
        withContext(Dispatchers.IO) {
            val bitmap = current.render(index)
            try {
                ensureActive()
                current.bubbles(bitmap, source)
            } finally {
                bitmap.recycle()
            }
        }
    }

    private suspend fun recognizePage(current: ReadingBook.Sheets, bitmap: Bitmap): List<OcrEngine.Line> {
        val scan = nextScan?.takeIf { it.first == page }
        if (current is ReadingBook.Comics && scan != null) {
            val rows = scan.second.await()
            if (nextScan === scan) nextScan = null
            if (rows != null) return rows
        }
        return pageLock.withLock {
            withContext(Dispatchers.Default) {
                if (current is ReadingBook.Comics) current.bubbles(bitmap, source)
                else OcrEngine.recognizePdf(bitmap, source)
            }
        }
    }

    private suspend fun translateRows(
        rows: List<OcrEngine.Line>, prose: List<String>?, comics: Boolean, index: Int
    ): DocumentText {
        val lines = prose ?: rows.map { it.text }
        val from = if (comics) ComicProof.pageSource(lines, source, target) else source
        if (comics && Experience.contextual) {
            val engine = TranslationEngine.fromKey(App.prefs.engine)
            // Only prompt-based translators can use earlier turns. The web translator
            // receives current-page text only, in reading order.
            if (engine.supportsDialogueHistory || engine == TranslationEngine.BING_WEB) {
                val history = if (!engine.supportsDialogueHistory) emptyList() else {
                    ComicDialogue.history((1..2).map { back ->
                        val previous = documentCache[index - back]?.takeIf { it.contextEngine == engine }
                        previous?.lines?.zip(previous.values).orEmpty()
                    })
                }
                val translator = TranslatorFactory.comic(history, page = true)
                val values = PageText.comicPage(lines, translator, from, target, engine == TranslationEngine.BING_WEB)
                return DocumentText(lines, rows, values, engine)
            }
        }
        val translator = if (comics) TranslatorFactory.comic() else TranslatorFactory.current()
        val values = mutableListOf<String>()
        for (group in PageText.pages(lines)) {
            currentCoroutineContext().ensureActive()
            values += PageText.translate(group, translator, from, target, cache, batch = !comics, comic = comics)
        }
        return DocumentText(lines, rows, values)
    }

    /** A batch retains only the bubbles and translations. Rasterize off-screen pages on demand. */
    private fun translateComics(current: ReadingBook.Comics) {
        val visible = original ?: return
        val index = page
        job?.cancel()
        cancelNextScan()
        job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            var failures = 0
            try {
                val work = listOf(index) + (0 until current.size).filter { it != index }
                for (i in work) {
                    ensureActive()
                    if (i in documentCache) continue
                    status.text = getString(R.string.reader_working, i + 1, current.size)
                    try {
                        val rows = if (i == index) recognizePage(current, visible) else scanOffscreen(current, i)
                        val data = translateRows(rows, null, comics = true, index = i)
                        ensureActive()
                        if (i == index && rows.isNotEmpty() && documentMode in 1..2) {
                            translated = renderLock.withLock {
                                withContext(Dispatchers.Default) {
                                    translatedPage(visible, rows, data.values, comics = true)
                                }
                            }
                        }
                        documentCache[i] = data
                        if (i == index) {
                            displayDocument()
                            update()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failures++
                    }
                }
                status.text = getString(R.string.reader_comic_done, documentCache.size, current.size, failures)
            } finally {
                if (job == coroutineContext[Job]) {
                    job = null
                    update()
                }
            }
        }
        job?.start()
        update()
    }

    private fun render(lines: List<String>, values: List<String> = emptyList()): List<TextView> {
        content.removeAllViews()
        scroll.scrollTo(0, 0)
        return lines.mapIndexed { i, original ->
            content.addView(label(original, 15).apply {
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                setTextIsSelectable(true)
            })
            val value = values.getOrNull(i)
            val slot = label(value.orEmpty(), 18).apply {
                setTextIsSelectable(true)
                if (value == null || value == original) visibility = View.GONE
            }
            content.addView(slot)
            content.addView(View(this).apply {
                setBackgroundColor(themeColor(com.google.android.material.R.attr.colorOutlineVariant))
            }, -1, dp(1))
            slot
        }
    }

    private fun confirmBatch() {
        val count = (book?.size ?: return) - if (book is ReadingBook.Comics) documentCache.size else completed.size
        if (count == 0) return toast("所有图片已翻译")
        MaterialAlertDialogBuilder(this).setTitle("翻译剩余 $count 张图片？")
            .setMessage("按选择顺序逐张处理。云端引擎会收到文字，可能产生费用。翻页或点停止可中断，结果仅保留在本次阅读。")
            .setPositiveButton("开始") { _, _ -> load(page, true) }.setNegativeButton("取消", null).show()
    }

    private fun jump() {
        val total = book?.size ?: return
        val input = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; hint = "1 – $total" }
        MaterialAlertDialogBuilder(this).setTitle("跳转到页码").setView(input)
            .setPositiveButton("跳转") { _, _ ->
                val n = input.text.toString().toIntOrNull()
                if (n != null && n in 1..total) load(n - 1) else toast("页码超出范围")
            }.setNegativeButton("取消", null).show()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (nextScan?.first != page) cancelNextScan()
            cache.clear()
            if (book is ReadingBook.Document) documentCache.keys.retainAll(setOf(page))
        }
    }

    override fun onDestroy() {
        job?.cancel()
        cancelNextScan()
        if (::pageImage.isInitialized) clearPage()
        epub?.let { stage.removeView(it); it.destroy() }
        book?.close()
        super.onDestroy()
    }
}
