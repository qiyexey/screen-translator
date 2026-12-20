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
