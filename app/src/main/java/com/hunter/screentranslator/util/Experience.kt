package com.hunter.screentranslator.util

import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.LANG_DISPLAY

internal enum class Scene { DEFAULT, READ, CHAT, MANUAL, BLOCK }

internal data class AppRule(val scene: Scene = Scene.DEFAULT, val target: String = "", val reply: String = "",
                            val engine: String = "", val source: String = "",
                            val smart: Boolean? = null, val context: Boolean? = null, val hybrid: Boolean? = null) {
    fun encode() = listOf(scene.name, target, reply, engine, source, smart ?: "", context ?: "", hybrid ?: "").joinToString("|")
    companion object {
        fun parse(value: String?): AppRule {
            val parts = value.orEmpty().split('|')
            val scene = Scene.entries.find { it.name == parts.first() } ?: return AppRule()
            fun lang(i: Int) = parts.getOrNull(i)?.takeIf { it in LANG_DISPLAY }.orEmpty()
            val engine = parts.getOrNull(3)?.takeIf { key ->
                com.hunter.screentranslator.api.TranslationEngine.entries.any { it.key == key }
            }.orEmpty()
            val source = if (parts.getOrNull(4) == "auto") "auto" else lang(4)
            return AppRule(scene, lang(1), lang(2), engine, source,
                parts.getOrNull(5)?.toBooleanStrictOrNull(), parts.getOrNull(6)?.toBooleanStrictOrNull(),
                parts.getOrNull(7)?.toBooleanStrictOrNull())
        }
    }
}

internal object Experience {
    val store by lazy { App.instance.getSharedPreferences("experience_v2", 0) }
    fun rule(pkg: String?) = AppRule.parse(store.getString("rule.$pkg", null))
    fun source(pkg: String?) = rule(pkg).source.ifBlank { App.prefs.sourceLang }
    fun contextFor(pkg: String?) = rule(pkg).context ?: contextual

    fun save(pkg: String, rule: AppRule) {
        store.edit().putString("rule.$pkg", rule.encode()).apply()
    }
    var smartLayout: Boolean
        get() = store.getBoolean("smartLayout", true)
        set(value) { store.edit().putBoolean("smartLayout", value).apply() }
    var hybridReading: Boolean
        get() = store.getBoolean("hybridReading", false)
        set(value) { store.edit().putBoolean("hybridReading", value).apply() }
    var sceneAdaptation: Boolean
        get() = store.getBoolean("sceneAdaptation", true)
        set(value) { store.edit().putBoolean("sceneAdaptation", value).apply() }
    var contextual: Boolean
        get() = store.getBoolean("contextual", true)
        set(value) { store.edit().putBoolean("contextual", value).apply() }
    var script: Int
        get() = store.getInt("script", 0).coerceIn(0, 4)
        set(value) { store.edit().putInt("script", value).apply() }
    var routing: Int
        get() = store.getInt("routing", 0).takeIf { it in 0..4 } ?: 0
        set(value) { store.edit().putInt("routing", value).apply() }
    fun subtitleSource(tiny: Boolean): String {
        val p = com.hunter.screentranslator.App.prefs
        return store.getString("subtitle.from.$tiny", null)
            ?: if (tiny) p.tinyAsrLanguage else p.sourceLang
    }
    val subtitleTarget: String
        get() = store.getString("subtitle.to", null) ?: com.hunter.screentranslator.App.prefs.targetLang
    var subtitleStyle: Int
        get() = store.getInt("subtitle.style", 0).coerceIn(0, 2)
        set(value) { store.edit().putInt("subtitle.style", value).apply() }
    var subtitleSize: Int
        get() = store.getInt("subtitle.size", 1).coerceIn(0, 2)
        set(value) { store.edit().putInt("subtitle.size", value).apply() }
    var bilingual: Boolean
        get() = store.getBoolean("bilingual", true)
        set(value) { store.edit().putBoolean("bilingual", value).apply() }
    var captionContext: Boolean
        get() = store.getBoolean("subtitle.context", false)
        set(value) { store.edit().putBoolean("subtitle.context", value).apply() }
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
