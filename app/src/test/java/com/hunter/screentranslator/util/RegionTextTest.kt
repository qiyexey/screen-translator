package com.hunter.screentranslator.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RegionTextTest {
    private val first = RegionText("OK", 5, 5, 25, 15)
    private val second = RegionText("OK", 5, 30, 25, 40)

    @Test fun sameLabelAtTwoLocationsSurvivesParentDeduplication() {
        val parent = RegionText("OK", 0, 0, 30, 20)
        assertEquals(listOf(first, second), RegionText.merge(listOf(second, parent, first), emptyList()))
    }

    @Test fun mixedOcrKeepsNodeSpellingAndAddsImageTextInOrder() {
        val image = RegionText("Play", 30, 5, 55, 15)
        assertEquals(listOf(first, image, second), RegionText.merge(
            listOf(second, first), listOf(image, first.copy(text = "0K", left = 4))))
    }

    @Test fun multilineAnswerForOneLabelDoesNotResubmit() = runBlocking {
        var calls = 0
        val result = translateRegionLines(listOf("Next", "Next"), {
            calls++
            Result.success("下一步\n继续")
        }) { _, _ -> }
        assertEquals(1, calls)
        assertEquals(listOf("下一步\n继续", "下一步\n继续"), result)
    }

    @Test fun repeatedLabelsShareOneTranslation() = runBlocking {
        val requests = mutableListOf<String>()
        val chips = mutableMapOf<Int, String>()
        val result = translateRegionLines(listOf("OK", "Back", "OK"), {
            requests.add(it)
            Result.success("确认\r\n返回")
        }) { i, text -> chips[i] = text }
        assertEquals(listOf("OK\nBack"), requests)
        assertEquals(listOf("确认", "返回", "确认"), result)
        assertEquals(mapOf(0 to "确认", 1 to "返回", 2 to "确认"), chips)
    }

    @Test fun failedBatchDoesNotFanOut() = runBlocking {
        var calls = 0
        val error = IllegalStateException("401")
        val result = runCatching {
            translateRegionLines(listOf("A", "B"), {
                calls++
                Result.failure(error)
            }) { _, _ -> fail() }
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(error.message, result.exceptionOrNull()?.message)
        assertEquals(1, calls)
    }

    @Test fun mergedResponseRetriesEachDistinctLineOnlyOnce() = runBlocking {
        val calls = mutableListOf<String>()
        val result = translateRegionLines(listOf("A", "B", "A"), {
            calls.add(it)
            if (it == "B") Result.failure(Exception()) else Result.success("甲")
        }) { _, _ -> }
        assertEquals(listOf("甲", null, "甲"), result)
        assertEquals(listOf("A\nB", "A", "B"), calls)
    }

    @Test fun cancelledRequestCannotPublishLateSuccess() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var published = false
        val job = launch {
            translateRegionLines(listOf("A"), {
                started.complete(Unit)
                runCatching { CompletableDeferred<Unit>().await() }
                Result.success("迟到的译文")
            }) { _, _ -> published = true }
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(published)
    }
}
