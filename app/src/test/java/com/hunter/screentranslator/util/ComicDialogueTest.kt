package com.hunter.screentranslator.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ComicDialogueTest {
    @Test fun offsetPanelsKeepTheirReadingDirectionAndStackedOrder() {
        val boxes = listOf(
            RegionText("answer", 35, 8, 64, 91),
            RegionText("question", 230, 105, 256, 160),
            RegionText("first", 231, 4, 258, 95),
            RegionText("next", 200, 245, 248, 313)
        )
        assertEquals(listOf(2, 1, 0, 3), ComicDialogue.order(boxes, true))
        assertEquals(listOf(0, 2, 1, 3), ComicDialogue.order(boxes, false))
        assertTrue(ComicDialogue.order(emptyList(), true).isEmpty())
    }

    @Test fun numberedBatchKeepsRepeatedLinesDistinctAndSkipsCorrections() = runBlocking {
        val calls = mutableListOf<String>()
        val out = ComicDialogue.translate(listOf("Hi", "Name", "Hi"), listOf(null, "译名", null)) {
            calls += it
            "【２】回来了？\n[1] 你好"
        }
        assertEquals(listOf("[1] Hi\n[2] Hi"), calls)
        assertEquals(listOf("你好", "译名", "回来了？"), out)
    }

    @Test fun brokenIdsNeverAttachAnAnswerToTheWrongBalloon() = runBlocking {
        for (bad in listOf("[1] a\n[1] b", "[1] a\n[3] b", "a\nb", "[1] a[2] b", "[1] a\n[2] ",
            "[1] a\n[2] b\ncomment", "[1] a\n[2] b[3] c")) {
            val calls = mutableListOf<String>()
            val out = ComicDialogue.translate(listOf("a", "b"), listOf(null, null)) {
                calls += it
                if (calls.size == 1) bad else it.uppercase()
            }
            assertEquals(listOf("A", "B"), out)
            assertEquals(listOf("[1] a\n[2] b", "a", "b"), calls)
        }
    }

    @Test fun transportErrorIsNotAmplifiedByIndividualRetries() = runBlocking {
        var calls = 0
        val error = runCatching {
            ComicDialogue.translate(listOf("a", "b"), listOf(null, null)) {
                calls++
                error("offline")
            }
        }.exceptionOrNull()
        assertEquals("offline", error?.message)
        assertEquals(1, calls)
    }

    @Test fun boundedBatchesNeverSplitAnExistingReferenceOrSingleBubble() = runBlocking {
        val input = List(23) { "abc".repeat(23) } + listOf("[2] note", "a\nb", "x".repeat(805))
        val sent = mutableListOf<String>()
        val result = ComicDialogue.translate(input, List(input.size) { null }) {
            sent.add(it)
            it
        }
        assertEquals(input, result)
        assertTrue(sent.dropLast(1).all { it.length <= 800 && it.lines().size <= 16 })
        assertEquals(input.takeLast(3), sent.takeLast(3))
    }

    @Test fun dialogueHistoryStopsAtAGapAndStaysInChronologicalOrder() {
        val pairs = (1..10).map { it.toString() to "译$it" }
        val pages = listOf(pairs.takeLast(5), pairs.take(5), pairs)
        assertEquals(pairs.slice(1..4) + pairs.slice(6..9), ComicDialogue.history(pages))
        assertEquals(emptyList<Pair<String, String>>(), ComicDialogue.history(listOf(emptyList(), pairs)))
        assertTrue(ComicDialogue.history(listOf(listOf("a" to "a", "a" to "x".repeat(300)))).isEmpty())
    }

    @Test fun mixedAcronymsAndEmphaticMarksKeepVerticalLayout() {
        val tokens = requireNotNull(ComicBreaks.verticalTokens("第12张CD!?"))
        assertEquals(listOf("第", "12", "张", "CD", "！？"), tokens)
        assertEquals("第0张0！", ComicBreaks.cellText(tokens))
        assertNull(ComicBreaks.verticalTokens("OPEN菜单"))
        assertNull(ComicBreaks.verticalTokens("CD"))
        assertEquals("是吗？要不要借你CD？", ComicBreaks.chinese("是吗？ 要不要借你CD？"))
        assertEquals("好厉害—!", ComicBreaks.chinese("好厉害ー!"))
        assertEquals("コーヒー！", ComicBreaks.chinese("コーヒー！"))
    }

    @Test fun shortReactionAfterAnOutburstIsSeparateOnMachineTranslationOnly() = runBlocking {
        val lines = listOf("ええっ！？", "ちょっと", "聞いてよ")
        val fixed = listOf(null, null, null)
        val calls = mutableListOf<String>()
        val out = ComicDialogue.translate(lines, fixed, separateReactions = true) {
            calls += it
            if (it == "ちょっと") "等等" else "[1] 诶！？\n[2] 听我说"
        }
        assertEquals(listOf("诶！？", "等等", "听我说"), out)
        assertEquals(listOf("ちょっと", "[1] ええっ！？\n[2] 聞いてよ"), calls)
        calls.clear()
        ComicDialogue.translate(lines, fixed) { calls += it; it }
        assertEquals(1, calls.size)
    }
}
