package com.hunter.screentranslator.api

import org.json.JSONObject

internal object EngineModels {
    const val DEEPSEEK = "deepseek-flash"
    const val OPENAI = "gpt-6-luna"
    const val QWEN = "qwen3.7-plus"
    const val GLM = "glm-5.3-flash"
    const val GLM_FREE = "glm-4.7-flash"
    const val CLAUDE = "claude-haiku-5-5"

    // 仅替换原厂地址上的旧默认值。中转服务可能把同名模型映射到自己的部署。
    fun resolve(engine: TranslationEngine, saved: String?, base: String = ""): String {
        val name = saved.orEmpty().trim()
        val url = base.trim().trimEnd('/')
        return when (engine) {
            TranslationEngine.DEEPSEEK -> if (name.isBlank() || (name == "deepseek-chat" &&
                url in setOf("", "https://api.deepseek.com", "https://api.deepseek.com/v1"))) DEEPSEEK else name
            TranslationEngine.OPENAI -> if (name.isBlank() || (name == "gpt-4o-mini" &&
                url in setOf("", "https://api.openai.com", "https://api.openai.com/v1"))) OPENAI else name
            TranslationEngine.CLAUDE -> if (name.isBlank() || name in setOf("claude-3-5-haiku-20241022", "claude-haiku-4-5-20251001")) CLAUDE else name
            TranslationEngine.QWEN -> if (name.isBlank() || name == "qwen-plus") QWEN else name
            TranslationEngine.GLM -> when (name) {
                "" -> GLM
                "glm-4-flash" -> GLM_FREE // 不把已在用免费档的用户自动转到付费模型
                else -> name
            }
            else -> name
        }
    }

    fun acceptsImage(engine: TranslationEngine, model: String): Boolean {
        val id = model.trim().lowercase()
        return when (engine) {
            TranslationEngine.DEEPSEEK -> id !in setOf("deepseek-pro", "deepseek-v4-pro", "deepseek-reasoner")
            TranslationEngine.QWEN -> id !in setOf("qwen-plus", "qwen-turbo", "qwen-max")
            TranslationEngine.GLM -> id !in setOf(GLM_FREE, "glm-4-flash", "glm-4-plus", "glm-4-air")
            TranslationEngine.OPENAI -> !id.startsWith("gpt-3.5") && id !in setOf("gpt-4", "o1-mini", "o3-mini")
            else -> engine.visionCapable
        }
    }

    fun claudeOptions(json: JSONObject, model: String, maxTokens: Int) {
        json.put("model", model).put("max_tokens", maxTokens)
        // 短句、图片和查词仅需译文，避免自适应思考耗尽输出额度。
        if (model == CLAUDE) json.put("thinking", JSONObject().put("type", "disabled"))
    }

    fun chatOptions(json: JSONObject, model: String, imageBudget: Int? = null) {
        val id = model.ifBlank { DEEPSEEK }
        json.put("model", id).put("stream", false)
        val modern = id.startsWith("gpt-5") || id.startsWith("gpt-6")
        if (id == OPENAI) json.put("reasoning_effort", "none")
        if (id == QWEN) json.put("enable_thinking", false)
        // 5.3 Flash 强制思考，官方支持的最低推理档为 low。
        if (id == GLM) json.put("reasoning_effort", "low")
        if (id == DEEPSEEK || id == GLM_FREE) json.put("thinking", JSONObject().put("type", "disabled"))
        if (!modern && id != GLM) json.put("temperature", 0.1)
        if (imageBudget != null) json.put(if (modern) "max_completion_tokens" else "max_tokens", imageBudget)
    }
}
