package com.hunter.screentranslator.api

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GameMessagesTest {
    @Test fun previousDialogueNeverEntersSystemOrCurrentSource() = runBlocking {
        val bodies = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body!!.writeTo(buffer)
            bodies.add(buffer.readUtf8())
            Response.Builder().request(chain.request()).code(200).message("ok")
                .protocol(Protocol.HTTP_1_1).body("""{"choices":[{"message":{"content":"来了"}}]}""".toResponseBody()).build()
        }.build()
        for (history in listOf(listOf("earlier" to "之前"), emptyList())) {
            val translator = OpenAICompatibleTranslator("https://example.invalid/chat", "test", "test",
                client = client, history = history)
            assertEquals("来了", translator.translate("Here", "zh", "en").getOrThrow())
        }
        val chat = JSONObject(bodies.first()).getJSONArray("messages")
        assertEquals(4, chat.length())
        assertFalse(chat.getJSONObject(0).getString("content").contains("earlier"))
        assertEquals("user", chat.getJSONObject(1).getString("role"))
        assertEquals("earlier", chat.getJSONObject(1).getString("content"))
        assertEquals("assistant", chat.getJSONObject(2).getString("role"))
        assertEquals("之前", chat.getJSONObject(2).getString("content"))
        assertEquals("Here", chat.getJSONObject(3).getString("content"))
        assertEquals(2, JSONObject(bodies.last()).getJSONArray("messages").length())
    }
}
