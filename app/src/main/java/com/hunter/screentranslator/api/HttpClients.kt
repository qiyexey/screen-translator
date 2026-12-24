package com.hunter.screentranslator.api

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 共享 OkHttpClient 实例池。
 *
 * 背景（修复 OkHttpClient 泄漏）：
 * 修复前每个翻译引擎各自 `private val client = OkHttpClient.Builder()...build()`，
 * 而 [TranslatorFactory.current] 每次翻译都新建一个引擎实例 —— 于是每次翻译都会
 * 新建一个 OkHttpClient，同时泄漏一个 ConnectionPool（默认 5 空闲连接 / 5 分钟）
 * 和一个 Dispatcher 线程池（默认 64 线程）。语音翻译按分段创建 WhisperClient，
 * 因此它也必须复用同一个底层 client。
 *
 * OkHttp 官方明确要求共享实例：每个 client 应共用连接池与线程池。
 * 这里按"用途"分三个池（超时不同），而不是按引擎分 —— 引擎之间可以安全共用。
 *
 * 注意：用 [OkHttpClient.newBuilder] 派生可以共享同一个连接池与线程池，
 * 因此下面的三个实例实际上共享底层资源，只是超时策略不同。
 */
object HttpClients {

    /** 通用翻译（Google / Microsoft / DeepL / 百度 / 彩云）：请求小、响应快 */
    val standard: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(GameRequest.interceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // callTimeout 是整次调用的总时长上限；readTimeout 只是两次读之间的间隔，
            // 不加 callTimeout 时一个慢速滴流的响应可以无限期挂着。
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // 手机切换 Wi-Fi/4G 后，连接池里的 HTTP/2 连接可能已经"死"了但没被关闭，
            // 复用它发请求会一直等到 read/call 超时，只报一个光秃秃的 "timeout"。
            // 定时 ping 能及早发现死连接并把它踢出连接池。
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    /** LLM（DeepSeek / OpenAI / Claude / 通义 / GLM / 豆包）：生成慢，读超时放宽 */
    val llm: OkHttpClient by lazy {
        standard.newBuilder()
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    /** ASR（Whisper）：要上传较大的音频 body，且转写耗时 */
    val asr: OkHttpClient by lazy {
        standard.newBuilder()
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 模型下载（v1.17.0）：**不限总时长**。
     *
     * 单独一个池的理由与其它池不同：前三个池的 callTimeout 是"防挂死"，
     * 而 1.13GB 的 gguf 走 [llm] 的 90 秒总时长等于必然失败 —— 且失败发生在
     * 下到一半时，用户看到"下载失败"根本联想不到超时设置。
     */
    val download: OkHttpClient by lazy {
        standard.newBuilder()
            // readTimeout 是"两次读之间"的上限（不是总时长）：卡死 30 秒没数据才算断
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            // v1.17.0 实测：ModelScope 的 HTTP/2 流会在下载途中被服务端重置
            //（`HTTP/2 stream 1 reset by server (INTERNAL_ERROR)`，本次发生在只下了 1MB 时），
            // 而同一个 URL 走 HTTP/1.1 就能稳定续传（实测 4.7~7MB/s）。
            // 模型下载是单条串行流，用不上 HTTP/2 的多路复用，所以直接固定到 1.1。
            // （即便被重置也有 HyMtModelStore 的自动重试+续传兜底。）
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .build()
    }
}
