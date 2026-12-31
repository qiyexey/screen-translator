package com.hunter.screentranslator.ui

import android.content.Intent
import android.os.SystemClock
import com.hunter.screentranslator.api.EngineModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.EngineReadiness
import com.hunter.screentranslator.api.FallbackTranslator
import com.hunter.screentranslator.api.HyMtDeviceSupport
import com.hunter.screentranslator.api.HyMtRuntime
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.SOURCE_AUTO
import com.hunter.screentranslator.api.TranslationEngine
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.databinding.ActivityEngineSettingsBinding
import com.hunter.screentranslator.databinding.PanelCloudEnginesBinding
import com.hunter.screentranslator.databinding.PanelLocalEngineBinding
import com.hunter.screentranslator.util.CrashLog
import com.hunter.screentranslator.util.EdgeToEdge
import com.hunter.screentranslator.util.HyMtModelStatus
import com.hunter.screentranslator.util.HyMtModelStore
import com.hunter.screentranslator.util.HyMtProgress
import com.hunter.screentranslator.util.HyMtQuant
import com.hunter.screentranslator.util.HyMtSource
import com.hunter.screentranslator.util.SecretStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 按需加载配置面板。切换时保留已经编辑的字段，只保存加载过的配置。 */
class EngineSettingsActivity : BaseActivity() {

    private lateinit var b: ActivityEngineSettingsBinding
    private lateinit var cloud: PanelCloudEnginesBinding
    private lateinit var local: PanelLocalEngineBinding

    /** 线程数下拉的取值（0 = 自动）。显示文案与真实值分开，避免把"自动"塞进 Int */
    private val hyMtThreadValues = listOf(0, 2, 4, 6, 8)
    private val hyMtContextValues = listOf(1024, 2048, 4096)

    /** 导入自备 gguf。gguf 没有标准 MIME，只能放开任意类型（MIME 用通配符） */
    private val hyMtImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let {
        if (!::local.isInitialized) setupHyMtUi()
        doHyMtImport(it)
    } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityEngineSettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }

        // ---- 引擎下拉 ----
        val engines = TranslationEngine.entries.toList()
        b.spinnerEngine.setSimpleItems(engines.map { it.displayName }.toTypedArray())
        val currentEngine = TranslationEngine.fromKey(savedInstanceState?.getString("selectedEngine") ?: intent.getStringExtra("engine") ?: App.prefs.engine)
        setSel(b.spinnerEngine, engines.indexOf(currentEngine))
        b.spinnerEngine.setOnItemClickListener { _, _, pos, _ ->
            applyEngineVisibility(engines[pos])
        }
        if (savedInstanceState?.getBoolean("cloudOpened") == true) setupCloudUi()
        applyEngineVisibility(currentEngine)

        // ---- 源语言（v1.20.0）----
        // 列表 = "自动识别（推荐）" + LANG_DISPLAY 的全部语言，与 TtsSettingsActivity
        // 的「原文语言」下拉完全同构（那里也是 auto + 8 语言）。
        // 用 srcCodes 与 srcLabels 两个等长列表分离"存什么"与"显示什么" ——
        // 直接把 label 当值存，将来改文案就会把用户的旧设置读成无效值。
        val srcCodes = listOf(SOURCE_AUTO) + LANG_DISPLAY.keys.toList()
        val srcLabels = listOf(getString(R.string.engine_settings_t50)) +
            LANG_DISPLAY.map { "${it.value} (${it.key})" }
        b.spinnerSource.setSimpleItems(srcLabels.toTypedArray())
        setSel(b.spinnerSource, srcCodes.indexOf(App.prefs.sourceLang).coerceAtLeast(0))

        // ---- 目标语言 ----
        val langCodes = LANG_DISPLAY.keys.toList()
        b.spinnerTarget.setSimpleItems(langCodes.map { "${LANG_DISPLAY[it]} ($it)" }.toTypedArray())
        setSel(b.spinnerTarget, langCodes.indexOf(App.prefs.targetLang).coerceAtLeast(0))

        // ---- 备用引擎（v1.29.0）----
        // 第一项「不使用」存空串；其余与主引擎同一张表（选成和主引擎一样时工厂会忽略它）
        val fbKeys = listOf("") + engines.map { it.key }
        b.spinnerFallback.setSimpleItems(
            (listOf(getString(R.string.engine_fallback_none)) + engines.map { it.displayName }).toTypedArray()
        )
        setSel(b.spinnerFallback, fbKeys.indexOf(App.prefs.fallbackEngine).coerceAtLeast(0))
        b.spinnerFallback.setOnItemClickListener { _, _, pos, _ -> refreshFallbackHint(fbKeys[pos]) }
        refreshFallbackHint(App.prefs.fallbackEngine)

        // ---- 只保存本页负责的字段（各子页各自保存）----
        b.btnSave.setOnClickListener {
            if (com.hunter.screentranslator.util.Experience.routing == 2 &&
                engines[selPos(b.spinnerEngine)] != TranslationEngine.HYMT_LOCAL) {
                toast(getString(R.string.v2_locked))
                return@setOnClickListener
            }
            saveEngineConfigs()
            App.prefs.engine = engines[selPos(b.spinnerEngine)].key
            App.prefs.sourceLang = srcCodes[selPos(b.spinnerSource)]
            App.prefs.targetLang = langCodes[selPos(b.spinnerTarget)]
            App.prefs.fallbackEngine = fbKeys.getOrElse(selPos(b.spinnerFallback)) { "" }
            // 换了配置就从主引擎重新开始试，不沿用旧配置的熔断状态
            FallbackTranslator.reset()
            refreshFallbackHint(App.prefs.fallbackEngine)
            toast(getString(if (App.prefs.hasTemporarySecrets) R.string.secret_session else R.string.common_t10))
        }

        b.btnTestTranslate.setOnClickListener {
            saveEngineConfigs()
            val selected = engines[selPos(b.spinnerEngine)]
            val ready = App.prefs.readiness(selected)
            if (ready is EngineReadiness.NotReady) toast(ready.reason)
            else testEngines(listOf(selected), langCodes[selPos(b.spinnerTarget)])
        }

        b.btnCheckAll.setOnClickListener {
            saveEngineConfigs()
            val ready = engines.filter { App.prefs.readiness(it) is EngineReadiness.Ready }
            val target = langCodes[selPos(b.spinnerTarget)]
            AlertDialog.Builder(this)
                .setTitle("检测 ${ready.size} 个翻译引擎")
                .setMessage(ready.joinToString("、") { it.displayName } +
                    "\n\n每个引擎将翻译同一句测试短文，不使用缓存或备用引擎。云端请求可能计费，本地模型首次加载可能较慢。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("开始检测") { _, _ -> testEngines(ready, target) }
                .show()
        }

        // ---- v1.29.0 术语表 ----
        b.btnGlossary.setOnClickListener { startActivity(Intent(this, GlossaryActivity::class.java)) }

    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selectedEngine", TranslationEngine.entries[selPos(b.spinnerEngine)].key)
        outState.putBoolean("cloudOpened", ::cloud.isInitialized)
        super.onSaveInstanceState(outState)
    }

    private fun setupCloudUi() {
        cloud = PanelCloudEnginesBinding.bind(b.cloudStub.inflate())
        // ---- 回显所有引擎的已存配置 ----
        cloud.etApiKey.setText(App.prefs.apiKey)
        cloud.etBaseUrl.setText(App.prefs.baseUrl)
        cloud.etModel.setText(App.prefs.model)
        cloud.etGoogleKey.setText(App.prefs.googleApiKey)
        cloud.etMsKey.setText(App.prefs.msApiKey)
        cloud.etMsRegion.setText(App.prefs.msRegion)
        cloud.etDeeplKey.setText(App.prefs.deeplApiKey)
        cloud.etOpenAIKey.setText(App.prefs.openaiApiKey)
        cloud.etOpenAIBaseUrl.setText(App.prefs.openaiBaseUrl)
        cloud.etOpenAIModel.setText(App.prefs.openaiModel)
        cloud.etClaudeKey.setText(App.prefs.claudeApiKey)
        cloud.etClaudeModel.setText(App.prefs.claudeModel)
        cloud.etQwenKey.setText(App.prefs.qwenApiKey)
        cloud.etQwenModel.setText(App.prefs.qwenModel)
        cloud.swQwenVision.isChecked = App.prefs.qwenVision
        cloud.btnGlmFree.setOnClickListener { cloud.etGLMModel.setText(EngineModels.GLM_FREE) }
        cloud.btnGlmVision.setOnClickListener { cloud.etGLMModel.setText(EngineModels.GLM) }
        cloud.etGLMKey.setText(App.prefs.glmApiKey)
        cloud.etGLMModel.setText(App.prefs.glmModel)
        cloud.etDoubaoKey.setText(App.prefs.doubaoApiKey)
        cloud.etDoubaoModel.setText(App.prefs.doubaoModel)
        cloud.etBaiduAppId.setText(App.prefs.baiduAppId)
        cloud.etBaiduKey.setText(App.prefs.baiduKey)
        cloud.etCaiyunToken.setText(App.prefs.caiyunToken)

        cloud.tvApiKeyHelp.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com")))
        }
    }

    /** 备用引擎没配好时如实说一句，否则显示用法说明（v1.29.0） */
    override fun onResume() {
        super.onResume()
        // 从术语表页回来时刷新条数
        b.btnGlossary.text = getString(R.string.glossary_btn, App.prefs.glossaryEntries().size)
    }

    private fun refreshFallbackHint(key: String) {
        val notReady = key.takeIf { it.isNotBlank() }
            ?.let { App.prefs.readiness(TranslationEngine.fromKey(it)) as? EngineReadiness.NotReady }
        b.tvFallbackHint.text = if (notReady != null) {
            getString(R.string.engine_fallback_not_ready, notReady.reason)
        } else {
            getString(R.string.engine_fallback_hint)
        }
    }

    // ================= v1.17.0 本地大模型（腾讯 Hy-MT2-1.8B）=================

    private fun setupHyMtUi() {
        local = PanelLocalEngineBinding.bind(b.localStub.inflate())
        local.spinnerHyMtQuant.setSimpleItems(HyMtQuant.entries.map { it.displayName }.toTypedArray())
        local.spinnerHyMtSource.setSimpleItems(HyMtSource.entries.map { it.displayName }.toTypedArray())
        local.spinnerHyMtThreads.setSimpleItems(hyMtThreadValues.map { if (it == 0) "自动（推荐）" else "$it" }.toTypedArray())
        local.spinnerHyMtContext.setSimpleItems(hyMtContextValues.map { if (it == 2048) "2048（推荐）" else "$it" }.toTypedArray())

        setSel(local.spinnerHyMtQuant, HyMtQuant.entries.indexOf(HyMtQuant.fromId(App.prefs.hymtQuant)).coerceAtLeast(0))
        setSel(local.spinnerHyMtSource, HyMtSource.entries.indexOf(HyMtSource.fromId(App.prefs.hymtSource)).coerceAtLeast(0))
        setSel(local.spinnerHyMtThreads, hyMtThreadValues.indexOf(App.prefs.hymtThreads).coerceAtLeast(0))
        setSel(local.spinnerHyMtContext, hyMtContextValues.indexOf(App.prefs.hymtContext).coerceAtLeast(0))

        // 换量化档立即落盘：下载按钮、模型状态、运行时加载都读这个值，
        // 只在「保存」时写会让用户点了下载却下到上一个档。
        local.spinnerHyMtQuant.setOnItemClickListener { _, _, pos, _ ->
            App.prefs.hymtQuant = HyMtQuant.entries[pos].id
            refreshHyMtUi()
        }
        local.spinnerHyMtSource.setOnItemClickListener { _, _, pos, _ ->
            App.prefs.hymtSource = HyMtSource.entries[pos].id
        }
        local.spinnerHyMtThreads.setOnItemClickListener { _, _, pos, _ ->
            App.prefs.hymtThreads = hyMtThreadValues[pos]
        }
        local.spinnerHyMtContext.setOnItemClickListener { _, _, pos, _ ->
            App.prefs.hymtContext = hyMtContextValues[pos]
        }

        local.btnHyMtDownload.setOnClickListener { downloadHyMt() }
        local.btnHyMtImport.setOnClickListener { hyMtImportLauncher.launch(arrayOf("*/*")) }
        local.btnHyMtPreload.setOnClickListener { preloadHyMt() }
        local.btnHyMtUnload.setOnClickListener {
            lifecycleScope.launch {
                HyMtRuntime.unload()
                toast(getString(R.string.engine_settings_t41))
                refreshHyMtUi()
            }
        }
        local.btnHyMtDelete.setOnClickListener { confirmDeleteHyMt() }
        local.btnHyMtBench.setOnClickListener { runHyMtBench() }
        local.btnHyMtCopyDiag.setOnClickListener {
            val text = buildHyMtDiagnostics()
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("轻译诊断", text))
            toast(getString(R.string.engine_settings_t46))
        }

        // 下载在 App 级作用域里跑（退出本页不中断），所以这里的进度条要
        // 靠轮询文件状态来跟上 —— 重新进页面时也能自动接上。
        lifecycleScope.launch {
            var wasDownloading = HyMtModelStore.activeDownload?.isActive == true
            while (isActive) {
                val downloading = HyMtModelStore.activeDownload?.isActive == true
                if (wasDownloading || downloading) refreshHyMtUi()
                wasDownloading = downloading
                delay(1000)
            }
        }
        refreshHyMtUi()
    }

    /**
     * 诊断信息。
     *
     * 存在的理由很具体：本机没有设备控制授权时，开发者**装不了也点不了**这个 App，
     * 排查只能靠用户口述。把"守卫依据的指令集 / 线程与上下文 / 进程内存 / 上次延迟 /
     * 模型文件状态"一次打全并允许一键复制，用户粘贴一段就够了 —— 不用来回猜、也不用截屏。
     */
    private fun buildHyMtDiagnostics(): String {
        val q = currentHyMtQuant()
        val st = HyMtModelStore.status(q)
        val fileLine = when (st) {
            is HyMtModelStatus.Ready -> "已就绪 · ${fmtBytes(st.file.length())} · 大小与官方一致"
            is HyMtModelStatus.Partial -> "下载中 ${st.bytes * 100 / st.expected}%"
            is HyMtModelStatus.SizeMismatch -> "大小异常 ${fmtBytes(st.bytes)}（应为 ${fmtBytes(st.expected)}）"
            HyMtModelStatus.Missing -> "未下载"
        }
        return buildString {
            append("【轻译 v${packageManager.getPackageInfo(packageName, 0).versionName} 诊断】\n")
            append("设备：").append(HyMtDeviceSupport.summary).append('\n')
            HyMtDeviceSupport.reasonIfUnsupported?.let { append("守卫：").append(it).append('\n') }
            append("量化档：").append(q.displayName).append('\n')
            append("模型文件：").append(fileLine).append('\n')
            append("运行时：").append(HyMtRuntime.statusLine()).append('\n')
            HyMtRuntime.rssMb()?.let { append("进程内存：RSS ").append(it).append(" MB\n") }
            HyMtRuntime.lastLatencySummary()?.let { append(it).append('\n') }
            HyMtRuntime.lastBenchSummary?.let { append(it).append('\n') }
            append("模型目录占用：").append(fmtBytes(HyMtModelStore.usedBytes()))
            append(buildDiagExtras())
        }
    }

    /**
     * 诊断信息的"发布工程"补充段（v1.18.0）。
     *
     * 原来这段只讲本地大模型。但用户反馈里有一类问题与翻译质量无关，且恰好是
     * 本次密钥加密改造**引入的新失败模式**，必须能被诊断信息看见，否则只能靠猜：
     *
     * - 检查系统密钥库状态、临时密钥及尚未迁移的历史明文。
     * - **本机有没有崩溃记录**：CrashLog 只写本地、不联网、不上报，
     *   所以必须由用户主动导出。没有这一段，那份记录永远不会被看到。
     */
    private fun buildDiagExtras(): String = buildString {
        append("\n\n【密钥与崩溃（v1.18.0）】\n")
        append("密钥存储：")
        if (SecretStore.unavailable || App.prefs.hasTemporarySecrets || App.prefs.hasLegacySecrets()) {
            if (SecretStore.unavailable) append("系统密钥库不可用。")
            if (App.prefs.hasTemporarySecrets) append(getString(R.string.secret_session))
            if (App.prefs.hasLegacySecrets()) append("检测到旧版明文密钥，重启后将重试加密。")
            SecretStore.lastError?.let { append(" — ").append(it) }
        } else {
            append("AndroidKeyStore AES-GCM 正常")
        }
        append('\n')
        append("本地崩溃记录：").append(CrashLog.count()).append(" 条（仅存本机，未上报）")
        CrashLog.recentReport()?.let { append("\n\n【最近一次崩溃】\n").append(it) }
    }

    /**
     * 5 句基准。
     *
     * 为什么要有这个按钮：开发机没有设备控制权限时，App 装没装、跑多快、发热如何
     * 都只能靠用户口述；而"一句两句话的体感"没有可比性。跑一组固定句子、
     * 把每句毫秒数写进诊断信息，用户粘一段就等价于替我做了一次基准测试。
     *
     * 注意首句包含模型加载（冷启动几秒），所以单独标出来、且不计入平均。
     */
    private fun runHyMtBench() {
        val samples = listOf(
            "Hello, how are you?",
            "Battery low. Please connect the charger.",
            "Are you sure you want to delete this file?",
            "昨日の会議は中止になりました。",
            "설정에서 알림을 끌 수 있습니다.",
        )
        local.btnHyMtBench.isEnabled = false
        lifecycleScope.launch {
            val outs = ArrayList<String>()
            val times = ArrayList<Long>()
            val translator = TranslatorFactory.current()
            samples.forEachIndexed { i, src ->
                local.btnHyMtBench.text = getString(R.string.benchmark_progress, i + 1, samples.size)
                val t0 = android.os.SystemClock.elapsedRealtime()
                val r = translator.translate(src, App.prefs.targetLang, App.prefs.sourceLang)
                val dt = android.os.SystemClock.elapsedRealtime() - t0
                val out = r.getOrNull()
                if (out != null) {
                    times.add(dt)
                    outs.add("• ${dt} ms${
                        if (i == 0) "（首句，含模型加载）" else ""
                    }｜$src → $out")
                } else {
                    outs.add("• 失败｜$src → ${r.exceptionOrNull()?.message}")
                }
            }
            local.btnHyMtBench.isEnabled = true
            local.btnHyMtBench.text = getString(R.string.engine_settings_btn_hy_mt_bench)

            val warm = times.drop(1)
            val avg = if (warm.isNotEmpty()) warm.sum() / warm.size else 0
            val summary = buildString {
                append("5 句基准：")
                if (times.isNotEmpty()) {
                    append("首句 ").append(times.first()).append(" ms")
                    if (warm.isNotEmpty()) {
                        append("，其余平均 ").append(avg).append(" ms")
                        append("（最快 ").append(warm.min()).append(" / 最慢 ").append(warm.max()).append("）")
                    }
                } else {
                    append("全部失败")
                }
            }
            HyMtRuntime.lastBenchSummary = summary
            refreshHyMtUi()
            AlertDialog.Builder(this@EngineSettingsActivity)
                .setTitle("📊 本地引擎基准")
                .setMessage(summary + "\n\n" + outs.joinToString("\n") +
                        "\n\n（结果已写入「复制诊断信息」）")
                .setPositiveButton("好的", null)
                .show()
        }
    }

    private fun currentHyMtQuant(): HyMtQuant =
        HyMtQuant.entries.getOrElse(selPos(local.spinnerHyMtQuant)) { HyMtQuant.MT3_Q4 }

    private fun currentHyMtSource(): HyMtSource =
        HyMtSource.entries.getOrElse(selPos(local.spinnerHyMtSource)) { HyMtSource.MODELSCOPE }

    private fun refreshHyMtUi() {
        // 先过设备能力守卫：不支持就让整页不可操作并说明原因。
        // 让用户下完 1.13GB 再发现用不了，是这个流程里最糟的体验。
        HyMtDeviceSupport.reasonIfUnsupported?.let { why ->
            local.tvHyMtStatus.text = getString(R.string.local_model_unsupported, why)
            local.progressHyMt.visibility = View.GONE
            listOf(
                local.btnHyMtDownload, local.btnHyMtImport, local.btnHyMtPreload,
                local.btnHyMtUnload, local.btnHyMtDelete,
            ).forEach { it.isEnabled = false }
            return
        }
        val q = currentHyMtQuant()
        val st = HyMtModelStore.status(q)
        val downloading = HyMtModelStore.activeDownload?.isActive == true
        val bar = local.progressHyMt

        local.tvHyMtStatus.text = when (st) {
            is HyMtModelStatus.Ready -> buildString {
                append("模型状态：已就绪（${fmtBytes(st.file.length())}）")
                append("\n运行时：").append(HyMtRuntime.statusLine())
                // 实测延迟/内存由运行时回报 —— 用户装机后念这一行给我即可，不必截屏
                HyMtRuntime.lastLatencySummary()?.let { append("\n").append(it) }
                HyMtRuntime.rssMb()?.let { append("\n进程内存：RSS ").append(it).append(" MB") }
            }
            is HyMtModelStatus.Partial -> {
                val pct = (st.bytes * 100 / st.expected).toInt()
                bar.visibility = View.VISIBLE
                bar.progress = pct
                "模型状态：已下载 $pct%（${fmtBytes(st.bytes)} / ${fmtBytes(st.expected)}）—— ${
                    if (downloading) "正在下载…" else "点「继续下载」可断点续传"
                }"
            }
            is HyMtModelStatus.SizeMismatch ->
                "模型状态：文件大小不对（${fmtBytes(st.bytes)}，应为 ${fmtBytes(st.expected)}）。" +
                        "多半是上次没下完就退出了，建议「删除文件」后重下"
            HyMtModelStatus.Missing -> {
                bar.visibility = View.GONE
                "模型状态：未下载（需要 ${fmtBytes(q.sizeBytes)} 磁盘空间）\n" +
                        "模型目录已占用 ${fmtBytes(HyMtModelStore.usedBytes())}"
            }
        }
        if (st !is HyMtModelStatus.Partial) bar.visibility = View.GONE

        local.btnHyMtDownload.isEnabled = !downloading
        local.btnHyMtDownload.text = when {
            downloading -> "下载中…（可退出本页，后台继续）"
            st is HyMtModelStatus.Partial -> "继续下载（断点续传）"
            st is HyMtModelStatus.Ready -> "重新下载（会覆盖）"
            else -> "下载模型（${fmtBytes(q.sizeBytes)}）"
        }
        local.btnHyMtImport.isEnabled = !downloading
        local.spinnerHyMtQuant.isEnabled = !downloading
        local.spinnerHyMtSource.isEnabled = !downloading
        local.btnHyMtPreload.isEnabled = st is HyMtModelStatus.Ready &&
            HyMtRuntime.loadedKeyOrNull?.substringBefore('|') != q.id
        local.btnHyMtUnload.isEnabled = HyMtRuntime.isLoaded
        local.btnHyMtDelete.isEnabled = !downloading && st !is HyMtModelStatus.Missing
    }

    private fun downloadHyMt() {
        val q = currentHyMtQuant()
        val src = currentHyMtSource()
        local.btnHyMtDownload.isEnabled = false
        lifecycleScope.launch {
            val remaining = q.sizeBytes - ((HyMtModelStore.status(q) as? HyMtModelStatus.Partial)?.bytes ?: 0L)
            val free = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val storage = getSystemService(android.os.storage.StorageManager::class.java)
                runCatching { storage.getAllocatableBytes(storage.getUuidForPath(filesDir)) }.getOrNull()
            }
            if (currentHyMtQuant() != q || HyMtModelStore.activeDownload?.isActive == true) {
                refreshHyMtUi()
            } else if (free != null && free < remaining) {
                toast("存储空间不足：还需 ${fmtBytes(remaining)}，可用 ${fmtBytes(free)}")
                refreshHyMtUi()
            } else {
                startModelDownload(q, src)
            }
        }
    }

    private fun startModelDownload(q: HyMtQuant, src: HyMtSource) {
        HyMtModelStore.startDownload(q, src, HyMtProgress { phase, done, total ->
            runOnUiThread {
                local.progressHyMt.visibility = View.VISIBLE
                if (phase == HyMtProgress.Phase.VERIFYING) {
                    local.progressHyMt.isIndeterminate = true
                    local.tvHyMtStatus.text = getString(R.string.engine_settings_t39)
                } else {
                    local.progressHyMt.isIndeterminate = false
                    local.progressHyMt.progress = if (total > 0) (done * 100 / total).toInt() else 0
                    local.tvHyMtStatus.text =
                        getString(R.string.model_download_progress, fmtBytes(done), fmtBytes(total), done * 100 / total.coerceAtLeast(1))
                }
            }
        }).invokeOnCompletion {
            // 注意：download() 把失败包进了 Result，所以 Job **永远是正常结束**，
            // 这里拿不到异常。成功与否只能回查文件状态 —— 否则下载失败也会弹
            // "模型已就绪"，用户点测试翻译才发现模型根本不在。
            runOnUiThread {
                local.progressHyMt.isIndeterminate = false
                val ok = HyMtModelStore.status(q) is HyMtModelStatus.Ready
                refreshHyMtUi()
                toast(
                    if (ok) "模型已就绪，可以点「测试翻译」验证"
                    else "下载未完成（网络中断？）—— 再点一次「继续下载」可断点续传"
                )
            }
        }
        refreshHyMtUi()
        toast("已开始下载（${src.displayName}），可退出本页")
    }

    private fun doHyMtImport(uri: Uri) {
        val q = currentHyMtQuant()
        toast(getString(R.string.engine_settings_t44))
        lifecycleScope.launch {
            val r = HyMtModelStore.importFrom(
                quant = q,
                open = { contentResolver.openInputStream(uri) },
            )
            r.fold(
                onSuccess = { f ->
                    val sizeOk = f.length() == q.sizeBytes
                    refreshHyMtUi()
                    AlertDialog.Builder(this@EngineSettingsActivity)
                        .setTitle("✅ 导入完成")
                        .setMessage(
                            "文件名：${f.name}\n大小：${fmtBytes(f.length())}" +
                                    if (!sizeOk) {
                                        "\n\n注意：大小与「${q.displayName}」官方文件不一致。" +
                                                "如果你导入的是别的量化档或自训模型，属正常；" +
                                                "但请在试译后用「测试翻译」确认能正常出译文。"
                                    } else ""
                        )
                        .setPositiveButton("好的", null)
                        .show()
                },
                onFailure = { e ->
                    refreshHyMtUi()
                    toast("导入失败：${e.message}")
                }
            )
        }
    }

    private fun preloadHyMt() {
        local.btnHyMtPreload.isEnabled = false
        local.tvHyMtStatus.text = getString(R.string.engine_settings_t43)
        lifecycleScope.launch {
            val r = HyMtRuntime.preload()
            r.fold(
                onSuccess = { toast(getString(R.string.engine_settings_t42)) },
                onFailure = { e -> toast("加载失败：${e.message}") }
            )
            refreshHyMtUi()
        }
    }

    private fun confirmDeleteHyMt() {
        val q = currentHyMtQuant()
        AlertDialog.Builder(this)
            .setTitle("删除模型文件？")
            .setMessage("将删除「${q.displayName}」的模型文件（${fmtBytes(q.sizeBytes)}）。下次要用需要重新下载。")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    HyMtRuntime.unload()
                    HyMtModelStore.delete(q)
                    refreshHyMtUi()
                    toast(getString(R.string.engine_settings_t40))
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun fmtBytes(b: Long): String = when {
        b >= 1L shl 30 -> String.format(java.util.Locale.getDefault(), "%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format(java.util.Locale.getDefault(), "%.0f MB", b / 1048576.0)
        else -> "${b / 1024} KB"
    }


    /** 根据所选引擎显示/隐藏对应配置区 */
    private fun applyEngineVisibility(engine: TranslationEngine) {
        val v = View.VISIBLE
        val g = View.GONE
        val useCloud = engine != TranslationEngine.BING_WEB && engine != TranslationEngine.HYMT_LOCAL
        if (useCloud && !::cloud.isInitialized) setupCloudUi()
        if (engine == TranslationEngine.HYMT_LOCAL && !::local.isInitialized) setupHyMtUi()
        if (::cloud.isInitialized) {
            cloud.root.visibility = if (useCloud) v else g
            cloud.layoutDeepSeek.visibility = if (engine == TranslationEngine.DEEPSEEK) v else g
            cloud.layoutOpenAI.visibility = if (engine == TranslationEngine.OPENAI) v else g
            cloud.layoutClaude.visibility = if (engine == TranslationEngine.CLAUDE) v else g
            cloud.layoutQwen.visibility = if (engine == TranslationEngine.QWEN) v else g
            cloud.layoutGLM.visibility = if (engine == TranslationEngine.GLM) v else g
            cloud.layoutDoubao.visibility = if (engine == TranslationEngine.DOUBAO) v else g
            cloud.layoutGoogle.visibility = if (engine == TranslationEngine.GOOGLE) v else g
            cloud.layoutMicrosoft.visibility = if (engine == TranslationEngine.MICROSOFT) v else g
            cloud.layoutDeepl.visibility = if (engine == TranslationEngine.DEEPL) v else g
            cloud.layoutBaidu.visibility = if (engine == TranslationEngine.BAIDU) v else g
            cloud.layoutCaiyun.visibility = if (engine == TranslationEngine.CAIYUN) v else g
        }
        b.layoutBingWeb.visibility = if (engine == TranslationEngine.BING_WEB) v else g
        if (::local.isInitialized) local.root.visibility = if (engine == TranslationEngine.HYMT_LOCAL) v else g
        // v1.22.0：必应网页的"免费 / 仅文字 / 随时可能失效"三段说明原本写在
        // displayName 里，把下拉框和首页胶囊撑爆了；现在名字只写「必应网页版」，
        // 这三段改由说明行承载 —— 它独占一行、宽度不受限，能写完整句子。
        b.tvEngineNote.visibility = if (engine == TranslationEngine.BING_WEB) v else g
        if (engine == TranslationEngine.HYMT_LOCAL) refreshHyMtUi()
    }

    /**
     * 把所有引擎的输入框内容写入偏好。
     *
     * 注意：ASR（语音识别）的三个字段**不在这里** —— 它们属于
     * [AsrSettingsActivity]。「各子页只写自己那一摊」是这次拆分的约定，
     * 避免某一页的保存把别的页正在编辑的内容一起覆盖掉。
     */
    private fun saveEngineConfigs() {
        if (::cloud.isInitialized) {
            App.prefs.apiKey = cloud.etApiKey.text.toString().trim()
            App.prefs.baseUrl = cloud.etBaseUrl.text.toString().trim()
                .ifBlank { "https://api.deepseek.com" }
            App.prefs.model = cloud.etModel.text.toString().trim()
                .ifBlank { EngineModels.DEEPSEEK }
            App.prefs.googleApiKey = cloud.etGoogleKey.text.toString().trim()
            App.prefs.msApiKey = cloud.etMsKey.text.toString().trim()
            App.prefs.msRegion = cloud.etMsRegion.text.toString().trim()
            App.prefs.deeplApiKey = cloud.etDeeplKey.text.toString().trim()
            App.prefs.openaiApiKey = cloud.etOpenAIKey.text.toString().trim()
            App.prefs.openaiBaseUrl = cloud.etOpenAIBaseUrl.text.toString().trim()
                .ifBlank { "https://api.openai.com/v1" }
            App.prefs.openaiModel = cloud.etOpenAIModel.text.toString().trim()
                .ifBlank { EngineModels.OPENAI }
            App.prefs.claudeApiKey = cloud.etClaudeKey.text.toString().trim()
            App.prefs.claudeModel = cloud.etClaudeModel.text.toString().trim()
                .ifBlank { EngineModels.CLAUDE }
            App.prefs.qwenApiKey = cloud.etQwenKey.text.toString().trim()
            App.prefs.qwenVision = cloud.swQwenVision.isChecked
            App.prefs.qwenModel = cloud.etQwenModel.text.toString().trim()
                .ifBlank { EngineModels.QWEN }
            App.prefs.glmApiKey = cloud.etGLMKey.text.toString().trim()
            App.prefs.glmModel = cloud.etGLMModel.text.toString().trim()
                .ifBlank { EngineModels.GLM }
            App.prefs.doubaoApiKey = cloud.etDoubaoKey.text.toString().trim()
            App.prefs.doubaoModel = cloud.etDoubaoModel.text.toString().trim()
            App.prefs.baiduAppId = cloud.etBaiduAppId.text.toString().trim()
            App.prefs.baiduKey = cloud.etBaiduKey.text.toString().trim()
            App.prefs.caiyunToken = cloud.etCaiyunToken.text.toString().trim()
        }
        // 本地模型下拉框在切换时已写入偏好。
    }

    private fun testEngines(engines: List<TranslationEngine>, target: String) {
        val sample = if (target == "en") "早上好，今天天气怎么样？" else "Good morning, how is the weather today?"
        val progress = AlertDialog.Builder(this)
            .setTitle("正在检测翻译引擎")
            .setMessage("准备中…")
            .setNegativeButton("停止", null)
            .show()
        val job = lifecycleScope.launch {
            val slots = Semaphore(3)
            val rows = linkedMapOf<TranslationEngine, String>()
            val results = engines.map { engine ->
                async {
                    slots.withPermit {
                        val start = SystemClock.elapsedRealtime()
                        val result = try {
                            val text = TranslatorFactory.forCheck(engine).translate(sample, target, SOURCE_AUTO).getOrThrow()
                            check(text.isNotBlank()) { "返回空译文" }
                            if (text.trim() == sample) "返回原文，请核对模型和语言" else "✓ ${text.trim().take(160)}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "✗ " + when (e) {
                                is java.io.InterruptedIOException -> "请求超时，请检查网络或稍后重试"
                                is java.net.UnknownHostException -> "无法解析地址，请检查网络与服务地址"
                                else -> e.message?.take(180) ?: e.javaClass.simpleName
                            }
                        }
                        val ms = SystemClock.elapsedRealtime() - start
                        if (isActive && progress.isShowing) {
                            rows[engine] = "${engine.displayName} · ${ms} ms\n$result"
                            progress.setMessage(rows.values.joinToString("\n\n"))
                            progress.setTitle("已检测 ${rows.size}/${engines.size}")
                        }
                    }
                }
            }
            results.awaitAll()
            if (isActive && progress.isShowing) {
                progress.setTitle("检测完成 · ${rows.size} 个引擎")
                progress.getButton(AlertDialog.BUTTON_NEGATIVE).text = "关闭"
            }
        }
        progress.setOnDismissListener { job.cancel() }
    }
}
