package com.hunter.screentranslator.util

import com.hunter.screentranslator.App
import org.json.JSONArray
import org.json.JSONObject

internal object TermLibrary {
    val topics = linkedMapOf("" to "全局", "game" to "游戏对白", "comic" to "漫画", "book" to "文档与小说", "caption" to "视频字幕")
    fun app(pkg: String?) = pkg?.let { "app.$it" }.orEmpty()
    fun raw(id: String) = if (id.isEmpty()) App.prefs.glossaryRaw
        else Experience.store.getString("terms.$id", "").orEmpty()
    fun save(id: String, text: String) {
        if (id.isEmpty()) App.prefs.glossaryRaw = text
        else Experience.store.edit().putString("terms.$id", text.takeIf { it.isNotBlank() }).apply()
    }
    fun merge(local: List<Glossary.Entry>, global: List<Glossary.Entry>) =
        (local + global).distinctBy { it.source.lowercase() }.sortedByDescending { it.source.length }

    fun entries(id: String): List<Glossary.Entry> {
        val global = App.prefs.glossaryEntries()
        return if (id.isEmpty()) global else merge(Glossary.parse(raw(id)), global)
    }

    fun exact(entries: List<Glossary.Entry>, text: String) =
        entries.firstOrNull { it.source.equals(text.trim(), ignoreCase = true) }?.target
}

/** A row must survive the plain-text editor without changing its meaning. */
internal object TermFile {
    const val MAX_BYTES = 512 * 1024
    private fun quote(value: String) = "\"" + value.replace("\"", "\"\"") + "\""
    fun export(entries: List<Glossary.Entry>, json: Boolean): String {
        if (json) return JSONArray().apply {
            entries.forEach { put(JSONObject().put("source", it.source).put("target", it.target)) }
        }.toString(2)
        return "source,target\r\n" + entries.joinToString("\r\n") { quote(it.source) + "," + quote(it.target) }
    }

    private fun csv(line: String): Glossary.Entry {
        val fields = mutableListOf<String>()
        val value = StringBuilder()
        var quoted = false
        var closed = false
        var i = 0
        while (i < line.length) {
            val ch = line[i++]
            when {
                quoted && ch == '"' && line.getOrNull(i) == '"' -> { value.append(ch); i++ }
                quoted && ch == '"' -> { quoted = false; closed = true }
                quoted -> value.append(ch)
                ch == ',' -> { require(fields.isEmpty()); fields.add(value.toString()); value.clear(); closed = false }
                closed -> require(ch.isWhitespace())
                ch == '"' -> { require(value.isBlank()); value.clear(); quoted = true }
                else -> value.append(ch)
            }
        }
        require(!quoted && fields.size == 1)
        return Glossary.Entry(fields.single(), value.toString())
    }

    fun read(text: String): List<Glossary.Entry> {
        val data = text.removePrefix("\uFEFF").trim()
        require(data.toByteArray().size <= MAX_BYTES)
        val rows = if (data.startsWith("[")) {
            val array = JSONArray(data)
            require(array.length() <= Glossary.MAX_ENTRIES)
            List(array.length()) { index ->
                val obj = array.getJSONObject(index)
                Glossary.Entry(obj.get("source") as String, obj.get("target") as String)
            }
        } else data.lineSequence().filter { it.isNotBlank() }.map(::csv)
            .dropWhile { it == Glossary.Entry("source", "target") }.take(Glossary.MAX_ENTRIES + 1).toList()
        require(rows.size in 1..Glossary.MAX_ENTRIES)
        return rows.map { row ->
            val e = Glossary.Entry(row.source.trim(), row.target.trim())
            require(e.source.length in 1..2000 && e.target.length in 1..2000)
            val line = editable(e)
            require('\n' !in line && '\r' !in line && Glossary.parse(line).singleOrNull() == e)
            e
        }
    }

    fun editable(e: Glossary.Entry) = e.source + " => " + e.target
    fun append(raw: String, incoming: List<Glossary.Entry>): String {
        val known = Glossary.parse(raw).mapTo(hashSetOf()) { it.source.lowercase() }
        val new = incoming.filter { known.add(it.source.lowercase()) }
        require(known.size <= Glossary.MAX_ENTRIES)
        val result = (listOf(raw.trimEnd()) + new.map(::editable)).joinToString("\n").trimStart('\n')
        require(Glossary.parse(result).size == known.size)
        return result
    }
}
