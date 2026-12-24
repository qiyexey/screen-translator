package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class GameMemoryTest {
    private val memory = GameMemory()
    private fun add(src: String, out: String) = memory.accept(src, out, 100, emptyList())

    @Test fun keepsTwoRecentShortPagesAndSkipsGrowingText() {
        add("A", "甲")
        add("B", "乙")
        add("C", "丙")
        assertEquals(listOf("B" to "乙", "C" to "丙"), memory.history("D", 200))
        assertEquals(listOf("B" to "乙"), memory.history("C\nD", 201))
        add("C\nD", "丙丁")
        assertEquals(listOf("B" to "乙", "C\nD" to "丙丁"), memory.history("E", 202))
        add("A".repeat(161), "太长")
        assertTrue(memory.history("Next", 203).isEmpty())
    }

    @Test fun correctsOnlyExplicitSpeakerPrefixAndHonorsGlossary() {
        add("【エル】はい", "【艾尔】嗯")
        assertEquals("艾尔：埃尔在哪？", add("エル: Where?", "埃尔：埃尔在哪？"))
        assertEquals("埃尔在哪？", add("エルは？", "埃尔在哪？"))
        assertEquals("【小艾】来了", memory.accept("[エル] Here", "【埃尔】来了", 110,
            listOf(Glossary.Entry("エル", "小艾"))))
    }

    @Test fun expirationAndClearRemoveBothHistoryAndNames() {
        add("Ray: Go", "雷：走吧")
        assertTrue(memory.history("Now", 60100).isEmpty())
        assertEquals("瑞：好", add("Ray: OK", "瑞：好"))
        memory.clear()
        assertTrue(memory.history("Now", 201).isEmpty())
        assertEquals("雷：来", add("Ray: Come", "雷：来"))
    }
}
