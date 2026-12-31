package com.hunter.screentranslator.ui

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.addTextChangedListener
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.util.HistoryStore
import com.hunter.screentranslator.util.MemoryKey
import com.hunter.screentranslator.util.TranslationMemory

internal class MemoryDialogs(private val ctx: Context) {
    private val sources = linkedMapOf("auto" to "自动识别") + LANG_DISPLAY
    private val pad = (20 * ctx.resources.displayMetrics.density).toInt()

    fun remember(item: HistoryStore.Item) = edit(null, item.source, item.translated, item.targetLang)

    fun dialogue(original: String, translated: String, applied: (MemoryKey, String) -> Unit) =
        edit(null, original, translated, App.prefs.targetLang, applied)

    fun library() {
        val entries = TranslationMemory.entries()
        val search = EditText(ctx).apply {
            hint = if (entries.isEmpty()) "还没有记忆，可点新增" else "搜索原文或译文"
            setSingleLine()
        }
        val adapter = ArrayAdapter<String>(ctx, android.R.layout.simple_list_item_1)
        var shown = entries
        fun filter(q: String) {
            shown = entries.filter { (k, v) -> k.original.contains(q, true) || v.contains(q, true) }
            adapter.clear()
            adapter.addAll(shown.map { (k, v) ->
                "${sources[k.from]} → ${LANG_DISPLAY[k.to]} · ${k.pkg ?: "全局"}\n${k.original.take(60)}\n${v.take(60)}"
            })
        }
        filter("")
        search.addTextChangedListener { filter(it.toString().trim()) }
        MaterialAlertDialogBuilder(ctx).setTitle("翻译记忆库 · ${entries.size}")
            .setView(android.widget.FrameLayout(ctx).apply { setPadding(pad, 0, pad, 0); addView(search) })
            .setAdapter(adapter) { _, index ->
                val (k, v) = shown[index]
                edit(k, k.original, v, k.to)
            }
            .setPositiveButton("新增") { _, _ -> edit(null, "", "", App.prefs.targetLang) }
            .setNegativeButton("关闭", null).show()
    }

    private fun edit(old: MemoryKey?, original: String, translated: String, target: String,
                     applied: ((MemoryKey, String) -> Unit)? = null) {
        val form = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, 0)
        }
        fun language(options: Map<String, String>, code: String, label: String) = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item,
                options.values.map { "$label · $it" })
            setSelection(options.keys.indexOf(code).coerceAtLeast(0))
            form.addView(this, -1, pad * 5 / 2)
        }
        val from = language(sources, old?.from ?: App.prefs.sourceLang, "源语言")
        val to = language(LANG_DISPLAY, target, "目标语言")
        fun field(label: String, value: String) = EditText(ctx).apply {
            hint = label
            setText(value)
            minLines = 2
            maxLines = 5
            form.addView(this)
        }
        val src = field("原文", original)
        val dst = field("保存的译法", translated)
        val builder = MaterialAlertDialogBuilder(ctx).setTitle(old?.pkg?.let { "应用记忆 · $it" } ?: "记住译法")
            .setMessage("仅保存在本机。源语言设置、目标语言和原文完全相同时优先使用，自动识别单独匹配。清空历史不会删除记忆。")
            .setView(ScrollView(ctx).apply { addView(form) })
            .setPositiveButton("保存", null).setNegativeButton("取消", null)
        if (old != null) builder.setNeutralButton("删除") { _, _ ->
            MaterialAlertDialogBuilder(ctx).setTitle("删除这条记忆？")
                .setPositiveButton("删除") { _, _ -> TranslationMemory.remove(old); library() }
                .setNegativeButton("取消", null).show()
        }
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            for (input in listOf(src, dst)) {
                if (input.text.isBlank() || input.text.length > 2000) {
                    input.error = "请输入 1 至 2000 个字符"
                    return@setOnClickListener
                }
            }
            val key = MemoryKey(sources.keys.elementAt(from.selectedItemPosition),
                LANG_DISPLAY.keys.elementAt(to.selectedItemPosition), src.text.toString().trim(), old?.pkg)
            fun save() {
                val value = dst.text.toString().trim()
                TranslationMemory.save(key, value, old)
                applied?.invoke(key, value)
                dialog.dismiss()
                Toast.makeText(ctx, "已保存译法", Toast.LENGTH_SHORT).show()
            }
            if (key != old && TranslationMemory.find(key.original, key.from, key.to, key.pkg) != null) {
                MaterialAlertDialogBuilder(ctx).setTitle("替换已保存的译法？")
                    .setPositiveButton("替换") { _, _ -> save() }.setNegativeButton("取消", null).show()
            } else save()
        }
    }
}
