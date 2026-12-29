package com.hunter.screentranslator.util

/** Decide from the visible page, not from a list of social app package names. */
internal enum class ReadingScene {
    GENERAL, ARTICLE, CHAT, GAME, PICTURE;

    companion object {
        fun detect(
            rows: List<RegionText>, images: List<RegionText>, width: Int, height: Int,
            game: Boolean, editor: Boolean, chatRule: Boolean
        ): ReadingScene {
            if (chatRule) return CHAT
            if (game) return GAME
            if (width <= 0 || height <= 0) return GENERAL
            val messages = rows.filter {
                it.right - it.left in width / 7..width * 4 / 5 &&
                    it.text.count(Char::isLetter) >= 2 && !metadata(it.text)
            }.sortedBy { it.top }
            if (editor && messages.size >= 2 && messages.zipWithNext().any { (a, b) ->
                    a.bottom <= b.top && ((left(a, width) && right(b, width)) || (right(a, width) && left(b, width)))
                }) return CHAT
            val prose = rows.count { it.right - it.left >= width * .58 && it.text.length >= 60 }
            if (prose >= 2 || rows.any { it.text.length >= 200 && it.right - it.left >= width * .65 }) return ARTICLE
            if (images.any { (it.right - it.left) >= width * .65 &&
                    it.bottom - it.top >= height * .45 }) return PICTURE
            return GENERAL
        }

        private fun left(r: RegionText, w: Int) = r.left < w * .23 && r.right < w * .8
        private fun right(r: RegionText, w: Int) = r.right > w * .8 && r.left > w * .23
        private val stamp = Regex("""(?i)^(?:(?:today|yesterday|今天|昨天|昨日|今日)\s*)?(?:[01]?\d|2[0-3]):[0-5]\d(?:\s*[ap]m)?$""")
        private val handle = Regex("""^[@＠][\p{L}\p{N}._-]+$""")
        fun metadata(text: String) = stamp.matches(text.trim()) || handle.matches(text.trim())
    }

    fun acceptsPicture(r: RegionText, width: Int, height: Int): Boolean {
        val w = r.right - r.left
        val h = r.bottom - r.top
        return when (this) {
            CHAT -> w >= width / 4 && h >= height / 16
            ARTICLE -> w >= width / 3 && h >= height / 16
            else -> true
        }
    }

    fun keepChatRow(r: RegionText, width: Int, avatars: List<RegionText>): Boolean {
        if (this != CHAT) return true
        if (metadata(r.text)) return false
        if (r.text.length > 32 || r.right - r.left > width * .42 ||
            r.text.any { it in "!?！？。…，," } || r.text.endsWith('.')) return true
        // Only suppress a narrow name aligned to the top of an adjacent avatar.
        return avatars.none { a ->
            val side = a.right - a.left
            val h = a.bottom - a.top
            side in width / 20..width / 6 && h in side * 3 / 4..side * 5 / 4 &&
                r.bottom - r.top <= h / 2 && kotlin.math.abs(r.top - a.top) <= h / 5 &&
                (r.left - a.right in 0..side / 2 || a.left - r.right in 0..side / 2)
        }
    }
}
