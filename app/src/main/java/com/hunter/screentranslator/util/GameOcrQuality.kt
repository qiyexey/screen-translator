package com.hunter.screentranslator.util

/** Only reconsider a damaged glyph. Never splice text across lines or guess a replacement. */
internal object GameOcrQuality {
    private fun cjk(c: Char) = c in '一'..'鿿' || c in 'ぁ'..'ヿ'
    private const val broken = "�□■¦|"
    private const val ambiguous = "IlOo"

    private fun suspect(s: String, i: Int): Boolean {
        if (s[i] == '�') return true
        if (i == 0 || i == s.lastIndex) return false
        val a = s[i - 1]
        val b = s[i + 1]
        return (s[i] in broken && a.isLetter() && b.isLetter()) ||
            (s[i] in ambiguous && cjk(a) && cjk(b) && s.count(::cjk) >= 4)
    }

    fun penalty(text: String): Int {
        val s = text.filterNot(Char::isWhitespace)
        if (s.length !in 4..96) return 0
        return s.indices.fold(0) { total, i ->
            total + when {
                !suspect(s, i) -> 0
                s[i] in broken -> 3
                else -> 1
            }
        }
    }

    fun choose(original: String, retry: String): String {
        val a = original.filterNot(Char::isWhitespace)
        val b = retry.filterNot(Char::isWhitespace)
        if (a.length != b.length || penalty(retry) >= penalty(original)) return original
        val changed = a.indices.filter { a[it] != b[it] }
        if (changed.size !in 1..2 || changed.any { !suspect(a, it) || !b[it].isLetter() }) return original
        if (changed.any { a[it] in ambiguous && !cjk(b[it]) }) return original
        // Preserve spacing, control codes, spelling and all numbers outside the suspect positions.
        var i = 0
        return buildString {
            for (c in original) append(if (c.isWhitespace()) c else b[i++])
        }
    }
}
