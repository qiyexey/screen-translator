package com.hunter.screentranslator.service

import com.hunter.screentranslator.api.CaptionBing
import com.hunter.screentranslator.api.Translator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CaptionContinuityTest {
    @Test fun onlyAdjacentEmptyTailIsRetriedOnce() {
        val carry = CaptionContinuity(16000)
        val audio = ByteArray(2400 * 32) { it.toByte() }
        val next = ByteArray(400 * 32)
        carry.rememberEmpty(audio, 2400, 0)
        assertArrayEquals(audio.takeLast(640 * 32).toByteArray() + next, carry.input(next, 2800))
        assertSame(next, carry.input(next, 2800))
        carry.rememberEmpty(audio, 2400, 0)
        assertSame(next, carry.input(next, 3600))
        carry.rememberEmpty(audio, 2400, 320)
        assertSame(next, carry.input(next, 2800))
    }

    @Test fun historyIsOrderedBoundedAndPrivateToEngine() {
        val h = CaptionHistory()
        h.previous("a", 0)
        h.complete("a", 3000, "3", "三")
        h.complete("a", 1000, "1", "一")
        h.complete("a", 2000, "2", "二")
        assertEquals(listOf("2" to "二", "3" to "三"), h.previous("a", 3400))
        assertTrue(h.previous("a", 12000).isEmpty())
        assertTrue(h.previous("b", 4000).isEmpty())
        h.complete("a", 4200, "late", "晚")
        assertTrue(h.previous("b", 4300).isEmpty())
        h.complete("b", 5000, "5", "五")
        assertTrue(h.previous("", 5100).isEmpty())
        assertTrue(h.previous("b", 5500).isEmpty())
    }

    @Test fun bingExtractsOnlyCurrentLineAndRejectsMergedAnswers() = runBlocking {
        val calls = mutableListOf<String>()
        var response = "[1] 第一行\n[2] 第二行"
        val translator = CaptionBing(object : Translator {
            override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
                assertEquals("ja", sourceLang)
                assertEquals("zh", targetLang)
                calls.add(text)
                return Result.success(if (text == "次") "下一句" else response)
            }
        }, "前")
        assertEquals("第二行", translator.translate("次", "zh", "ja").getOrThrow())
        assertEquals(listOf("[1] 前\n[2] 次"), calls)
        response = "意外合并"
        assertEquals("下一句", translator.translate("次", "zh", "ja").getOrThrow())
        assertEquals("次", calls.last())
    }
}
