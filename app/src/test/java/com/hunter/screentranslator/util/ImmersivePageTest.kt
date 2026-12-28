package com.hunter.screentranslator.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ImmersivePageTest {
    private fun line(s: String, top: Int = 10) = RegionText(s, 0, top, 120, top + 20)
    private fun select(vararg labels: RegionText) =
        ImmersivePage.select(labels.toList(), 300, 500, "zh", true)

    @Test fun mapOcrBoxesAcrossDifferentAxisScales() {
        val box = RegionText("Hi", 25, 30, 100, 180)
        assertEquals(RegionText("Hi", 50, 90, 200, 540),
            ImmersivePage.toScreen(box, 100, 180, 200, 540))
    }

    @Test fun rotatedFrameEdgesReachScreenEdges() {
        val box = RegionText("Page", 0, 0, 1280, 583)
        assertEquals(RegionText("Page", 0, 0, 2760, 1256),
            ImmersivePage.toScreen(box, 1280, 583, 2760, 1256))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectUninitializedFrame() {
        ImmersivePage.toScreen(line("Page"), 0, 100, 200, 100)
    }

    @Test fun skipLinksNumbersAndTargetScript() {
        assertEquals(listOf(line("Settings")), select(line("Settings"), line("语言", 40),
            line("https://example.com", 80), line("user@example.com", 110), line("12:30", 140)))
    }

    @Test fun filterOffStillKeepsNumbersUncovered() {
        val label = line("菜单")
        assertEquals(listOf(label), ImmersivePage.select(listOf(label, line("123", 50)), 300, 500, "zh", false))
    }

    @Test fun skipClippedTextAndPreserveSmallerLabels() {
        val parent = RegionText("Header and text", 0, 0, 250, 100)
        val child = line("Read more", 50)
        assertEquals(listOf(child), select(parent, child, line("Hidden", 496), line("Off screen", -90)))
        assertTrue(select(parent, line("中文")).isEmpty())
    }

    @Test fun japaneseArticleWithInlineHanLinkSurvivesLanguageFilter() {
        val link = RegionText("救急隊", 468, 305, 538, 328)
        val parts = listOf(
            RegionText("病院などへの移動が間に合わず、自宅や救急車内などで出産する「施設外分娩（ぶんべん）」で", 12, 270, 570, 328),
            link,
            RegionText("が対応したケースが、２０２４年の１年間に全国で６５１件あった。", 12, 305, 570, 396)
        )
        fun selected(rows: List<RegionText>) = ImmersivePage.select(rows, 582, 1280, "zh", true)
        assertTrue(selected(parts).isEmpty())
        val body = RegionText(parts.joinToString("") { it.text }, 12, 270, 570, 396)
        assertEquals(body, ImmersivePage.paragraph(null, parts, 582, 1280))
        assertTrue(selected(listOf(body, link)).isEmpty())
        assertEquals(body, ImmersivePage.paragraph(body, listOf(link), 582, 1280))
        assertEquals(listOf(body), selected(listOf(body)))
    }

    @Test fun paragraphKeepsIndependentControlsAndClippedRowsSeparate() {
        val body = RegionText("調査は新生児医療を専門とする水戸赤十字病院の医師が全国の消防本部を対象に実施。", 0, 0, 290, 110)
        val link = line("水戸赤十字病院", 20)
        assertNull(ImmersivePage.paragraph(body, listOf(line("続きを読む")), 300, 500))
        assertNull(ImmersivePage.paragraph(body.copy(top = -50), listOf(link), 300, 500))
        assertNull(ImmersivePage.paragraph(null, listOf(body, line("次の記事", 116)), 300, 500))
        assertNull(ImmersivePage.paragraph(null, listOf(link, body), 300, 500))
    }

    @Test fun articleBodyAndPhotoLinkInOneBrowserContainer() {
        val parts = listOf(
            RegionText("病院などへの移動が間に合わず".padEnd(44, 'あ'), 20, 761, 1234, 901),
            RegionText("救急隊", 1005, 839, 1163, 901),
            RegionText("が対応したケースが".padEnd(138, 'い'), 20, 839, 1213, 1356)
        )
        val photo = RegionText("【写真】搬送中の状態を確認する", 20, 1446, 1187, 1583)
        val breaks = listOf(RegionText("\n", 1130, 1294, 1130, 1356),
            RegionText("\n", 20, 1368, 20, 1431))
        val body = RegionText(parts.joinToString("") { it.text }, 20, 761, 1234, 1356)
        for (rows in listOf(parts + photo, parts + breaks + photo)) {
            assertNull(ImmersivePage.paragraph(null, rows, 1256, 2760))
            assertEquals(listOf(photo), ImmersivePage.select(rows, 1256, 2760, "zh", true))
            val grouped = ImmersivePage.paragraphRuns(rows, 1256, 2760, { false }, { true })!!
            assertEquals(listOf(body, photo), ImmersivePage.select(grouped, 1256, 2760, "zh", true))
            assertNull(ImmersivePage.paragraphRuns(rows, 1256, 2760, { it == parts[1] }, { true }))
            assertNull(ImmersivePage.paragraphRuns(rows, 1256, 2760, { false }, { it != body }))
        }
    }

    @Test fun browserArtworkDoesNotBecomeAnOpaqueTranslation() {
        assertTrue(ImmersivePage.isImageNode("android.widget.Image"))
        assertTrue(ImmersivePage.isImageNode("android.widget.ImageView"))
        assertTrue(ImmersivePage.isImageNode("android.widget.ImageButton"))
        assertFalse(ImmersivePage.isImageNode("android.widget.TextView"))
        assertFalse(ImmersivePage.isImageNode("android.widget.Button"))
        val card = RegionText("group_4", 130, 1172, 449, 1663)
        val banner = RegionText("story_1042", 47, 1853, 422, 2053)
        val images = listOf(card, banner)
        assertTrue(ImmersivePage.coversArtwork(card.copy(top = 1160), images))
        assertTrue(ImmersivePage.coversArtwork(banner, images))
        assertFalse(ImmersivePage.coversArtwork(RegionText("サマー", 182, 1550, 394, 1618), images))
        assertFalse(ImmersivePage.coversArtwork(RegionText("Story 1", 47, 2070, 422, 2140), images))
    }

    @Test fun enforcePageBudget() {
        val many = (0..100).map { line("Item $it", it * 30) }
        assertEquals(64, ImmersivePage.select(many, 300, 5000, "zh", true).size)
        assertTrue(select(line("x".repeat(1700))).isEmpty())
    }

    @Test fun scrollingReusesTranslationsAndPaintsEveryCopy() = runBlocking {
        val cache = linkedMapOf<String, String>()
        val sent = mutableListOf<String>()
        val painted = mutableMapOf<Int, String>()
        suspend fun draw(vararg text: String) {
            painted.clear()
            ImmersivePage.translate(text.map { line(it) }, cache, {
                sent.add(it)
                Result.success(it.replace("Hello", "你好").replace("World", "世界"))
            }) { i, s -> painted[i] = s }
        }
        draw("Hello", "Hello", "ABC")
        assertEquals(mapOf(0 to "你好", 1 to "你好"), painted)
        draw("World", "Hello", "ABC")
        assertEquals(mapOf(0 to "世界", 1 to "你好"), painted)
        assertEquals(listOf("Hello\nABC", "World"), sent)
    }

    @Test fun cancelledPageCannotPaintOrCacheLateResponses() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val result = CompletableDeferred<String>()
        val cache = linkedMapOf<String, String>()
        val job = launch {
            ImmersivePage.translate(listOf(line("old")), cache, {
                started.complete(Unit)
                Result.success(result.await())
            }) { _, _ -> fail("stale page") }
        }
        started.await()
        job.cancelAndJoin()
        result.complete("过期")
        assertTrue(cache.isEmpty())
    }
}
