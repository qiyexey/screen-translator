package com.hunter.screentranslator.util

import com.hunter.screentranslator.api.GameRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class GameTranslationQueueTest {
    @Test fun heldAnswerIsDeliveredExactlyOnceIfOnlyBackgroundChanged() = runBlocking {
        val answer = CompletableDeferred<String>()
        val displayed = mutableListOf<String>()
        var count = 0
        val queue = GameTranslationQueue(this, Mutex(), {
            count++
            Result.success(answer.await())
        }) { _, result -> displayed.add(result.getOrThrow()) }
        val page = listOf("Next")
        queue.submit(page)
        yield()
        queue.hold()
        answer.complete("下一步")
        yield()
        assertTrue(displayed.isEmpty())
        queue.submit(page)
        queue.submit(page)
        assertEquals(listOf("下一步"), displayed)
        assertEquals(1, count)
    }

    @Test fun rapidSkippingDropsIntermediatePagesAndLateResponses() = runBlocking {
        val started = mutableListOf<String>()
        val displayed = mutableListOf<String>()
        val finish = CompletableDeferred<Unit>()
        val queue = GameTranslationQueue(this, Mutex(), {
            started.add(it)
            if (it == "a") withContext(NonCancellable) { finish.await() }
            Result.success(it)
        }) { text, _ -> displayed.add(text) }
        queue.submit(listOf("a"))
        yield()
        queue.submit(listOf("b"))
        yield()
        queue.submit(listOf("c"))
        finish.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf("a", "c"), started)
        assertEquals(listOf("c"), displayed)
    }

    @Test fun pauseDropsEvenCompletedHeldFailureAndAllowsRetry() = runBlocking {
        var calls = 0
        val queue = GameTranslationQueue(this, Mutex(), {
            if (++calls == 1) error("offline")
            Result.success(it)
        }) { _, result -> assertTrue(result.isSuccess) }
        queue.submit(listOf("Load"))
        queue.hold()
        yield()
        queue.clear()
        queue.submit(listOf("Load"))
        yield()
        assertEquals(2, calls)
    }

    @Test fun supersedingPageCancelsOnlyItsOwnHttpCall() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor(GameRequest.interceptor)
            .addInterceptor { chain ->
                Response.Builder().request(chain.request()).code(200).message("OK")
                    .protocol(Protocol.HTTP_1_1).body("OK".toResponseBody()).build()
            }.build()
        fun call() = client.newCall(Request.Builder().url("https://example.invalid/").build())
        val page = GameRequest()
        val first = call()
        val unrelated = call()
        withContext(Dispatchers.IO + page.context()) { first.execute().close() }
        unrelated.execute().close()
        page.cancel()
        assertTrue(first.isCanceled())
        assertFalse(unrelated.isCanceled())
        withContext(page.context()) {
            assertTrue(runCatching { call().execute().close() }.isFailure)
        }
    }
}
