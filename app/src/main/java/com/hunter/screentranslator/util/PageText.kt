package com.hunter.screentranslator.util

import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal object PageText {
    suspend fun comicPage(
        lines: List<String>, translator: Translator, from: String, to: String, machine: Boolean
    ): List<String> {
        val skipSame = App.prefs.skipSameLanguage && !(from == "ja" && to == "zh")
        val terms = TermLibrary.entries("comic")
        val fixed = lines.map { line ->
            TranslationMemory.find(line, from, to) ?: TermLibrary.exact(terms, line) ?: line.takeIf {
                it.none(Char::isLetter) || skipSame && ScriptDetector.isAlreadyIn(it, to)
            }
        }
        val translated = ComicDialogue.translate(lines, fixed, machine && from == "ja") { text ->
            withContext(Dispatchers.IO) { translator.translate(text, to, from).getOrThrow() }
        }
        return if (to == "zh" || to == "zh-TW") translated.mapIndexed { i, value ->
            if (fixed[i] != null || value == lines[i]) value else ComicBreaks.chinese(value)
        } else translated
    }

    /** Break prose at sentence/word boundaries, never between a surrogate pair. */
    fun blocks(text: String, limit: Int = 400): List<String> {
        require(limit > 1)
        val result = mutableListOf<String>()
        for (line in text.lineSequence()) {
            val s = line.trim()
            var start = 0
            while (start < s.length) {
                var end = minOf(s.length, start + limit)
                if (end < s.length) {
                    val stop = (end - 1 downTo start + limit / 2).firstOrNull { s[it] in "。！？.!?；; " }
                    if (stop != null) end = stop + 1
                    if (s[end - 1].isHighSurrogate()) end--
                }
                s.substring(start, end).trim().takeIf { it.isNotBlank() }?.let(result::add)
                start = end
            }
        }
        return result
    }

    fun pages(blocks: List<String>, maximum: Int = 1300): List<List<String>> {
        val pages = mutableListOf<MutableList<String>>()
        var size = 0
        for (block in blocks) {
            if (pages.isEmpty() || size + block.length > maximum || pages.last().size >= 40) {
                pages.add(mutableListOf())
                size = 0
            }
            pages.last().add(block)
            size += block.length
        }
        return pages
    }

    suspend fun translate(
        lines: List<String>, translator: Translator, from: String, to: String,
        cache: MutableMap<MemoryKey, String>, batch: Boolean = true,
        comic: Boolean = false, publish: (Int, String) -> Unit = { _, _ -> }
    ): List<String> {
        val terms = TermLibrary.entries(if (comic) "comic" else "book")
        val output = lines.toMutableList()
        val missing = linkedMapOf<String, MutableList<Int>>()
        for ((index, line) in lines.withIndex()) {
            val hit = TranslationMemory.find(line, from, to) ?: TermLibrary.exact(terms, line) ?: cache[MemoryKey(from, to, line)]
            if (hit != null) {
                output[index] = hit
                publish(index, hit)
            }
            else if (line.any(Char::isLetter) && !(App.prefs.skipSameLanguage &&
                    !(comic && from == "ja" && to == "zh") &&
                    ScriptDetector.isAlreadyIn(line, to))) {
                missing.getOrPut(line) { mutableListOf() }.add(index)
            }
        }
        for (chunk in missing.keys.chunked(if (batch) 8 else 1)) {
            coroutineContext.ensureActive()
            translateRegionLines(chunk, { text -> withContext(Dispatchers.IO) { translator.translate(text, to, from) } }) { i, translated ->
                val text = chunk[i]
                if (cache.size >= 400) cache.remove(cache.keys.first())
                cache[MemoryKey(from, to, text)] = translated
                missing.getValue(text).forEach {
                    output[it] = translated
                    publish(it, translated)
                }
            }.also { check(it.none { result -> result.isNullOrBlank() }) { "部分文字翻译失败，请重试" } }
        }
        return output
    }
}
