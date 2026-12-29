package com.hunter.screentranslator.util

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class VoiceRequestsTest {
    @Test fun finalCancelsPendingPreviewBeforeNetworkCall() = runBlocking {
        val sent = mutableListOf<String>()
        val shown = mutableListOf<String>()
        val requests = VoiceRequests(this, { sent += it; Result.success(it) },
            { result, _ -> shown += result.getOrThrow() })
        requests.submit("one", false)
        yield()
        requests.submit("one two", true)
        yield()
        assertEquals(listOf("one two"), sent)
        assertEquals(sent, shown)
    }

    @Test fun lateResultCannotOverwriteNewUtteranceOrSurviveStop() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val shown = mutableListOf<String>()
        val requests = VoiceRequests(this, { text ->
            if (text != "new") withContext(NonCancellable) { gate.await() }
            Result.success(text)
        }, { result, _ -> shown += result.getOrThrow() })
        requests.submit("old", true)
        yield()
        requests.submit("new", true)
        yield()
        requests.submit("stopped", true)
        yield()
        requests.cancel()
        gate.complete(Unit)
        yield()
        assertEquals(listOf("new"), shown)
    }

    @Test fun repeatedPartialDoesNotResetCompletedPreview() = runBlocking {
        var displayed = ""
        val requests = VoiceRequests(this, { Result.success(it) },
            { result, _ -> displayed = result.getOrThrow() }, pending = { displayed = "waiting" }, partialDelay = 0)
        requests.submit("ok", false)
        yield()
        requests.submit("ok", false)
        assertEquals("ok", displayed)
        assertTrue(requests.cancelPartial())
        requests.submit("final", true)
        assertFalse(requests.cancelPartial())
        yield()
        assertEquals("final", displayed)
    }
}
