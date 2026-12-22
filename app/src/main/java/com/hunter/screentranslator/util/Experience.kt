package com.hunter.screentranslator.util

import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.LANG_DISPLAY

internal enum class Scene { DEFAULT, READ, CHAT, MANUAL, BLOCK }

internal data class AppRule(val scene: Scene = Scene.DEFAULT, val target: String = "", val reply: String = "",
                            val engine: String = "") {
    fun encode() = listOf(scene.name, target, reply, engine).joinToString("|")
    companion object {
        fun parse(value: String?): AppRule {
            val parts = value.orEmpty().split('|')
            val scene = Scene.entries.find { it.name == parts.first() } ?: return AppRule()
            fun lang(i: Int) = parts.getOrNull(i)?.takeIf { it in LANG_DISPLAY }.orEmpty()
            val engine = parts.getOrNull(3)?.takeIf { key ->
                com.hunter.screentranslator.api.TranslationEngine.entries.any { it.key == key }
            }.orEmpty()
            return AppRule(scene, lang(1), lang(2), engine)
        }
    }
}

internal object Experience {
    val store by lazy { App.instance.getSharedPreferences("experience_v2", 0) }
    fun rule(pkg: String?) = AppRule.parse(store.getString("rule.$pkg", null))
    fun save(pkg: String, rule: AppRule) {
        store.edit().putString("rule.$pkg", rule.encode()).apply()
    }
    var smartLayout: Boolean
        get() = store.getBoolean("smartLayout", true)
        set(value) { store.edit().putBoolean("smartLayout", value).apply() }
    var contextual: Boolean
        get() = store.getBoolean("contextual", true)
        set(value) { store.edit().putBoolean("contextual", value).apply() }
    var script: Int
        get() = store.getInt("script", 0).coerceIn(0, 4)
        set(value) { store.edit().putInt("script", value).apply() }
    var routing: Int
        get() = store.getInt("routing", 0)
        set(value) { store.edit().putInt("routing", value).apply() }
    var bilingual: Boolean
        get() = store.getBoolean("bilingual", true)
        set(value) { store.edit().putBoolean("bilingual", value).apply() }
    var bottom: Boolean
        get() = store.getBoolean("bottom", true)
        set(value) { store.edit().putBoolean("bottom", value).apply() }
    var deviceSpeech: Boolean
        get() = store.getBoolean("deviceSpeech", false)
        set(value) { store.edit().putBoolean("deviceSpeech", value).apply() }
    var reply: String
        get() = store.getString("reply", "en") ?: "en"
        set(value) { store.edit().putString("reply", value).apply() }
}
