package com.hunter.screentranslator.api

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only the primary Bing lane receives the previous line. Never display an ambiguous split. */
internal class CaptionBing(private val delegate: Translator, private val previous: String) : Translator by delegate {
    override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
        if (text.length in 1..60 && previous != text && previous.length in 1..100 &&
            listOf(previous, text).none { it.contains('\n') || it.contains('\r') }) {
            val answer = delegate.translate("[1] $previous\n[2] $text", targetLang, sourceLang)
            if (answer.isFailure) return answer
            val lines = answer.getOrThrow().trim().lines()
            if (lines.size == 2 && lines[0].startsWith("[1]") && lines[1].startsWith("[2]")) {
                val current = lines[1].removePrefix("[2]").trim()
                if (current.isNotEmpty()) return Result.success(current)
            }
            currentCoroutineContext().ensureActive()
        }
        return delegate.translate(text, targetLang, sourceLang)
    }
}
