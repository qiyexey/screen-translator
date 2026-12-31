package com.hunter.screentranslator.api

import android.content.Context
import androidx.annotation.Keep
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

@Keep
internal object TinyAsrNative {
    val available by lazy {
        try { System.loadLibrary("tinyasr-jni"); true } catch (_: LinkageError) { false }
    }
    external fun load(model: String, vad: String): Long
    external fun transcribe(handle: Long, pcm: ByteArray, language: String): ByteArray
    external fun free(handle: Long)
}

internal object TinyAsr {
    private const val REV = "c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
    private const val VAD = "silero_vad.onnx"
    private val packs = linkedMapOf(
        "zh" to "zh", "zh-TW" to "zh", "en" to "en-ru-uk", "ja" to "ja",
        "ko" to "ko", "fr" to "fr-de", "de" to "fr-de", "es" to "en-es-it-pt",
        "ru" to "en-ru-uk", "vi" to "vi", "th" to "th-lo", "id" to "id-ms", "ar" to "ar"
    )
    val languages = packs.keys.toList()
    fun model(code: String) = packs.getValue(code) + ".tzf"
    private fun nativeCode(code: String) = when (code) {
        "zh" -> "zh-Hans"
        "zh-TW" -> "zh-Hant"
        else -> code
    }

    // Compressed lengths and Git blob IDs from the pinned upstream tree.
    private data class Asset(val bytes: Int, val blob: String)
    private val assets = mapOf(
        "ar.tzf" to Asset(31288207, "e5b5af55e1ffcb6a8810ac80c3f84070c519e02d"),
        "en-es-it-pt.tzf" to Asset(32201841, "fa7fd4dd5521159511303a93b307cef17dfbd7b7"),
        "en-ru-uk.tzf" to Asset(33400935, "b3c9fc7d8f0270eaeae847dfb85d43e81450308f"),
        "fr-de.tzf" to Asset(32274593, "12ade73014b8d33d2b7b12fa23b8e8fd5e9180e0"),
        "id-ms.tzf" to Asset(31307751, "e62b09365ba24bfeb475a8704dd6c37104669bf6"),
        "ja.tzf" to Asset(38764152, "72c82e4d2acc91d8a00adabec8f50d2e7c1266e4"),
        "ko.tzf" to Asset(37771646, "f9bdfb76ffc02fc10a2ae16b1b759f62f5679b08"),
        "silero_vad.onnx" to Asset(1936861, "a7c248644718ed29544de783889463a292995045"),
        "th-lo.tzf" to Asset(36804890, "63c26a1290c918b402e7cb198f3a9e934bc73ff5"),
        "vi.tzf" to Asset(36794081, "eeb9ddeb0ea627bf6e808eb1381d3c5a2d6fd790"),
        "zh.tzf" to Asset(37248441, "ba43ae0609a817720c61a403bf7f7dd3039740b4")
    )
    private fun file(context: Context, name: String) = File(context.noBackupFilesDir, "tinyasr/$REV/$name")
    private fun metadata(context: Context) = context.getSharedPreferences("tinyasr.$REV", Context.MODE_PRIVATE)
    private fun required(code: String) = listOf(VAD, model(code))
    fun repairBytes(code: String) = required(code).sumOf { assets.getValue(it).bytes }
    private fun missing(context: Context, code: String): List<String> {
        val info = metadata(context)
        if (info.getBoolean("failed.${model(code)}", false)) return required(code)
        return required(code).filter { name ->
            val size = file(context, name).length()
            size <= 0 || info.getLong(name, size) != size
        }
    }
    fun remaining(context: Context, code: String) = missing(context, code).sumOf { assets.getValue(it).bytes }
    fun ready(context: Context, code: String) =
        code in packs && remaining(context, code) == 0 && TinyAsrNative.available

    private val downloads = Mutex()
    private val client by lazy {
        OkHttpClient.Builder().readTimeout(45, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES).build()
    }

    suspend fun download(context: Context, code: String, repair: Boolean = false, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        downloads.withLock {
            check(TinyAsrNative.available) { "无法加载 TinyASR 运行库" }
            val files = if (repair) required(code) else missing(context, code)
            val total = files.sumOf { assets.getValue(it).bytes }
            var done = 0
            for (name in files) {
                val target = file(context, name)
                val dir = checkNotNull(target.parentFile)
                check(dir.isDirectory || dir.mkdirs()) { "无法创建模型目录" }
                val temp = File.createTempFile("tiny-", ".part", dir)
                try {
                    val asset = assets.getValue(name)
                    val request = Request.Builder().url("https://raw.githubusercontent.com/dkaraush/tinyasr/$REV/models/$name.gz")
                        .header("Accept-Encoding", "identity").build()
                    client.newCall(request).execute().use { response ->
                        check(response.isSuccessful) { "HTTP ${response.code}" }
                        val input = checkNotNull(response.body).byteStream()
                        val digest = MessageDigest.getInstance("SHA-1")
                        digest.update("blob ${asset.bytes}\u0000".toByteArray())
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(65536)
                            var count = 0
                            var last = -1
                            while (true) {
                                ensureActive()
                                val n = input.read(buffer)
                                if (n == -1) break
                                count += n
                                check(count <= asset.bytes) { "下载大小异常" }
                                digest.update(buffer, 0, n)
                                output.write(buffer, 0, n)
                                val percent = ((done + count) * 99L / total).toInt()
                                if (percent != last) {
                                    last = percent
                                    withContext(Dispatchers.Main) { progress(percent) }
                                }
                            }
                            check(count == asset.bytes && digest.digest().joinToString("") { "%02x".format(it) } == asset.blob) {
                                "文件校验失败，请重试"
                            }
                        }
                    }
                    val unpacked = File.createTempFile("tiny-", ".tmp", dir)
                    try {
                        GZIPInputStream(temp.inputStream().buffered()).use { input ->
                            unpacked.outputStream().use { output -> input.copyTo(output, 65536) }
                        }
                        ensureActive()
                        inference.withLock {
                            val size = unpacked.length()
                            check(size > 0 && unpacked.renameTo(target)) { "模型保存失败" }
                            metadata(context).edit().putLong(name, size).apply()
                            if (name == VAD || name == loaded) release()
                        }
                    } finally { unpacked.delete() }
                    done += asset.bytes
                } finally { temp.delete() }
            }
            if (files.containsAll(required(code))) metadata(context).edit().remove("failed.${model(code)}").apply()
        }
    }

    // One native session across voice and captions. Never free during inference.
    private val inference = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var expiry: Job? = null
    private var loaded = ""
    private var handle = 0L
    private fun release() {
        if (handle != 0L) TinyAsrNative.free(handle)
        handle = 0L
    }

    suspend fun warmUp(context: Context, code: String) = withModel(context, code) { Unit }

    suspend fun recognize(context: Context, code: String, pcm: ByteArray): String = withModel(context, code) {
        text(TinyAsrNative.transcribe(it, pcm, nativeCode(code)).decodeToString())
    }

    private suspend fun <T> withModel(context: Context, code: String, block: (Long) -> T): T = withContext(Dispatchers.IO) {
        inference.withLock {
            check(ready(context, code)) { "请先下载对应语言的听写模型" }
            expiry?.cancel()
            if (handle == 0L || loaded != model(code)) {
                release()
                loaded = model(code)
                handle = TinyAsrNative.load(file(context, loaded).absolutePath, file(context, VAD).absolutePath)
                if (handle == 0L) {
                    metadata(context).edit().putBoolean("failed.$loaded", true).apply()
                    error("听写模型加载失败，请在语音设置中重新下载")
                }
            }
            try {
                ensureActive()
                block(handle)
            } finally {
                expiry = scope.launch {
                    delay(60_000)
                    inference.withLock { release() }
                }
            }
        }
    }

    fun text(json: String): String = buildString {
        val groups = JSONArray(json)
        for (i in 0 until groups.length()) {
            val words = groups.getJSONArray(i)
            for (j in 0 until words.length()) {
                val word = words.getJSONObject(j)
                val token = word.getString("text")
                if (token.isBlank()) continue
                if (isNotEmpty() && !last().isWhitespace() && !token.first().isWhitespace() && !word.optBoolean("join")) append(' ')
                append(token)
            }
        }
    }.trim()
}
