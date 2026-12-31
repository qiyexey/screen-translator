package com.hunter.screentranslator.util

import com.hunter.screentranslator.App

/** User-approved translations are separate from disposable engine caches. */
internal data class MemoryKey(val from: String, val to: String, val original: String, val pkg: String? = null) {
    fun encode() = (pkg?.let { "@$it|" } ?: "") + "$from|$to|${original.trim()}"

    companion object {
        fun parse(key: String): MemoryKey? {
            val pkg = if (key.startsWith('@')) key.substringBefore('|').drop(1) else null
            if (pkg != null && pkg.isBlank()) return null
            val fields = (if (pkg == null) key else key.substringAfter('|')).split('|', limit = 3)
            if (fields.size != 3 || fields.any { it.isBlank() }) return null
            return MemoryKey(fields[0], fields[1], fields[2], pkg)
        }
    }
}

internal object TranslationMemory {
    // Reader page caches are in-memory and have the same process lifetime.
    private val changes = java.util.concurrent.atomic.AtomicLong()
    val revision get() = changes.get()
    private val store by lazy { App.instance.getSharedPreferences("translation_memory", 0) }

    fun find(text: String, from: String, to: String, pkg: String? = null): String? {
        if (text.length > 2000) return null
        val key = MemoryKey(from, to, text, pkg)
        return store.getString(key.encode(), null)
            ?: if (pkg != null) store.getString(key.copy(pkg = null).encode(), null) else null
    }

    fun entries() = store.all.mapNotNull { (key, value) ->
        MemoryKey.parse(key)?.let { it to value.toString() }
    }.sortedBy { it.first.original }

    fun save(key: MemoryKey, value: String, previous: MemoryKey?) {
        val editor = store.edit()
        if (previous != null) editor.remove(previous.encode())
        editor.putString(key.encode(), value.trim()).apply()
        changes.incrementAndGet()
    }

    fun remove(key: MemoryKey) {
        store.edit().remove(key.encode()).apply()
        changes.incrementAndGet()
    }
}
