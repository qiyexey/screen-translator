package com.hunter.screentranslator.util

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OcrLifetimeTest {
    @Test fun cancelledPageKeepsBitmapUntilRecognizerReturns() = runBlocking {
        lateinit var finish: (Result<String>) -> Unit
        var released = false
        var published = false
        val page = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                OcrEngine.awaitRecognition<String> { finish = it }
                published = true
            } finally {
                released = true
            }
        }
        page.cancel()
        kotlinx.coroutines.yield()
        assertFalse(released)
        finish(Result.success("old"))
        page.join()
        assertTrue(released)
        assertFalse(published)
    }

    @Test fun completedAndFailedRecognitionBothResumeOwner() = runBlocking {
        assertEquals("ok", OcrEngine.awaitRecognition<String> { it(Result.success("ok")) })
        val error = IllegalStateException("model")
        val failed = runCatching { OcrEngine.awaitRecognition<String> { it(Result.failure(error)) } }
        assertSame(error, failed.exceptionOrNull())
    }
}
