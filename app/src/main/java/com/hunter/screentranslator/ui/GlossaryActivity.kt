package com.hunter.screentranslator.ui

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import com.hunter.screentranslator.util.TermLibrary
import com.hunter.screentranslator.util.TermFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.util.DialogueTerms
import com.hunter.screentranslator.util.HistoryStore
import com.hunter.screentranslator.util.TranslationMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.widget.doAfterTextChanged
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.databinding.ActivityGlossaryBinding
import com.hunter.screentranslator.util.EdgeToEdge
import com.hunter.screentranslator.util.Glossary

/**
 * v1.29.0：自定义术语表。一整块纯文本，格式与匹配规则见 [Glossary]。
 * 边输入边显示"已识别 n 条"，格式写错（比如漏了等号）当场就能看出来。
 */
class GlossaryActivity : BaseActivity() {

    private lateinit var b: ActivityGlossaryBinding

    private val library by lazy {
        intent.getStringExtra("appTerms")?.let(TermLibrary::app)
            ?: intent.getStringExtra("topic")?.takeIf { it in TermLibrary.topics }.orEmpty()
    }
    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = java.io.ByteArrayOutputStream()
                    requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(bytes.size() + count <= TermFile.MAX_BYTES)
                            bytes.write(buffer, 0, count)
                        }
                    }
                    TermFile.read(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
                }.getOrNull()
            }
            if (rows == null) {
                toast("请选择 512 KB 以内的 UTF-8 CSV 或 JSON，使用 source 和 target 两列")
                return@launch
            }
            val raw = b.etGlossary.text.toString()
            val merged = runCatching { TermFile.append(raw, rows) }.getOrNull()
            if (merged == null) {
                toast("合并后超过 500 条或格式不兼容，未改动词库")
                return@launch
            }
            val added = Glossary.parse(merged).size - Glossary.parse(raw).size
            MaterialAlertDialogBuilder(this@GlossaryActivity).setTitle("合并到当前词库")
                .setMessage("新增 $added 条，跳过 ${rows.size - added} 条重复项。原有译法优先，点保存后生效。")
                .setPositiveButton("合并") { _, _ -> b.etGlossary.setText(merged) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun exportLauncher(json: Boolean) = registerForActivityResult(
        ActivityResultContracts.CreateDocument(if (json) "application/json" else "text/csv")
    ) { uri ->
        if (uri != null) lifecycleScope.launch {
            val raw = b.etGlossary.text.toString()
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val data = TermFile.export(Glossary.parse(raw), json)
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(data) }
                }.isSuccess
            }
            toast(if (ok) "词库已导出" else "无法写入文件")
        }
    }
    private val csv = exportLauncher(false)
    private val json = exportLauncher(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityGlossaryBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }

        b.topAppBar.title = (TermLibrary.topics[library] ?: intent.getStringExtra("appLabel").orEmpty()) + "术语库"
        b.topAppBar.subtitle = "同词优先用专属译法 · 原译相同可保留原文"
        if (library.isEmpty()) {
            b.topAppBar.menu.add("分库").apply {
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener {
                    val topics = TermLibrary.topics.keys.drop(1)
                    val labels = topics.map { TermLibrary.topics[it] } + "应用专属词库"
                    MaterialAlertDialogBuilder(this@GlossaryActivity).setTitle("管理专属词库")
                        .setItems(labels.toTypedArray()) { _, index ->
                            startActivity(if (index == topics.size)
                                android.content.Intent(this@GlossaryActivity, AppFilterActivity::class.java).putExtra("rules", true)
                            else android.content.Intent(this@GlossaryActivity, GlossaryActivity::class.java)
                                .putExtra("topic", topics[index]))
                        }.show()
                    true
                }
            }
        }
        b.topAppBar.menu.add("导入 CSV / JSON").setOnMenuItemClickListener {
            openFile.launch(arrayOf("*/*"))
            true
        }
        b.topAppBar.menu.add("导出 CSV").setOnMenuItemClickListener {
            csv.launch("qingyi-terms.csv")
            true
        }
        b.topAppBar.menu.add("导出 JSON").setOnMenuItemClickListener {
            json.launch("qingyi-terms.json")
            true
        }
        b.etGlossary.setText(TermLibrary.raw(library))
        refreshCount()
        b.etGlossary.doAfterTextChanged { refreshCount() }

        b.btnSuggest.setOnClickListener { suggest() }
        b.btnSave.setOnClickListener {
            val raw = b.etGlossary.text?.toString().orEmpty()
            TermLibrary.save(library, raw)
            toast(getString(R.string.glossary_saved, Glossary.parse(raw).size))
            finish()
        }
    }

    private fun suggest() {
        val target = App.prefs.targetLang
        val raw = b.etGlossary.text.toString()
        b.btnSuggest.isEnabled = false
        lifecycleScope.launch {
            val options = try {
                withContext(Dispatchers.Default) {
                    val recent = HistoryStore.all().filter { it.targetLang == target }.take(500)
                        .map { it.source to it.translated }
                    val saved = TranslationMemory.entries().filter { it.first.to == target &&
                        (it.first.pkg == null || TermLibrary.app(it.first.pkg) == library) }
                        .map { it.first.original to it.second }
                    DialogueTerms.suggestions((saved + recent).distinct(), Glossary.parse(raw))
                }
            } finally {
                b.btnSuggest.isEnabled = true
            }
            if (isFinishing || isDestroyed) return@launch
            if (options.isEmpty()) {
                toast("未发现新术语。可先记住带角色名、技能名或地名标记的对白。")
                return@launch
            }
            val selected = BooleanArray(options.size)
            val labels = options.map { "${it.entry.source} → ${it.entry.target}  ·  ${it.count} 次" }
            val language = com.hunter.screentranslator.api.LANG_DISPLAY[target] ?: target
            MaterialAlertDialogBuilder(this@GlossaryActivity)
                .setTitle("候选术语 · $language")
                .setMultiChoiceItems(labels.toTypedArray(), selected) { _, index, checked -> selected[index] = checked }
                .setNegativeButton("取消", null)
                .setPositiveButton("加入草稿") { _, _ ->
                    val current = b.etGlossary.text.toString().trimEnd()
                    val known = Glossary.parse(current).mapTo(hashSetOf()) { it.source.lowercase() }
                    val additions = options.filterIndexed { i, option ->
                        selected[i] && option.entry.source.lowercase() !in known
                    }.map { "${it.entry.source} = ${it.entry.target}" }
                    if (additions.isEmpty()) return@setPositiveButton
                    val updated = (listOf(current) + additions).joinToString("\n").trimStart('\n')
                    if (Glossary.parse(updated).size != known.size + additions.size) {
                        toast("术语表已满，请精简后重试")
                        return@setPositiveButton
                    }
                    b.etGlossary.setText(updated)
                    b.etGlossary.setSelection(updated.length)
                    toast("已加入草稿，检查后点保存，术语将对所有应用生效")
                }.show()
        }
    }

    private fun refreshCount() {
        val n = Glossary.parse(b.etGlossary.text?.toString().orEmpty()).size
        b.tvCount.text = getString(R.string.glossary_count, n)
    }
}
