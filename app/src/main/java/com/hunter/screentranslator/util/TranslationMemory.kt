package com.hunter.screentranslator.util

import com.hunter.screentranslator.App

/** User-approved translations are separate from disposable engine caches. */
internal data class MemoryKey(val from: String, val to: String, val original: String) {
    fun encode() = "$from|$to|${original.trim()}"

    companion object {
        fun parse(key: String): MemoryKey? {
            val fields = key.split('|', limit = 3)
            if (fields.size != 3 || fields.any { it.isBlank() }) return null
            return MemoryKey(fields[0], fields[1], fields[2])
        }
    }
}

internal object TranslationMemory {
    private val store by lazy { App.instance.getSharedPreferences("translation_memory", 0) }

    fun find(text: String, from: String, to: String): String? =
        if (text.length > 2000) null else store.getString(MemoryKey(from, to, text).encode(), null)

    fun entries() = store.all.mapNotNull { (key, value) ->
        MemoryKey.parse(key)?.let { it to value.toString() }
    }.sortedBy { it.first.original }

    fun save(key: MemoryKey, value: String, previous: MemoryKey?) {
        val editor = store.edit()
        if (previous != null) editor.remove(previous.encode())
        editor.putString(key.encode(), value.trim()).apply()
    }

    fun remove(key: MemoryKey) = store.edit().remove(key.encode()).apply()
}
