package com.hunter.screentranslator.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class Reading32Test {
    @Test fun repeatedParagraphsShareARequestButRepaintOnlyTheirMissingRows() = runBlocking {
        val rows = listOf(row("Hello", 50), row("Again", 74), row("Hello", 510), row("Again", 534))
        val plan = plan(rows)
        val shown = mutableMapOf<Int, String>()
        val calls = mutableListOf<String>()
        plan.render(listOf(0, 2, 3), ReadingCache(), { _, text ->
            calls.add(text)
            yield()
            Result.success("你好\n又见面了")
        }) { i, value -> shown[i] = value }
        assertEquals(listOf("Hello\nAgain"), calls)
        assertEquals(mapOf(0 to "你好", 2 to "你好", 3 to "又见面了"), shown)
    }

    @Test fun normalizedLabelsKeepTheirDistinctOriginalNodes() {
        val first = RegionText("  Open\n details ", -4, 10, 146, 42)
        val second = RegionText("Open details", 18, 86, 190, 118)
        val source = mutableMapOf<RegionText, RegionText>()
        val visible = ImmersivePage.select(listOf(first, second), 400, 800, "zh", true, sources = source)
        assertEquals(listOf("Open details", "Open details"), visible.map { it.text })
        assertEquals(0, visible.first().left)
        assertEquals(listOf(first, second), visible.map { source.getValue(it) })
    }

    @Test fun persistentFailureStopsSchedulingAndKeepsCachedText() = runBlocking {
        val rows = (0..26).map { row("Text $it", it * 50) }
        val plan = plan(rows)
        val cache = ReadingCache().apply { put(plan.keys.last(), "已翻译") }
        val shown = mutableListOf<String>()
        var calls = 0
        plan.render(rows.indices.toList(), cache, { _, _ ->
            calls++
            Result.failure(java.io.IOException("offline"))
        }) { _, v -> shown.add(v) }
        assertEquals(2, calls)
        assertEquals(listOf("已翻译"), shown)
        assertEquals(1, cache.size)
    }

    @Test fun oneBadBlockDoesNotDiscardThePageAndOnlyMissingRowsRetry() = runBlocking {
        val rows = listOf(row("Back", 5), row("Good", 260), row("Morning", 284))
        val p = plan(rows, setOf(rows[0]))
        val cache = ReadingCache()
        val shown = mutableMapOf<Int, String>()
        p.render(rows.indices.toList(), cache, { _, text ->
            if (text == "Back") Result.failure(java.io.IOException("timeout"))
            else { yield(); Result.success("早上\n好") }
        }) { i, v -> shown[i] = v }
        assertEquals(mapOf(1 to "早上", 2 to "好"), shown)
        assertFalse(cache.containsKey(p.keys[0]))
        val calls = mutableListOf<String>()
        p.render(rows.indices.toList(), cache, { _, text ->
            calls.add(text)
            Result.success("返回")
        }) { i, v -> shown[i] = v }
        assertEquals(listOf("Back"), calls)
        assertEquals("返回", shown[0])
    }

    @Test fun failedLineInMergedResponseDoesNotSkipLaterLines() = runBlocking {
        val rows = listOf(row("First", 70), row("Second", 94), row("Third", 118))
        val shown = mutableMapOf<Int, String>()
        plan(rows).render(rows.indices.toList(), ReadingCache(), { _, text ->
            if (text == "Second") Result.failure(java.io.IOException())
            else Result.success(text.uppercase().replace("\n", " "))
        }) { i, v -> shown[i] = v }
        assertEquals(mapOf(0 to "FIRST", 2 to "THIRD"), shown)
    }

    @Test fun engineCancellationPropagatesAndFullOutageIsReported() = runBlocking {
        val rows = listOf(row("Go", 10))
        for (failure in listOf(java.io.IOException(), kotlinx.coroutines.CancellationException())) {
            val cache = ReadingCache()
            val result = runCatching {
                plan(rows).render(listOf(0), cache, { _, _ -> Result.failure(failure) }) { _, _ -> fail() }
            }
            assertEquals(failure.javaClass, result.exceptionOrNull()?.javaClass)
            assertTrue(cache.isEmpty())
        }
    }

    @Test fun realMessagesBesideAvatarsAndLongBubblesAreNotMetadataOrArticles() {
        val avatar = RegionText("", 8, 64, 48, 104)
        val line = RegionText("Are you OK?", 54, 65, 150, 82)
        assertTrue(ReadingScene.CHAT.keepChatRow(line, 400, listOf(avatar)))
        val messages = listOf(row("Hello ".repeat(12), 80, 15, 246), row("Thanks ".repeat(10), 205, 125, 254))
        assertEquals(ReadingScene.CHAT, ReadingScene.detect(messages, listOf(avatar), 400, 800, false, true, false))
        assertEquals(ReadingScene.ARTICLE, ReadingScene.detect(messages, listOf(avatar), 400, 800, false, false, false))
    }

    private fun row(text: String, y: Int, x: Int = 10, width: Int = 320) =
        RegionText(text, x, y, x + width, y + 22)

    private fun plan(rows: List<RegionText>, buttons: Set<RegionText> = emptySet(), mixed: String? = null) =
        ReadingPlan.create(rows, 400, rows.map { 19 }, buttons, emptySet(), false, true, true, "scope", mixed)

    @Test fun focusBeforeToolbarAndFastBlockDoesNotWaitForSlowBlock() = runBlocking {
        val rows = listOf(row("Options", 5), row("Title", 65), row("First", 465), row("Second", 490),
            row("More", 790), row("Text", 815))
        val plan = plan(rows, setOf(rows.first()))
        val started = mutableListOf<String>()
        val firstDone = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val painted = mutableMapOf<Int, String>()
        var active = 0
        var peak = 0
        val job = launch {
            plan.render(rows.indices.toList(), ReadingCache(), { _, text ->
                started.add(text)
                peak = maxOf(peak, ++active)
                if (text.startsWith("First")) release.await() else yield()
                active--
                Result.success(text.uppercase())
            }, 1000) { i, text ->
                painted[i] = text
                if (i == 5) firstDone.complete(Unit)
            }
        }
        withTimeout(3000) { firstDone.await() }
        assertEquals("First\nSecond", started.first())
        assertEquals("TEXT", painted[5])
        assertFalse(painted.containsKey(2))
        release.complete(Unit)
        job.join()
        assertEquals("Options", started.last())
        assertEquals(2, peak)
        assertEquals(rows.size, painted.size)
    }

    @Test fun cancellationCannotPaintLateResults() = runBlocking {
        val rows = listOf(row("Off screen", 12), row("Main body", 360), row("Control", 720))
        val started = CompletableDeferred<Unit>()
        val cache = ReadingCache()
        val job = launch {
            plan(rows).render(rows.indices.toList(), cache, { _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }) { _, _ -> fail("late translation") }
        }
        withTimeout(3000) { started.await() }
        job.cancelAndJoin()
        assertTrue(cache.isEmpty())
    }

    @Test fun cachedRowsAppearBeforeNetworkAndRevisitRespectsContext() = runBlocking {
        val rows = listOf(row("First", 20), row("Second", 46), row("Saved", 400))
        val p = plan(rows)
        val cache = ReadingCache()
        cache[p.keys[2]] = "记忆"
        val shown = mutableListOf<String>()
        p.render(rows.indices.toList(), cache, { _, _ ->
            assertEquals(listOf("记忆"), shown)
            Result.success("第一\n第二")
        }) { _, v -> shown.add(v) }
        val moved = plan(rows.map { it.copy(top = it.top + 10, bottom = it.bottom + 10) })
        moved.render(rows.indices.toList(), cache, { _, _ -> error("new request") }) { _, v -> shown.add(v) }
        assertEquals(6, shown.size)
        assertNotEquals(p.keys[1], plan(listOf(row("Other", 20), rows[1])).keys[1])
    }

    @Test fun sessionCacheEvictsColdRowsAndCanBeCleared() {
        val cache = ReadingCache()
        repeat(512) { cache["$it"] = "value" }
        assertEquals("value", cache["0"])
        cache["512"] = "extra"
        assertEquals(512, cache.size)
        assertFalse(cache.containsKey("1"))
        assertTrue(cache.containsKey("0"))
        cache.clear()
        assertTrue(cache.isEmpty())
    }

    @Test fun screenFeedbackIsIgnoredButOnlyInsideTheNewOverlay() {
        fun frame(label: Boolean, moved: Boolean) = ReadingProbe.sample(96, 180) { y ->
            IntArray(96) { x ->
                if (label && y in 30..46 && x in 16..58 || moved && y in 91..112 && x in 15..72) -1 else 0
            }
        }
        val guard = ReadingProgress(frame(false, false))
        guard.record(listOf(RegionText("", 12, 26, 62, 50)), 0)
        assertFalse(guard.moved(frame(true, false), 85))
        assertTrue(guard.included)
        assertFalse(guard.moved(null, 500))
        assertTrue(guard.moved(frame(true, true), 600))
        val single = ReadingProgress(frame(false, false))
        single.record(listOf(RegionText("", 12, 26, 62, 50)), 0)
        assertTrue(single.moved(frame(true, false), 700))
        assertFalse(single.included)
    }

    @Test fun chatRequiresEvidenceAndPreservesNamesAndTimestamps() {
        val messages = listOf(row("Hello there", 95, 54, 140), row("Good evening", 190, 214, 147))
        val avatar = RegionText("", 8, 64, 48, 104)
        fun detect(editor: Boolean) = ReadingScene.detect(messages, listOf(avatar), 400, 800, false, editor, false)
        assertEquals(ReadingScene.GENERAL, detect(false))
        val chat = detect(true)
        assertEquals(ReadingScene.CHAT, chat)
        assertFalse(chat.acceptsPicture(avatar, 400, 800))
        assertFalse(chat.keepChatRow(row("@Lin", 220), 400, emptyList()))
        assertFalse(chat.keepChatRow(row("10:25 PM", 220), 400, emptyList()))
        assertFalse(chat.keepChatRow(RegionText("Anna", 54, 65, 128, 82), 400, listOf(avatar)))
        assertTrue(chat.keepChatRow(messages.first(), 400, listOf(avatar)))
        assertTrue(chat.keepChatRow(row("Meet at 10:25", 210), 400, emptyList()))
    }

    @Test fun manualChatRuleWinsOverGameAndArticlesPreferNativeText() {
        val image = RegionText("", 5, 120, 392, 710)
        fun scene(rows: List<RegionText>, game: Boolean, chat: Boolean) =
            ReadingScene.detect(rows, listOf(image), 400, 800, game, false, chat)
        assertEquals(ReadingScene.CHAT, scene(emptyList(), true, true))
        assertEquals(ReadingScene.GAME, scene(emptyList(), true, false))
        assertEquals(ReadingScene.PICTURE, scene(emptyList(), false, false))
        assertEquals(ReadingScene.ARTICLE, scene(listOf(row("words ".repeat(40), 30)), false, false))
    }

    @Test fun mixedParagraphSendsOnlyForeignSentencesAndRestoresLocalText() = runBlocking {
        val row = row("这一整段中文已经可以直接阅读。 Please read this. 这里也不用重复翻译。", 21)
        assertTrue(ImmersivePage.select(listOf(row), 400, 800, "zh", true).isEmpty())
        val selected = ImmersivePage.select(listOf(row), 400, 800, "zh", true, mixed = true)
        assertEquals(listOf(row), selected)
        val result = mutableListOf<String>()
        plan(selected, mixed = "zh").render(listOf(0), ReadingCache(), { _, value ->
            assertEquals("Please read this.", value)
            Result.success("请阅读。")
        }) { _, text -> result.add(text) }
        assertEquals(listOf("这一整段中文已经可以直接阅读。 请阅读。 这里也不用重复翻译。"), result)
        assertNull(MixedReading.split("这个 USB 接口支持 WiFi。", "zh"))
        assertNull(MixedReading.split("今天出去。Good morning!", "en"))
    }

    @Test fun rightAlignedLabelsDoNotShiftCenteredButtons() {
        fun type(start: Int) = requireNotNull(SourceType.measure(180, 32, OverlayInk(-1, -16777216)) { y ->
            IntArray(180) { x -> if (y in 7..24 && x in start until start + 60 && x % 6 < 3) -16777216 else -1 }
        })
        assertTrue(type(114).alignRight)
        assertFalse(type(60).alignRight)
        assertTrue(type(60).centered)
        assertFalse(type(10).alignRight)
        assertEquals(700, type(10).weight)
    }

    @Test fun spacingOnlyCompactsWhenNeeded() {
        assertEquals(1.3f, ReadingFit.spacing(1.3f, 84, 60, 3), .001f)
        assertEquals(1.1f, ReadingFit.spacing(1.3f, 64, 60, 3), .001f)
        assertEquals(1f, ReadingFit.spacing(1.3f, 40, 60, 3), .001f)
        assertEquals(1.2f, ReadingFit.spacing(1.2f, 24, 24, 1), .001f)
    }

    @Test fun reconstructHorizontalHighlightButRejectBusyEdges() {
        val w = 180
        val ink = OverlayInk(0xff192f43.toInt(), -1)
        val clear = IntArray(w * 42) { i ->
            val level = 46 - kotlin.math.abs(i % w - 90) / 2
            ink.start + level * 0x010101
        }
        val label = clear.copyOf()
        for (y in 9..30) for (x in 35..145) if (x % 8 < 3) label[y*w+x] = -1
        val restored = requireNotNull(ReadingBlend.horizontal(label, w, ink))
        assertArrayEquals(clear, restored)
        label[70] = -1
        assertNull(ReadingBlend.horizontal(label, w, ink))
    }
}
