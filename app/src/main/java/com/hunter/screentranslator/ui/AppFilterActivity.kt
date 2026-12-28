package com.hunter.screentranslator.ui

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.api.EngineReadiness
import com.hunter.screentranslator.util.AppRule
import com.hunter.screentranslator.util.Scene
import com.hunter.screentranslator.util.Experience
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.databinding.ActivityAppFilterBinding
import com.hunter.screentranslator.databinding.ItemAppFilterBinding
import com.hunter.screentranslator.util.AppFilterMode
import com.hunter.screentranslator.util.EdgeToEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v1.29.0：按 App 设置自动翻译（黑名单 / 白名单）。
 *
 * 只列有桌面入口的 App（见 Manifest 的 `<queries>`），不申请 QUERY_ALL_PACKAGES。
 * 勾选 / 切换模式即时保存，没有「保存」按钮 —— 这一页就是一张清单，
 * 改完直接返回最符合直觉。
 */
class AppFilterActivity : BaseActivity() {

    private lateinit var b: ActivityAppFilterBinding

    private data class AppItem(val pkg: String, val label: String)

    private var all: List<AppItem> = emptyList()
    private var shown: List<AppItem> = emptyList()
    private val picked = HashSet<String>()
    private val iconCache = HashMap<String, Drawable?>()
    private val adapter = AppAdapter()
    private val rules by lazy { intent.getBooleanExtra("rules", false) }
    private val modes by lazy { resources.getStringArray(R.array.v2_scenes) }

    private fun configure(item: AppItem) {
        val rule = Experience.rule(item.pkg)
        fun save(value: AppRule) {
            Experience.save(item.pkg, value)
            adapter.notifyDataSetChanged()
            refreshCount()
        }
        val follow = getString(R.string.v2_rule_follow)
        fun state(value: Boolean?) = when (value) { true -> "开启"; false -> "关闭"; null -> follow }
        val sources = linkedMapOf("auto" to "自动识别") + LANG_DISPLAY
        val options = arrayOf(getString(R.string.v2_rule_mode, modes[rule.scene.ordinal]),
            getString(R.string.v2_rule_target, LANG_DISPLAY[rule.target] ?: follow),
            getString(R.string.v2_rule_reply, LANG_DISPLAY[rule.reply] ?: follow),
            "阅读引擎 · " + (TranslationEngine.entries.find { it.key == rule.engine }?.displayName ?: follow),
            "阅读源语言 · " + (sources[rule.source] ?: follow),
            "智能排版 · " + state(rule.smart), "上下文翻译 · " + state(rule.context))
        MaterialAlertDialogBuilder(this).setTitle(item.label).setItems(options) { _, index ->
            val builder = MaterialAlertDialogBuilder(this).setTitle(item.label)
            if (index == 0) {
                builder.setItems(modes) { _, i ->
                    val changed = rule.copy(scene = Scene.entries[i])
                    if (changed.scene == Scene.READ || changed.scene == Scene.CHAT) {
                        MaterialAlertDialogBuilder(this).setTitle(R.string.v2_rule_auto)
                            .setMessage(R.string.v2_rule_confirm)
                            .setPositiveButton(R.string.v2_accept) { _, _ -> save(changed) }
                            .setNegativeButton(android.R.string.cancel, null).show()
                    } else save(changed)
                }
            } else if (index == 4) {
                builder.setTitle("阅读源语言").setItems((listOf(follow) + sources.values).toTypedArray()) { _, i ->
                    save(rule.copy(source = sources.keys.elementAtOrNull(i - 1).orEmpty()))
                }
            } else if (index >= 5) {
                builder.setTitle(if (index == 5) "智能排版" else "上下文翻译")
                    .setItems(arrayOf(follow, "开启", "关闭")) { _, i ->
                        val selected = listOf(null, true, false)[i]
                        save(if (index == 5) rule.copy(smart = selected) else rule.copy(context = selected))
                    }
            } else if (index == 3) {
                val engines = TranslationEngine.entries.filter { App.prefs.readiness(it) is EngineReadiness.Ready }
                builder.setTitle("阅读引擎 · 仅本地模式优先")
                builder.setItems((listOf(follow) + engines.map { it.displayName }).toTypedArray()) { _, i ->
                    save(rule.copy(engine = engines.getOrNull(i - 1)?.key.orEmpty()))
                }
            } else {
                builder.setItems((listOf(follow) + LANG_DISPLAY.values).toTypedArray()) { _, i ->
                    val code = LANG_DISPLAY.keys.elementAtOrNull(i - 1).orEmpty()
                    save(if (index == 1) rule.copy(target = code) else rule.copy(reply = code))
                }
            }
            builder.show()
        }.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAppFilterBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }

        if (rules) {
            b.topAppBar.setTitle(R.string.v2_rules)
            b.filterHelp.setText(R.string.v2_rules_help)
            b.rgMode.visibility = View.GONE
        }
        picked += App.prefs.appFilterPackages
        b.rgMode.check(
            when (App.prefs.appFilterMode) {
                AppFilterMode.BLOCK -> R.id.rbBlock
                AppFilterMode.ALLOW -> R.id.rbAllow
                else -> R.id.rbOff
            }
        )
        b.rgMode.setOnCheckedChangeListener { _, id ->
            App.prefs.appFilterMode = when (id) {
                R.id.rbBlock -> AppFilterMode.BLOCK
                R.id.rbAllow -> AppFilterMode.ALLOW
                else -> AppFilterMode.OFF
            }
            refreshEnabled()
        }

        b.listApps.adapter = adapter
        b.listApps.setOnItemClickListener { _, _, pos, _ ->
            val item = shown.getOrNull(pos) ?: return@setOnItemClickListener
            if (rules) return@setOnItemClickListener configure(item)
            if (!picked.remove(item.pkg)) picked += item.pkg
            App.prefs.appFilterPackages = picked
            adapter.notifyDataSetChanged()
            refreshCount()
        }
        b.etSearch.doAfterTextChanged { applySearch() }

        refreshEnabled()
        loadApps()
    }

    private fun loadApps() {
        lifecycleScope.launch {
            all = withContext(Dispatchers.IO) {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .map { it.activityInfo.packageName to it }
                    .distinctBy { it.first }
                    .filter { it.first != packageName }
                    .map { (pkg, ri) -> AppItem(pkg, ri.loadLabel(pm).toString()) }
                    // 勾过的排前面，方便回来改
                    .sortedWith(compareBy<AppItem> { it.pkg !in picked }.thenBy { it.label.lowercase() })
            }
            applySearch()
        }
    }

    private fun applySearch() {
        val q = b.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        shown = if (q.isEmpty()) all
        else all.filter { q in it.label.lowercase() || q in it.pkg.lowercase() }
        adapter.notifyDataSetChanged()
        refreshCount()
    }

    /** 「不限制」时名单不起作用，列表变灰提示一下 */
    private fun refreshEnabled() {
        val on = rules || App.prefs.appFilterMode != AppFilterMode.OFF
        b.listApps.alpha = if (on) 1f else 0.45f
        b.searchLayout.isEnabled = on
        // 行的可点状态（isEnabled）随模式变，要让 ListView 重新取
        adapter.notifyDataSetChanged()
        refreshCount()
    }

    private fun refreshCount() {
        if (all.isEmpty()) return
        if (rules) {
            b.tvCount.text = getString(R.string.v2_rule_count, all.count { Experience.rule(it.pkg) != AppRule() })
            return
        }
        b.tvCount.text = if (App.prefs.appFilterMode == AppFilterMode.ALLOW && picked.isEmpty()) {
            getString(R.string.app_filter_allow_empty)
        } else {
            getString(R.string.app_filter_count, all.size, picked.count { p -> all.any { it.pkg == p } })
        }
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView?.let { ItemAppFilterBinding.bind(it) }
                ?: ItemAppFilterBinding.inflate(layoutInflater, parent, false)
            val item = shown[position]
            row.tvLabel.text = item.label
            val rule = Experience.rule(item.pkg)
            row.tvPackage.text = if (rules) listOfNotNull(modes[rule.scene.ordinal],
                if (rule.source == "auto") "自动识别" else LANG_DISPLAY[rule.source],
                LANG_DISPLAY[rule.target], LANG_DISPLAY[rule.reply],
                rule.smart?.let { if (it) "智能排版" else "普通排版" },
                rule.context?.let { if (it) "结合上下文" else "逐句翻译" },
                TranslationEngine.entries.find { it.key == rule.engine }?.displayName).joinToString(" · ") else item.pkg
            row.cbPicked.visibility = if (rules) View.GONE else View.VISIBLE
            row.cbPicked.isChecked = item.pkg in picked
            // 图标按需加载并缓存：一次性全加载几百个 App 的图标会卡住列表首屏
            val icon = iconCache.getOrPut(item.pkg) {
                runCatching { packageManager.getApplicationIcon(item.pkg) }.getOrNull()
            }
            row.ivIcon.setImageDrawable(icon)
            row.root.isEnabled = rules || App.prefs.appFilterMode != AppFilterMode.OFF
            return row.root
        }

        // 「不限制」模式下点了也没意义，整行不可点
        override fun isEnabled(position: Int) = rules || App.prefs.appFilterMode != AppFilterMode.OFF
        override fun areAllItemsEnabled() = false
    }
}
