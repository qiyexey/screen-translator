package com.hunter.screentranslator.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.databinding.ActivityHistoryBinding
import com.hunter.screentranslator.databinding.ItemHistoryBinding
import com.hunter.screentranslator.util.EdgeToEdge
import com.hunter.screentranslator.util.HistoryStore
import com.hunter.screentranslator.util.Speaker

class HistoryActivity : BaseActivity() {

    private lateinit var b: ActivityHistoryBinding
    private val history = HistoryAdapter()

    private class Row(val binding: ItemHistoryBinding) : RecyclerView.ViewHolder(binding.root)

    private inner class HistoryAdapter : ListAdapter<HistoryStore.Item, Row>(
        object : DiffUtil.ItemCallback<HistoryStore.Item>() {
            override fun areItemsTheSame(oldItem: HistoryStore.Item, newItem: HistoryStore.Item) =
                oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: HistoryStore.Item, newItem: HistoryStore.Item) =
                oldItem == newItem
        }
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Row(ItemHistoryBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: Row, position: Int) =
            bindItem(holder.binding, getItem(position))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)

        b.topAppBar.setNavigationOnClickListener { finish() }
        b.topAppBar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_memory -> { MemoryDialogs(this).library(); true }
                R.id.action_export -> { exportHistory(); true }
                R.id.action_clear -> { confirmClear(); true }
                else -> false
            }
        }
        b.listBox.adapter = history
        b.etSearch.addTextChangedListener { refresh(resetPosition = true) }
        b.chipFavorites.setOnCheckedChangeListener { _, _ -> refresh(resetPosition = true) }

        refresh()
    }

    private fun refresh(resetPosition: Boolean = false) {
        val keyword = b.etSearch.text?.toString().orEmpty()
        val onlyFavorites = b.chipFavorites.isChecked
        val items = if (onlyFavorites) {
            HistoryStore.favorites().filter { matches(it, keyword) }
        } else {
            HistoryStore.search(keyword)
        }

        history.submitList(items) {
            if (resetPosition && items.isNotEmpty()) b.listBox.scrollToPosition(0)
        }
        val empty = items.isEmpty()
        b.tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        b.listBox.visibility = if (empty) View.GONE else View.VISIBLE
        b.tvCount.visibility = if (empty) View.GONE else View.VISIBLE
        if (empty) {
            b.tvEmpty.text = when {
                keyword.isNotBlank() -> getString(R.string.history_empty_search, keyword)
                onlyFavorites -> getString(R.string.history_empty_favorites)
                else -> getString(R.string.history_empty_all)
            }
            return
        }
        b.tvCount.text = if (onlyFavorites || keyword.isNotBlank()) getString(R.string.history_count, items.size)
        else {
            val saved = items.count { it.favorite }
            getString(R.string.history_capacity, items.size - saved, saved)
        }
    }

    private fun bindItem(v: ItemHistoryBinding, item: HistoryStore.Item) {
        v.tvMeta.text = getString(R.string.history_meta, item.timeText(), item.mode)
        bindStar(v, item.favorite)
        v.btnStar.setOnClickListener {
            HistoryStore.toggleFavorite(item.id)
            refresh()
        }

        v.tvSource.visibility = if (item.source.isBlank()) View.GONE else View.VISIBLE
        v.tvSource.text = item.source
        v.tvTranslated.text = item.translated
        v.btnRemember.visibility = if (item.source.isBlank()) View.GONE else View.VISIBLE
        v.btnRemember.setOnClickListener { MemoryDialogs(this).remember(item) }

        v.btnCopy.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("译文", item.translated))
            toast(getString(R.string.history_t01))
        }
        v.btnSpeakTrans.setOnClickListener {
            // v1.9.3：历史条目各自记录了自己的目标语言（item.targetLang），
            // 与"当前"目标语言可能不同，所以这里显式指定，不跟随全局设置。
            Speaker.speak(this, item.translated, item.targetLang)
        }
        // 只有存了原文的条目才提供朗读原文
        v.btnSpeakSource.visibility = if (item.source.isBlank()) View.GONE else View.VISIBLE
        v.btnSpeakSource.setOnClickListener {
            // 原文语言若设为"自动判断"，按这条记录的内容粗判
            val lang = Speaker.resolveSourceLang(App.prefs.ttsSourceLang, item.source)
            Speaker.speak(this, item.source, lang)
        }
        v.btnDelete.setOnClickListener {
            HistoryStore.delete(item.id)
            refresh()
        }
    }

    private fun bindStar(v: ItemHistoryBinding, favorite: Boolean) {
        v.btnStar.icon = ContextCompat.getDrawable(
            this, if (favorite) R.drawable.ic_star else R.drawable.ic_star_border
        )
        v.btnStar.iconTint = ColorStateList.valueOf(
            themeColor(
                if (favorite) com.google.android.material.R.attr.colorTertiary
                else com.google.android.material.R.attr.colorOutline
            )
        )
        v.btnStar.contentDescription = getString(
            if (favorite) R.string.history_btn_unfavorite else R.string.history_btn_favorite
        )
    }

    private fun matches(item: HistoryStore.Item, keyword: String): Boolean {
        val k = keyword.trim()
        if (k.isEmpty()) return true
        return item.source.contains(k, ignoreCase = true) ||
            item.translated.contains(k, ignoreCase = true)
    }

    private fun exportHistory() {
        val f = HistoryStore.exportTxt()
        if (f == null) {
            toast(getString(R.string.history_t03))
            return
        }
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", f
            )
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "导出翻译历史"
                )
            )
        }.onFailure {
            toast("导出失败：${it.message}")
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("清空历史")
            .setMessage("将删除全部翻译记录（收藏项会保留）。此操作不可恢复。")
            .setPositiveButton("清空") { _, _ ->
                HistoryStore.clearUnfavorited()
                refresh()
                toast(getString(R.string.history_t02))
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
