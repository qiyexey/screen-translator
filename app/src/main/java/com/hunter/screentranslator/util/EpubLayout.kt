package com.hunter.screentranslator.util

import org.xml.sax.Attributes

/** Both languages use the same inert template. Translated text never becomes markup. */
internal data class EpubLeaf(
    val template: String,
    val lines: List<String>,
    val css: String,
    val images: List<String>
) {
    /** Preserve paragraph and cell boundaries without parsing translated text as markup. */
    fun plainText(values: List<String>): String {
        require(values.size == lines.size)
        val body = TAG.replace(template) {
            when (it.groupValues[1]) {
                "td", "th" -> if (it.value.startsWith("</")) "\t" else ""
                "p", "div", "section", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr",
                "br", "hr", "blockquote", "pre", "figcaption", "caption", "dt", "dd", "center" -> "\n"
                else -> ""
            }
        }
        return SLOT.replace(body) { values[it.groupValues[2].toInt()] }
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    fun html(values: List<String>, pictures: Map<String, String> = emptyMap()): String {
        require(values.size == lines.size)
        val body = SLOT.replace(template) { match ->
            val index = match.groupValues[2].toInt()
            if (match.groupValues[1] == "i") pictures[images[index]].orEmpty()
            else escape(values[index])
        }
        return """<!doctype html><html><head><meta charset="utf-8">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:6%;line-height:1.65;overflow-wrap:anywhere}
            img{max-width:100%;height:auto}table{max-width:100%;border-collapse:collapse}
            ${css.replace("<", "\\3c ")}
            </style></head>$body</html>"""
    }

    companion object {
        private val TAG = Regex("</?([a-z0-9]+)[^>]*>")
        private val SLOT = Regex("\u0000([it])(\\d+)\u0000")
        fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;")
    }
}

/** Build only allowed elements, closing and reopening ancestors across logical page breaks. */
internal class EpubLayout(
    private val resolve: (String) -> String?,
    private val stylesheet: (String) -> String?,
    private val emit: (EpubLeaf) -> Unit
) {
    private val tags = mutableListOf<Pair<String, String>>()
    private val markup = StringBuilder()
    private val words = StringBuilder()
    private val styles = StringBuilder()
    private val lines = mutableListOf<String>()
    private val images = mutableListOf<String>()
    private var body = false
    private var styling = false
    private var length = 0
    private var css = ""

    fun start(tag: String, attr: Attributes) {
        if (!body) {
            when (tag) {
                "style" -> styling = true
                "link" -> if (attr.getValue("rel").equals("stylesheet", true) && styles.length < MAX_CSS) {
                    attr.getValue("href")?.let(resolve)?.let(stylesheet)?.let { styles.append(it).append('\n') }
                }
                "body" -> {
                    body = true
                    css = styles.take(MAX_CSS).toString()
                }
            }
            if (!body) return
        }
        if (tag !in TAGS) return
        flush()
        if (tag in BLOCK && (length > 1050 || lines.size >= 32 || images.size >= 6)) finishPage()
        val attrs = buildString {
            for (key in ATTRS) {
                val value = attr.getValue(key) ?: continue
                append(" $key=\"${EpubLeaf.escape(value.take(1024))}\"")
            }
        }
        if (tag == "img") {
            val src = attr.getValue("src")?.let(resolve) ?: return
            if (images.size >= 20) finishPage()
            markup.append("<img$attrs src=\"\u0000i${images.size}\u0000\">")
            images += src
        } else {
            val open = "<$tag$attrs>"
            markup.append(open)
            if (tag != "br" && tag != "hr") {
                require(tags.size < 64)
                tags += tag to open
            }
        }
    }

    fun text(chars: CharArray, offset: Int, count: Int) {
        if (body) words.append(chars, offset, count)
        else if (styling && styles.length < MAX_CSS) styles.append(chars, offset, count)
    }

    fun end(tag: String) {
        if (tag == "style") {
            styling = false
            styles.append('\n')
        }
        if (!body || tag !in TAGS || tags.lastOrNull()?.first != tag) return
        flush()
        if (tag == "body") {
            finishPage()
            body = false
        } else markup.append("</$tag>")
        tags.removeAt(tags.lastIndex)
    }

    private fun flush() {
        if (words.isEmpty()) return
        val raw = words.toString()
        words.clear()
        val value = if (tags.any { it.first == "pre" }) raw else SPACE.replace(raw, " ")
        var offset = 0
        for (part in PageText.blocks(value)) {
            val start = value.indexOf(part, offset)
            markup.append(value, offset, start)
            if (length + part.length > 1500 || lines.size >= 48) finishPage()
            markup.append("\u0000t${lines.size}\u0000")
            lines += part
            length += part.length
            offset = start + part.length
        }
        markup.append(value, offset, value.length)
    }

    private fun finishPage() {
        if (lines.isEmpty() && images.isEmpty()) return
        for ((tag, _) in tags.asReversed()) markup.append("</$tag>")
        emit(EpubLeaf(markup.toString(), lines.toList(), css, images.toList()))
        markup.clear()
        lines.clear()
        images.clear()
        length = 0
        for ((_, open) in tags) markup.append(open)
    }

    private companion object {
        const val MAX_CSS = 128_000
        val SPACE = Regex("\\s+")
        val BLOCK = setOf("p","div","section","article","aside","header","footer","blockquote","li",
            "h1","h2","h3","h4","h5","h6","figure","table","tr","pre","hr","ul","ol")
        val TAGS = BLOCK + setOf("body","b","strong","small","em","i","u","span","br","s","sup","sub",
            "code","center","img","figcaption","thead","tbody","tfoot","th","td","caption","dl","dd","dt")
        val ATTRS = listOf("class","id","style","align","dir","colspan","rowspan","width","height","start","border")
    }
}
