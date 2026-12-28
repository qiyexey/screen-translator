package com.hunter.screentranslator.ui

import android.os.Bundle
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityGlossaryBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }

        b.etGlossary.setText(App.prefs.glossaryRaw)
        refreshCount()
        b.etGlossary.doAfterTextChanged { refreshCount() }

        b.btnSuggest.setOnClickListener { suggest() }
        b.btnSave.setOnClickListener {
            val raw = b.etGlossary.text?.toString().orEmpty()
            App.prefs.glossaryRaw = raw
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
                    val saved = TranslationMemory.entries().filter { it.first.to == target }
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
