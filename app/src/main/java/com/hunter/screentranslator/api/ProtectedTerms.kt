package com.hunter.screentranslator.api

import com.hunter.screentranslator.util.Glossary
import com.hunter.screentranslator.util.TermLibrary

/** Keep literal names intact without splitting a paragraph into extra billable requests. */
internal class ProtectedTerms(private val delegate: Translator, private val entries: List<Glossary.Entry>) :
    Translator by delegate {
    private val literals = entries.any { it.source == it.target }

    override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
        TermLibrary.exact(entries, text)?.let { return Result.success(it) }
        if (!literals) return delegate.translate(text, targetLang, sourceLang)
        val saved = mutableListOf<String>()
        var prefix = "QYKEEP"
        while (text.contains(prefix, true)) prefix += "X"
        val masked = Glossary.preReplace(text, entries) { e, original ->
            if (e.source != e.target) original else {
                saved.add(original)
                "$prefix${saved.lastIndex}Q"
            }
        }
        val result = delegate.translate(masked, targetLang, sourceLang)
        if (saved.isEmpty() || result.isFailure) return result
        val seen = mutableSetOf<Int>()
        val restored = Regex("$prefix([0-9]+)Q", RegexOption.IGNORE_CASE).replace(result.getOrThrow()) {
            val i = it.groupValues[1].toIntOrNull()
            if (i == null || i !in saved.indices || !seen.add(i)) return@replace it.value
            saved[i]
        }
        if (seen.size != saved.size || restored.contains(prefix, true))
            return Result.failure(IllegalStateException("翻译引擎未保留指定术语，请重试或切换引擎"))
        return Result.success(restored)
    }
}
