package com.hunter.screentranslator.util

/** 游戏对话按识别文本确认，背景动画和末尾的翻页光标不参与比较。 */
internal class GameDialogue {
    private var candidate = emptyList<String>()
    private var since = 0L
    val waiting get() = candidate.isNotEmpty()

    fun reset() {
        candidate = emptyList()
        since = 0L
    }

    // null 表示下一帧再确认；空列表表示当前没有可翻译的台词。
    fun observe(raw: List<String>, now: Long): List<String>? {
        val lines = raw.map { it.trim().trimEnd('▼', '▽', '▶', '▾').trimEnd() }
            .filter { it.any(Char::isLetter) && !stat.matches(it) }
        if (lines.isEmpty() || lines == candidate) {
            reset()
            return lines
        }
        // OCR 个别字不断抖动时允许等长结果通过。仍在增长的打字机文本继续等。
        if (lines.map { it.length } != candidate.map { it.length }) since = now
        else if (now - since >= 1600L) {
            reset()
            return lines
        }
        candidate = lines
        return null
    }

    companion object {
        private val stat = Regex("""(?:HP|MP|SP|EXP|LV|FPS|GOLD|金币|血量|等级)\s*[.:：]?\s*\d[\d,. /%]*""", RegexOption.IGNORE_CASE)
    }
}
