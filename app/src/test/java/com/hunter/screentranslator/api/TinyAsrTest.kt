package com.hunter.screentranslator.api

import org.junit.Assert.*
import org.junit.Test

class TinyAsrTest {
    @Test fun sharedModels() {
        assertEquals(13, TinyAsr.languages.size)
        assertEquals(10, TinyAsr.languages.map { TinyAsr.model(it) }.distinct().size)
        assertEquals(TinyAsr.model("en"), TinyAsr.model("ru"))
        assertEquals(TinyAsr.model("zh"), TinyAsr.model("zh-TW"))
        assertEquals(TinyAsr.model("fr"), TinyAsr.model("de"))
        assertEquals("ja.tzf", TinyAsr.model("ja"))
    }

    @Test(expected = NoSuchElementException::class)
    fun noArbitraryPath() { TinyAsr.model("../ja") }

    @Test fun joinsWordsAndPunctuation() {
        assertEquals("Hello world! Next", TinyAsr.text(
            """[[{"text":"Hello"},{"text":"world"},{"text":"!","join":true}],[{"text":" Next"}]]"""
        ))
        assertEquals("你好", TinyAsr.text("""[[{"text":"你"},{"text":"好","join":true}]]"""))
        assertEquals("", TinyAsr.text("[[],[]]"))
    }
}
