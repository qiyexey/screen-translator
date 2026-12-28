package com.hunter.screentranslator.util

import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Read archive entries directly. Never unpack paths or resolve remote content. */
internal object EpubBook {
    private fun path(base: String, href: String): String {
        val item = URI(href.replace(" ", "%20"))
        require(!item.isAbsolute && item.authority == null && !item.path.startsWith('/'))
        val parts = mutableListOf<String>()
        for (name in (base.substringBeforeLast('/', "") + "/" + item.path).split('/')) {
            when (name) {
                "", "." -> Unit
                ".." -> { require(parts.isNotEmpty()); parts.removeAt(parts.lastIndex) }
                else -> parts.add(name)
            }
        }
        return parts.joinToString("/")
    }

    fun pages(file: File): List<EpubLeaf> = buildList { read(file, this) }

    fun read(file: File, formatted: MutableList<EpubLeaf>? = null): List<String> = ZipFile(file).use { zip ->
        require(zip.size() <= 10000) { "书中资源过多" }
        var remaining = 12_000_000L
        fun parse(name: String, start: (String, Attributes) -> Unit = { _, _ -> },
                  body: StringBuilder? = null, layout: EpubLayout? = null) {
            val entry = requireNotNull(zip.getEntry(name)) { "书中缺少章节" }
            require(entry.size in 1..2_000_000L && entry.size <= remaining) { "章节过大，请分卷阅读" }
            remaining -= entry.size
            val bytes = ByteArray(entry.size.toInt())
            zip.getInputStream(entry).use { java.io.DataInputStream(it).readFully(bytes) }
            val xml = bytes.toString(Charsets.UTF_8)
            require('\u0000' !in xml && !xml.contains("<!ENTITY", true) &&
                !Regex("""(?i)<!DOCTYPE[^>]*\[""").containsMatchIn(xml)) { "不支持此书的编码或实体声明" }
            val clean = xml.replace(Regex("""(?i)<!DOCTYPE[^>]*>"""), "").replace("&nbsp;", " ")
            var visible = false
            var hidden = 0
            val blocks = setOf("p", "br", "div", "li", "hr", "h1", "h2", "h3", "h4", "section", "tr", "blockquote")
            val skip = setOf("script", "style", "svg", "rt", "rp", "noscript")
            val handler = object : DefaultHandler() {
                override fun resolveEntity(publicId: String?, systemId: String?) =
                    InputSource(ByteArrayInputStream(ByteArray(0)))
                override fun startElement(uri: String, local: String, q: String, attr: Attributes) {
                    val tag = local.ifEmpty { q.substringAfter(':') }
                    start(tag, attr)
                    if (hidden == 0 && (tag !in skip || tag == "style")) layout?.start(tag, attr)
                    if (tag == "body") visible = true
                    if (tag in skip) hidden++
                    if (visible && hidden == 0 && tag in blocks) body?.append('\n')
                }
                override fun endElement(uri: String, local: String, q: String) {
                    val tag = local.ifEmpty { q.substringAfter(':') }
                    if (hidden == 0 || (tag == "style" && hidden == 1)) layout?.end(tag)
                    if (tag == "body") visible = false
                    if (tag in skip) hidden--
                    if (visible && hidden == 0 && tag in blocks) body?.append('\n')
                }
                override fun characters(chars: CharArray, offset: Int, count: Int) {
                    if (visible && hidden == 0) body?.append(chars, offset, count)
                    if (hidden == 0 || !visible) layout?.text(chars, offset, count)
                }
            }
            val reader = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
            reader.entityResolver = handler
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.parse(InputSource(clean.reader()))
        }
        var opf = ""
        parse("META-INF/container.xml", { tag, attr ->
            if (tag == "rootfile" && opf.isEmpty()) opf = path("", attr.getValue("full-path").orEmpty())
        })
        val manifest = mutableMapOf<String, String>()
        val spine = mutableListOf<String>()
        parse(opf, { tag, attr ->
            if (tag == "item" && attr.getValue("media-type") in setOf("application/xhtml+xml", "text/html")) {
                manifest[attr.getValue("id")] = attr.getValue("href")
            }
            if (tag == "itemref" && attr.getValue("linear") != "no") {
                require(spine.size < 1200)
                spine.add(attr.getValue("idref"))
            }
        })
        require(spine.size in 1..1200) { "未找到可阅读的章节或章节过多" }
        val result = mutableListOf<String>()
        var total = 0
        var layoutBytes = 0
        var lineCount = 0
        val cssCache = mutableMapOf<String, String>()
        fun css(name: String): String? {
            cssCache[name]?.let { return it }
            val item = zip.getEntry(name) ?: return null
            if (item.size !in 1..128_000L || item.size > remaining) return null
            remaining -= item.size
            val bytes = ByteArray(item.size.toInt())
            zip.getInputStream(item).use { java.io.DataInputStream(it).readFully(bytes) }
            return bytes.toString(Charsets.UTF_8).also { cssCache[name] = it }
        }
        for (id in spine) {
            val entry = manifest[id] ?: continue
            val body = StringBuilder()
            val chapter = path(opf, entry)
            val layout = formatted?.let { leaves ->
                EpubLayout({ href -> runCatching { path(chapter, href) }.getOrNull() }, ::css) { leaf ->
                    layoutBytes += leaf.template.length + leaf.lines.sumOf { it.length }
                    lineCount += leaf.lines.size
                    require(layoutBytes <= 12_000_000 && leaves.size < 10_000 && lineCount <= 100_000)
                    leaves.add(leaf)
                }
            }
            parse(chapter, body = body, layout = layout)
            for (block in PageText.blocks(body.toString())) {
                total += block.length
                require(total <= 2_000_000 && result.size < 100_000) { "书籍过长，请分卷阅读" }
                if (formatted == null) result.add(block)
            }
        }
        require(if (formatted != null) formatted.isNotEmpty() else result.isNotEmpty()) { "未找到可阅读的正文" }
        result
    }
}
