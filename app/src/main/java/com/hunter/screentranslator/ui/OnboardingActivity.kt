package com.hunter.screentranslator.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.EngineReadiness
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.util.EdgeToEdge

/**
 * v1.13.0 首次引导。
 *
 * **设计取向：这不是"看一遍的介绍"，而是"把权限开好的向导"。**
 * 跨应用阅读需要无障碍与悬浮窗。手动翻译可跳过引导，
 * 并在回到本页时**实时回报当前状态**（已开 / 未开）—— 用户不必自己判断"我到底开好了没"。
 *
 * **只自动出现一次**：跳过与走完都会置 `App.prefs.onboardingDone`。
 * 想再看可走 设置 → 关于与用法 →「重新查看引导」。
 */
class OnboardingActivity : BaseActivity() {

    /** 每步要实时检测的状态类型 */
    private enum class Status { NONE, ACCESSIBILITY, OVERLAY, BATTERY, ENGINE_KEY }

    private class Step(
        val icon: Int,
        val title: String,
        val body: String,
        val status: Status = Status.NONE,
        val actionLabel: String? = null,
        val onAction: ((OnboardingActivity) -> Unit)? = null
    )

    private lateinit var tvStep: TextView
    private lateinit var illustration: android.widget.ImageView
    private lateinit var progress: com.google.android.material.progressindicator.LinearProgressIndicator
    private lateinit var scroll: ScrollView
    private lateinit var tvTitle: TextView
    private lateinit var tvBody: TextView
    private lateinit var overview: LinearLayout
    private lateinit var tvStatus: TextView
    private lateinit var btnAction: MaterialButton
    private lateinit var btnPrev: MaterialButton
    private lateinit var btnNext: MaterialButton

    private var index = 0
    private lateinit var steps: List<Step>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        steps = buildSteps()
        index = (savedInstanceState?.getInt("step") ?: 0).coerceIn(steps.indices)
        setContentView(buildUi())
        EdgeToEdge.install(this)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("step", index)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置回来后刷新状态，让用户立刻看到"开好了没有"
        if (::tvStatus.isInitialized) renderStatus()
    }

    // ==================== 步骤定义 ====================

    private fun buildSteps(): List<Step> = listOf(
        Step(
            icon = R.mipmap.ic_launcher,
            title = getString(R.string.welcome_app),
            body = getString(R.string.welcome_overview)
        ),
        Step(
            icon = R.drawable.ic_shield,
            title = "阅读其他应用的文字",
            body = "沉浸阅读需要读取当前页面的文字。翻译草稿时，只有在你预览并确认替换后，应用才会改写输入框。\n\n云端翻译会将原文发送到所选引擎，请避开敏感页面。你也可以在翻译中心选择本地模型。\n\n在系统无障碍设置中找到本应用并开启服务。",
            status = Status.ACCESSIBILITY,
            actionLabel = "去开启无障碍",
            onAction = { act -> act.openAccessibilitySettings() }
        ),
        Step(
            icon = R.drawable.ic_tile_ball,
            title = "在屏幕上显示译文",
            body = "悬浮球可以在其他应用中快速翻译。实时字幕和翻译面板也需要悬浮窗权限。\n\n文字输入和相册翻译不受影响。",
            status = Status.OVERLAY,
            actionLabel = "去授权悬浮窗",
            onAction = { act ->
                act.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + act.packageName)
                    )
                )
            }
        ),
        Step(
            icon = R.drawable.ic_bolt,
            title = "保持后台运行",
            body = "如果悬浮球经常消失，可以在系统电池设置中允许应用后台运行。\n\n此项可跳过，之后可在「设置」的权限页面调整。",
            status = Status.BATTERY,
            actionLabel = "打开电池优化设置",
            onAction = { act -> act.openBatterySettings() }
        ),
        Step(
            icon = R.drawable.ic_translate,
            title = "选择翻译引擎",
            body = "本应用不含任何内置密钥。默认使用免密钥的必应网页版，图片会先在本机识别文字。\n\n网页接口可能失效。你可以选择其他翻译服务并填写自己的密钥，或在翻译中心管理腾讯离线模型。",
            status = Status.ENGINE_KEY,
            actionLabel = "去设置引擎",
            onAction = { act ->
                act.startActivity(Intent(act, EngineSettingsActivity::class.java))
            }
        ),
        Step(
            icon = R.mipmap.ic_launcher,
            title = "准备好了",
            body = "在首页选择语言，点「沉浸翻译」开启快捷菜单。切到外文应用后，长按悬浮球选择翻译方式。\n\n单击「原」恢复页面，双击悬浮球框选文字，三击打开图片翻译。\n\n在翻译中心可以为常用应用单独设置阅读和回复语言。"
        )
    )

    // ==================== 渲染 ====================

    private fun render() {
        val s = steps[index]
        tvStep.text = getString(R.string.onboarding_progress, index + 1, steps.size)
        progress.setProgressCompat(index + 1, true)
        scroll.scrollTo(0, 0)
        illustration.setImageResource(s.icon)
        val large = s.icon == R.mipmap.ic_launcher
        illustration.imageTintList = if (large) null else android.content.res.ColorStateList.valueOf(themeColor(R.attr.heroAccent))
        val inset = dp(if (large) 37 else 45)
        illustration.setPadding(dp(24), inset, dp(24), inset)
        tvTitle.text = s.title
        tvBody.text = s.body
        overview.visibility = if (index == 0) View.VISIBLE else View.GONE
        if (s.actionLabel != null && s.onAction != null) {
            btnAction.visibility = View.VISIBLE
            btnAction.text = s.actionLabel
            btnAction.setOnClickListener { s.onAction.invoke(this) }
        } else {
            btnAction.visibility = View.GONE
        }
        btnPrev.isEnabled = index > 0
        btnPrev.visibility = if (index > 0) View.VISIBLE else View.GONE
        btnNext.text = if (index == steps.size - 1) "开始使用" else "下一步"
        btnNext.setIconResource(if (index == 0) R.drawable.ic_forward else 0)
        btnNext.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END
        renderStatus()
    }

    private fun renderStatus() {
        val ok = resColor(R.color.md_success)
        val bad = themeColor(androidx.appcompat.R.attr.colorError)
        val warn = resColor(R.color.md_warning)

        when (steps[index].status) {
            Status.ACCESSIBILITY -> {
                val on = isAccessibilityEnabled()
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = if (on) "无障碍服务已开启" else "尚未开启"
                tvStatus.setTextColor(if (on) ok else bad)
                if (on) App.prefs.accessibilityEverOn = true
            }
            Status.OVERLAY -> {
                val on = Settings.canDrawOverlays(this)
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = if (on) "悬浮窗权限已授权" else "尚未授权"
                tvStatus.setTextColor(if (on) ok else bad)
            }
            Status.BATTERY -> {
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                val on = pm.isIgnoringBatteryOptimizations(packageName)
                tvStatus.visibility = View.VISIBLE
                tvStatus.text =
                    if (on) "已忽略电池优化" else "尚未设置，可跳过"
                tvStatus.setTextColor(if (on) ok else warn)
            }
            Status.ENGINE_KEY -> {
                val engine = TranslationEngine.fromKey(App.prefs.engine)
                val filled = anyEngineKeyFilled()
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = when {
                    filled -> "已配置「${engine.displayName}」"
                    engine == TranslationEngine.HYMT_LOCAL ->
                        "本地模型还没下载（设置 → 翻译引擎 → 腾讯 Hy-MT）"
                    else -> "暂时无法翻译，${(App.prefs.readiness(engine) as? EngineReadiness.NotReady)?.reason ?: "还没配置"}"
                }
                tvStatus.setTextColor(if (filled) ok else bad)
            }
            Status.NONE -> tvStatus.visibility = View.GONE
        }
    }

    private fun anyEngineKeyFilled(): Boolean {
        return App.prefs.readiness() is EngineReadiness.Ready
    }

    /** Android 13+ 侧载 APK 的无障碍开关是"受限设置"，先讲清怎么解锁再去 */
    private fun openAccessibilitySettings() {
        val go = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (Build.VERSION.SDK_INT >= 33 && !isAccessibilityEnabled()) {
            AlertDialog.Builder(this)
                .setTitle("可能需要在应用详情里解锁")
                .setMessage(
                    "Android 13 及以上，通过 APK 安装的应用默认无法直接开启无障碍。\n\n" +
                            "如果无障碍页面显示「因安全原因，无法使用此应用」：\n\n" +
                            "请先到 系统设置 → 应用 → 轻译 → 右上角 ⋮ 菜单 → " +
                            "「允许受限设置」，再回来开启。"
                )
                .setPositiveButton("知道了，去开启") { _, _ -> go() }
                .setNegativeButton("取消", null)
                .show()
        } else {
            go()
        }
    }

    private fun goNext() {
        if (index < steps.size - 1) {
            index++
            render()
        } else {
            complete()
        }
    }

    /** 跳过与走完都置位：引导只自动出现一次，不反复打扰 */
    private fun complete() {
        App.prefs.onboardingDone = true
        finish()
    }

    // ==================== UI ====================

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
        }

        tvStep = TextView(this).apply {
            textSize = 12f
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        root.addView(tvStep)
        progress = com.google.android.material.progressindicator.LinearProgressIndicator(this).apply {
            max = steps.size
            trackCornerRadius = dp(2)
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(10) })

        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = dp(22) }
            radius = dp(26).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
        }

        scroll = ScrollView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }

        val scene = android.widget.FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_live_feature)
            clipToOutline = true
        }
        scene.addView(com.google.android.material.imageview.ShapeableImageView(this).apply {
            shapeAppearanceModel = shapeAppearanceModel.withCornerSize(dp(28).toFloat())
            scaleType = android.widget.ImageView.ScaleType.FIT_END
            setImageDrawable(themeScene())
        }, -1, -1)
        illustration = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
        scene.addView(illustration, android.widget.FrameLayout.LayoutParams(dp(124), -1, Gravity.START))
        inner.addView(scene, LinearLayout.LayoutParams(-1, dp(152)))

        tvTitle = TextView(this).apply {
            textSize = 24f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, dp(22), 0, 0)
        }
        inner.addView(tvTitle)

        tvBody = TextView(this).apply {
            textSize = 16f
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(12), 0, 0)
        }
        inner.addView(tvBody)
        overview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        fun feature(icon: Int, heading: Int, detail: Int) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(icon)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, dp(42), dp(42))
            val words = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(dp(12), 0, 0, 0)
            }
            words.addView(TextView(this).apply {
                setText(heading)
                textSize = 16f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            })
            words.addView(TextView(this).apply {
                setText(detail)
                textSize = 14f
                setPadding(0, dp(3), 0, 0)
                setLineSpacing(dp(2).toFloat(), 1f)
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            })
            row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            overview.addView(row)
        }
        feature(R.drawable.v2_quick_book, R.string.welcome_read, R.string.welcome_read_note)
        feature(R.drawable.v2_quick_talk, R.string.welcome_talk, R.string.welcome_talk_note)
        feature(R.drawable.v2_quick_image, R.string.welcome_start, R.string.welcome_start_note)
        inner.addView(overview)

        tvStatus = TextView(this).apply {
            textSize = 14f
            setBackgroundResource(R.drawable.bg_v2_tool)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        inner.addView(tvStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        btnAction = MaterialButton(this).apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        inner.addView(btnAction)

        scroll.addView(inner)
        card.addView(scroll)
        root.addView(card)

        // ---- 底部操作栏 ----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val btnSkip = MaterialButton(this).apply {
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary))
            text = "跳过"
            textSize = 13f
            setOnClickListener { complete() }
        }
        bar.addView(btnSkip, LinearLayout.LayoutParams(0, -2, 0.8f))

        btnPrev = MaterialButton(this).apply {
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary))
            text = "上一步"
            textSize = 13f
            setOnClickListener {
                if (index > 0) {
                    index--
                    render()
                }
            }
        }
        bar.addView(btnPrev, LinearLayout.LayoutParams(0, -2, 1f))

        btnNext = MaterialButton(this).apply {
            textSize = 13f
            setOnClickListener { goNext() }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.2f).apply { marginStart = dp(4) }
        }
        listOf(btnSkip, btnPrev, btnNext).forEach {
            it.minWidth = 0
            it.minHeight = dp(48)
            it.textSize = 14f
            it.setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        bar.addView(btnNext)

        root.addView(bar)
        return root
    }
}
