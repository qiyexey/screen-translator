package com.hunter.screentranslator.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.hunter.screentranslator.util.Glossary
import org.json.JSONArray
import org.json.JSONObject

/**
 * Anthropic Claude Messages API 实现。
 * 接口：POST https://api.anthropic.com/v1/messages
 * 鉴权：x-api-key + anthropic-version: 2023-06-01
 *
 * 设置项：claudeApiKey、claudeModel（默认 Claude Haiku 5.5）
 */
class ClaudeTranslator(
    private val client: OkHttpClient = HttpClients.llm,
    /** v1.29.0 自定义术语表：用到的那几条写进提示词 */
    private val glossary: List<Glossary.Entry> = emptyList(),
    private val tone: String = "",
    private val history: List<Pair<String, String>> = emptyList()
) : Translator, DictionaryLookup {

    /**
     * v1.8.0 图片翻译（Anthropic Messages API 的多模态格式）。
     *
     * 注意：Claude 的结构与 OpenAI **完全不同**，不能照搬：
     * - OpenAI: {"type":"image_url","image_url":{"url":"data:..."}}
     * - Claude: {"type":"image","source":{"type":"base64","media_type":"...","data":"..."}}
     * 图片块要用 `source`，且 media_type 与 data 分开传；混用格式会导致请求被拒。
     */
    override suspend fun translateImage(
        imageBytes: ByteArray,
        mimeType: String,
        targetLang: String,
        hint: String?,
        sourceLang: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(imageBytes.isNotEmpty()) { "图片数据为空" }

            val prefs = com.hunter.screentranslator.App.prefs
            val apiKey = prefs.claudeApiKey.trim()
            require(apiKey.isNotBlank()) { "未配置 Claude API Key" }

            val model = prefs.claudeModel.trim().ifBlank { EngineModels.CLAUDE }
            val targetName = LANG_DISPLAY[targetLang] ?: targetLang
            // v1.20.0：图片通道的源语言说明，拼在基础提示词之外（同 hint 的处理方式）
            val srcNote = srcNoteOf(sourceLang)
            val b64 = android.util.Base64.encodeToString(imageBytes, android.util.Base64.NO_WRAP)

            val body = JSONObject().apply {
                EngineModels.claudeOptions(this, model, 4096)
                put(
                    "system",
                    "你是屏幕翻译引擎。读出用户给的截图里所有可见文字并翻译成【$targetName】。" +
                        "只输出译文，按阅读顺序分行；不要描述画面、不要解释。" +
                        "画面里没有文字时只输出：没有识别到文字" +
                        // v1.29.0：补上括号。原写法里 `if … else A + srcNote` 会把 srcNote 并进
                        // else 分支，没有 hint 时（普通图片翻译）用户指定的源语言说明被整段丢掉
                        (if (hint.isNullOrBlank()) "" else "\n【本次输入的特殊说明】\n$hint") +
                        srcNote + Glossary.promptSectionAll(glossary)
                )
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        // Claude：content 数组里用 source 而非 image_url
                        put("content", JSONArray().apply {
                            put(JSONObject().apply {
                                put("type", "image")
                                put("source", JSONObject().apply {
                                    put("type", "base64")
                                    put("media_type", mimeType)
                                    put("data", b64)
                                })
                            })
                            put(JSONObject().apply {
                                put("type", "text")
                                put("text", "请翻译这张图片里的文字。")
                            })
                        })
                    })
                })
            }.toString()

            val req = Request.Builder()
                .url("https://api.anthropic.com/v1/messages")
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty()
                    throw RuntimeException("HTTP ${resp.code}: ${err.take(300)}")
                }
                val respStr = resp.body?.string() ?: throw RuntimeException("空响应")
                val content = JSONObject(respStr).getJSONArray("content")
                val sb = StringBuilder()
                for (i in 0 until content.length()) {
                    val item = content.getJSONObject(i)
                    if (item.optString("type") == "text") sb.append(item.getString("text"))
                }
                val out = sb.toString().trim()
                if (out.isEmpty()) throw RuntimeException("模型没有返回译文")
                out
            }
        }
    }

    override suspend fun translate(
        text: String,
        targetLang: String,
        sourceLang: String
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (text.isBlank()) return@runCatching ""

                val prefs = com.hunter.screentranslator.App.prefs
                val apiKey = prefs.claudeApiKey.trim()
                require(apiKey.isNotBlank()) { "未配置 Claude API Key" }

                val model = prefs.claudeModel.trim().ifBlank { EngineModels.CLAUDE }
                val targetName = LANG_DISPLAY[targetLang] ?: targetLang

                // v1.20.0：源语言从写死的「自动识别源语言」改成按选项生成
                val srcHint = if (sourceLang == SOURCE_AUTO) {
                    "自动识别源语言"
                } else {
                    "原文语言是 ${LANG_DISPLAY[sourceLang] ?: sourceLang}，请直接按该语言理解"
                }

                val body = JSONObject().apply {
                    EngineModels.claudeOptions(this, model, 4096)
                    put("system", "你是实时屏幕翻译引擎。把用户给你的文字翻译成【$targetName】（$srcHint）。只输出译文本身，保留换行结构，不要任何解释。" +
                        tone + (if (history.isEmpty()) "" else "\n前文只供理解指代和统一译名，术语表优先。仅翻译最后一条用户消息。") +
                            Glossary.promptSection(text, glossary))
                    put("messages", JSONArray().apply {
                        addGameHistory(history)
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", text)
                        })
                    })
                }.toString()

                val req = Request.Builder()
                    .url("https://api.anthropic.com/v1/messages")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val err = resp.body?.string().orEmpty()
                        throw RuntimeException("HTTP ${resp.code}: ${err.take(300)}")
                    }
                    val respStr = resp.body?.string()
                        ?: throw RuntimeException("空响应")

                    // {"content":[{"type":"text","text":"..."}]}
                    val content = JSONObject(respStr).getJSONArray("content")
                    val sb = StringBuilder()
                    for (i in 0 until content.length()) {
                        val item = content.getJSONObject(i)
                        if (item.optString("type") == "text") {
                            sb.append(item.getString("text"))
                        }
                    }
                    sb.toString().trim().ifBlank { throw RuntimeException("模型没有返回译文") }
                }
            }
        }

    /** v1.29.0 单词查词：同一个 messages 接口，换一段要求只回 JSON 的提示词 */
    override suspend fun lookup(word: String, targetLang: String, sourceLang: String): Result<DictEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val prefs = com.hunter.screentranslator.App.prefs
                val apiKey = prefs.claudeApiKey.trim()
                require(apiKey.isNotBlank()) { "未配置 Claude API Key" }
                val model = prefs.claudeModel.trim().ifBlank { EngineModels.CLAUDE }
                val targetName = LANG_DISPLAY[targetLang] ?: targetLang
                val srcNote = if (sourceLang == SOURCE_AUTO) "" else "\n这个词是 ${LANG_DISPLAY[sourceLang] ?: sourceLang}。"
                val body = JSONObject().apply {
                    EngineModels.claudeOptions(this, model, 1024)
                    put("system", DictEntry.prompt(targetName) + srcNote)
                    put("messages", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", word.trim())
                        })
                    })
                }.toString()
                val req = Request.Builder()
                    .url("https://api.anthropic.com/v1/messages")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                val text = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw RuntimeException("HTTP ${resp.code}: ${resp.body?.string().orEmpty().take(300)}")
                    }
                    val content = JSONObject(resp.body?.string() ?: throw RuntimeException("空响应"))
                        .getJSONArray("content")
                    (0 until content.length())
                        .map { content.getJSONObject(it) }
                        .filter { it.optString("type") == "text" }
                        .joinToString("") { it.getString("text") }
                }
                DictEntry.parseAiJson(text, word.trim())
            }
        }

    /**
     * 图片通道的源语言追加说明；[SOURCE_AUTO] 时返回空串（保持"自动识别"行为）。
     *
     * 返回的字符串以 `\n` 开头，直接拼在 system 提示词末尾即可。
     */
    private fun srcNoteOf(sourceLang: String): String =
        if (sourceLang == SOURCE_AUTO) {
            ""
        } else {
            val name = LANG_DISPLAY[sourceLang] ?: sourceLang
            "\n【画面文字的语言】\n画面里的文字是 $name，请直接按 $name 理解，不要自行判断语种。"
        }
}
