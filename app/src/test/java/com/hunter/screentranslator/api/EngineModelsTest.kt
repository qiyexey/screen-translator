package com.hunter.screentranslator.api

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EngineModelsTest {
    @Test fun migrateOnlyLegacyDefaultsOnOfficialEndpoints() {
        assertEquals("deepseek-flash", EngineModels.resolve(TranslationEngine.DEEPSEEK, "deepseek-chat", "https://api.deepseek.com/"))
        assertEquals("gpt-6-luna", EngineModels.resolve(TranslationEngine.OPENAI, "gpt-4o-mini", "https://api.openai.com/v1"))
        assertEquals("claude-haiku-5-5", EngineModels.resolve(TranslationEngine.CLAUDE, "claude-3-5-haiku-20241022"))
        assertEquals("custom", EngineModels.resolve(TranslationEngine.CLAUDE, "custom"))
        assertEquals("deepseek-chat", EngineModels.resolve(TranslationEngine.DEEPSEEK, "deepseek-chat", "https://example.com/v1"))
        assertEquals("gpt-4o-mini", EngineModels.resolve(TranslationEngine.OPENAI, "gpt-4o-mini", "https://example.com/v1"))
    }

    @Test fun haikuDefaultMigratesButCustomModelStays() {
        val engine = TranslationEngine.CLAUDE
        for (previous in listOf(null, "", "claude-haiku-4-5-20251001", "claude-3-5-haiku-20241022")) {
            assertEquals("claude-haiku-5-5", EngineModels.resolve(engine, previous))
        }
        assertEquals("claude-sonnet-5-5", EngineModels.resolve(engine, "claude-sonnet-5-5"))
    }

    @Test fun haikuShortRequestsReserveOutputForTranslation() {
        for (budget in listOf(1024, 4096)) {
            val body = JSONObject()
            EngineModels.claudeOptions(body, EngineModels.CLAUDE, budget)
            assertEquals("claude-haiku-5-5", body.getString("model"))
            assertEquals(budget, body.getInt("max_tokens"))
            assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        }
        val other = JSONObject()
        EngineModels.claudeOptions(other, "claude-sonnet-5-5", 4096)
        assertFalse(other.has("thinking"))
    }

    @Test fun knownTextOnlyModelsUseOcr() {
        assertFalse(EngineModels.acceptsImage(TranslationEngine.DEEPSEEK, "deepseek-pro"))
        assertTrue(EngineModels.acceptsImage(TranslationEngine.DEEPSEEK, "deepseek-flash"))
        assertFalse(EngineModels.acceptsImage(TranslationEngine.GLM, "glm-4-flash"))
        assertFalse(EngineModels.acceptsImage(TranslationEngine.QWEN, "qwen-plus"))
        assertTrue(EngineModels.acceptsImage(TranslationEngine.QWEN, "qwen-vl-plus"))
        assertFalse(EngineModels.acceptsImage(TranslationEngine.BING_WEB, ""))
    }

    @Test fun openAiUsesNewOutputBudget() {
        val body = JSONObject()
        EngineModels.chatOptions(body, EngineModels.OPENAI, 4096)
        assertEquals(4096, body.getInt("max_completion_tokens"))
        assertEquals("none", body.getString("reasoning_effort"))
        assertFalse(body.has("temperature"))
        assertFalse(body.has("max_tokens"))
    }

    @Test fun deepSeekAndCompatibleOptionsRemainSeparate() {
        val deep = JSONObject()
        EngineModels.chatOptions(deep, EngineModels.DEEPSEEK)
        assertEquals("disabled", deep.getJSONObject("thinking").getString("type"))
        val compatible = JSONObject()
        EngineModels.chatOptions(compatible, "custom", 512)
        assertEquals(512, compatible.getInt("max_tokens"))
        assertFalse(compatible.has("thinking"))
    }

    @Test fun upgradeCloudDefaultsWithoutBillingOldFreeUsers() {
        assertEquals("qwen3.7-plus", EngineModels.resolve(TranslationEngine.QWEN, "qwen-plus"))
        assertEquals("qwen3.7-plus", EngineModels.resolve(TranslationEngine.QWEN, null))
        assertEquals("glm-5.3-flash", EngineModels.resolve(TranslationEngine.GLM, null))
        assertEquals("glm-4.7-flash", EngineModels.resolve(TranslationEngine.GLM, "glm-4-flash"))
        assertEquals("my-model", EngineModels.resolve(TranslationEngine.GLM, "my-model"))
        assertEquals("qwen-vl-plus", EngineModels.resolve(TranslationEngine.QWEN, "qwen-vl-plus"))
        assertTrue(EngineModels.acceptsImage(TranslationEngine.GLM, EngineModels.GLM))
        assertTrue(EngineModels.acceptsImage(TranslationEngine.QWEN, EngineModels.QWEN))
        assertFalse(EngineModels.acceptsImage(TranslationEngine.GLM, EngineModels.GLM_FREE))
    }

    @Test fun cloudRequestOptionsUseEachProvidersThinkingMode() {
        val qwen = JSONObject()
        EngineModels.chatOptions(qwen, EngineModels.QWEN)
        assertFalse(qwen.getBoolean("enable_thinking"))
        val glm = JSONObject()
        EngineModels.chatOptions(glm, EngineModels.GLM, 4096)
        assertEquals("low", glm.getString("reasoning_effort"))
        assertFalse(glm.has("thinking"))
        assertEquals(4096, glm.getInt("max_tokens"))
        val free = JSONObject()
        EngineModels.chatOptions(free, EngineModels.GLM_FREE)
        assertEquals("disabled", free.getJSONObject("thinking").getString("type"))
    }
}
