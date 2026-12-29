package com.hunter.screentranslator.util

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ReadingBookTest {
    private fun book(link: String = "../Text/first%20page.xhtml", chapter: String = """
        <!DOCTYPE html><html><head><title>Skip</title></head>
        <body><p>First <b>line</b>.</p><script>Skip</script><p>山<rt>やま</rt>川</p></body></html>
    """.trimIndent(), layout: MutableList<EpubLeaf>? = null): List<String> {
        val file = File.createTempFile("book-", ".epub")
        return try {
            ZipOutputStream(file.outputStream()).use { stream ->
                fun entry(path: String, text: String) {
                    stream.putNextEntry(ZipEntry(path))
                    stream.write(text.toByteArray())
                    stream.closeEntry()
                }
                entry("META-INF/container.xml",
                    """<container><rootfiles><rootfile full-path="OPS/Book/root.opf"/></rootfiles></container>""")
                entry("OPS/Book/root.opf", """
                    <package xmlns="http://www.idpf.org/2007/opf"><manifest>
                    <item id="b" href="2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="a" href="$link" media-type="application/xhtml+xml"/>
                    </manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""".trimIndent())
                entry("OPS/style.css", "h1{color:teal}")
                entry("OPS/Book/2.xhtml", "<html><body>Last</body></html>")
                entry("OPS/Text/first page.xhtml", chapter)
            }
            EpubBook.read(file, layout)
        } finally { file.delete() }
    }

    @Test fun longBookRetainsEveryParagraphWhenPagingBackAndForth() {
        val pages = mutableListOf<EpubLeaf>()
        val paragraphs = List(2400) { "Paragraph $it " + "reading ".repeat(23) + "done." }
        book(chapter = paragraphs.joinToString("", "<html><body>", "</body></html>") { "<p>$it</p>" },
            layout = pages)
        assertTrue(pages.size > 300)
        assertEquals(paragraphs + "Last", pages.flatMap { it.lines })
        val cached = LinkedHashMap<Int, String>(24, .75f, true)
        for (index in pages.indices + pages.indices.reversed()) {
            val leaf = pages[index]
            val rendered = cached.getOrPut(index) { leaf.html(leaf.lines, emptyMap()) }
            trimDocumentPages(cached, index, 20, 2_000_000) { it.length * 2L }
            assertTrue(rendered.contains(leaf.lines.first()))
            assertTrue(cached.size <= 20)
        }
    }

    @Test fun spineOrderAndNestedText() {
        assertEquals(listOf("First line.", "山川", "Last"), book())
    }

    @Test fun externalEntriesAndEntitiesAreNotLoaded() {
        assertTrue(runCatching { book("https://example.org/chapter") }.isFailure)
        assertTrue(runCatching { book("../../../first.xhtml") }.isFailure)
        assertTrue(runCatching { book(chapter = """<!DOCTYPE html [<!ENTITY x "test">]><html><body>&x;</body></html>""") }.isFailure)
    }

    @Test fun blocksPreserveSurrogatePairsAndPageOrder() {
        val value = "a".repeat(399) + "🚢" + "b".repeat(1800)
        val pieces = PageText.blocks(value)
        assertTrue(pieces.all { it.length <= 400 && !it.last().isHighSurrogate() })
        val pages = PageText.pages(pieces)
        assertEquals(value, pages.flatten().joinToString(""))
        assertTrue(pages.all { page -> page.sumOf { it.length } <= 1300 })
        assertEquals(3, PageText.pages(List(81) { "word" }).size)
    }

    @Test fun selectedAreaIgnoresMotionOutsideAndScalesInward() {
        val area = ReadingArea(21, 21, 81, 81, 100, 100, false)
        assertEquals(RegionText("", 11, 11, 40, 40), area.scaled(50, 50))
        fun probe(changed: IntRange, exclude: Boolean = false) =
            ReadingProbe.columns(100, 100, area.copy(exclude = exclude)) { x ->
                IntArray(100) { if (x in changed && it in 30..60) -1 else 0 }
            }
        val base = probe(IntRange.EMPTY)
        assertFalse(base.differs(probe(0..19)))
        assertTrue(base.differs(probe(30..60)))
        val excluded = probe(IntRange.EMPTY, true)
        assertFalse(excluded.differs(probe(30..60, true)))
        assertTrue(excluded.differs(probe(0..19, true)))
    }

    @Test fun photoSamplingKeepsNarrowImagesAndBoundsLargeOnes() {
        assertEquals(1, photoSample(1024, 4000))
        assertEquals(2, photoSample(4000, 3000))
        assertEquals(4, photoSample(8000, 6000))
        assertEquals(4, photoSample(512, 16000))
        assertTrue(runCatching { photoSample(-1, 100) }.isFailure)
    }

    @Test fun originalAndTranslatedPagesShareStyleTableAndImage() {
        val pages = mutableListOf<EpubLeaf>()
        book(chapter = """<html><head><link rel="stylesheet" href="../style.css"/>
            <style>.chapter{text-align:center}</style></head><body>
            <h1 class="chapter">Lake</h1><img src="../art/pic%201.jpg"/>
            <table><tr><td colspan="2">Ferry</td></tr></table></body></html>""", layout = pages)
        assertEquals(2, pages.size)
        val leaf = pages.first()
        assertEquals(listOf("Lake", "Ferry"), leaf.lines)
        assertEquals(listOf("OPS/art/pic 1.jpg"), leaf.images)
        val pictures = mapOf(leaf.images.single() to "data:image/jpeg;base64,AAAA")
        val original = leaf.html(leaf.lines, pictures)
        val translated = leaf.html(listOf("湖", "渡船"), pictures)
        assertEquals(original.replace("Lake", "湖").replace("Ferry", "渡船"), translated)
        assertTrue(original.contains("h1{color:teal}"))
        assertTrue(original.contains(".chapter{text-align:center}"))
        assertTrue(translated.contains("""<td colspan="2">渡船</td>"""))
        assertTrue(translated.contains("data:image/jpeg;base64,AAAA"))
    }

    @Test fun copyEpubKeepsParagraphsInlineTextAndCellBoundaries() {
        val pages = mutableListOf<EpubLeaf>()
        book(chapter = """<html><body><h1>Lake</h1><p>North <b>bank</b></p>
            <img src="../art/pic%201.jpg"/><table><tr><td>Time</td><td>18:00</td></tr></table>
            </body></html>""", layout = pages)
        assertEquals("湖\nNorth <b>岸\n时间\t18:00",
            pages.first().plainText(listOf("湖", "North", "<b>岸", "时间", "18:00")))
    }

    @Test fun pageMarkupNeverInterpretsTranslationOrExternalImages() {
        val pages = mutableListOf<EpubLeaf>()
        book(chapter = """<html><body><p onclick="bad()">Hello</p><script>bad()</script>
            <img src="https://example.org/pic"/><iframe src="file:///test"/></body></html>""", layout = pages)
        val output = pages.first().html(listOf("<script>test</script>&"))
        assertTrue(output.contains("&lt;script&gt;test&lt;/script&gt;&amp;"))
        assertFalse(output.contains("bad()"))
        assertFalse(output.contains("example.org"))
        assertFalse(output.contains("<iframe"))
        assertTrue(output.contains("default-src 'none'"))
    }

    @Test fun pageBreakReopensSectionAndPreservesReadingOrder() {
        val pages = mutableListOf<EpubLeaf>()
        val text = List(8) { "$it " + "a".repeat(340) }
        val body = text.joinToString("") { "<p>$it</p>" }
        book(chapter = """<html><body><section class="part">$body</section></body></html>""", layout = pages)
        assertTrue(pages.size > 2)
        assertEquals(text, pages.dropLast(1).flatMap { it.lines })
        for (page in pages.dropLast(1)) {
            val html = page.html(page.lines)
            assertTrue(html.contains("""<section class="part">"""))
            assertTrue(html.contains("</section></body>"))
        }
    }
}
