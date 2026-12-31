package com.hunter.screentranslator.util

import com.hunter.screentranslator.App

internal object ReadingProfiles {
    fun encode(area: ReadingArea) = with(area) {
        listOf(left, top, right, bottom, width, height, exclude).joinToString("|")
    }

    fun decode(raw: String?): ReadingArea? {
        val fields = raw?.split('|') ?: return null
        if (fields.size != 7) return null
        val v = fields.take(6).map { it.toIntOrNull() ?: return null }
        if (v[0] < 0 || v[1] < 0 || v[2] <= v[0] || v[3] <= v[1] ||
            v[2] > v[4] || v[3] > v[5]) return null
        return ReadingArea(v[0], v[1], v[2], v[3], v[4], v[5],
            fields.last().toBooleanStrictOrNull() ?: return null)
    }

    fun area(pkg: String?) = pkg?.let { decode(Experience.store.getString("reader.area.$it", null)) }

    fun saveArea(pkg: String, area: ReadingArea?) {
        Experience.store.edit().putString("reader.area.$pkg", area?.let(::encode)).apply()
    }

    fun configured(pkg: String) = Experience.rule(pkg) != AppRule() ||
        Experience.store.contains("reader.style.$pkg") || area(pkg) != null ||
        Experience.store.contains("terms.app.$pkg")

    fun readiness(pkg: String?): com.hunter.screentranslator.api.EngineReadiness {
        val key = Experience.rule(pkg).engine
        return if (key.isBlank() || Experience.routing == 2) App.prefs.readiness()
        else App.prefs.readiness(com.hunter.screentranslator.api.TranslationEngine.fromKey(key))
    }

    fun engineLabel(pkg: String): String {
        if (Experience.routing == 2) return "仅本地"
        val key = Experience.rule(pkg).engine
        return com.hunter.screentranslator.api.TranslationEngine.entries.find { it.key == key }?.displayName ?: "全局引擎"
    }

    fun choices(): List<String> {
        val prefixes = listOf("rule.", "reader.style.", "reader.area.", "terms.app.")
        return Experience.store.all.keys.mapNotNull { key ->
            prefixes.firstOrNull { key.startsWith(it) }?.let { key.removePrefix(it) }
        }.distinct().filter { it.isNotBlank() && configured(it) && Experience.rule(it).scene != Scene.BLOCK }.sorted()
    }
}
