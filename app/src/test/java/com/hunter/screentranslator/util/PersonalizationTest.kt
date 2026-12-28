package com.hunter.screentranslator.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PersonalizationTest {
    @Test fun temporaryCorrectionOverridesPinnedTextInThisSessionOnly() = runBlocking {
        fun plan(language: String, saved: String?) = ReadingPlan.create(
            listOf(RegionText("Gate", 0, 10, 100, 30)), 200, listOf(18),
            emptySet(), emptySet(), false, true, true, language
        ) { saved }
        val current = plan("en|zh", "城门")
        val session = mutableMapOf(current.keys.single() to "登机口")
        suspend fun read(p: ReadingPlan, cache: MutableMap<String, String>): String {
            var answer = ""
            p.render(listOf(0), cache, { _, _ -> error("unexpected network request") }) { _, value -> answer = value }
            return answer
        }
        assertEquals("登机口", read(current, session))
        assertEquals("城门", read(current, mutableMapOf()))
        assertEquals("大门", read(plan("en|zh", "大门"), session))
        assertEquals("門", read(plan("en|ja", "門"), session))
        val plain = plan("en|zh", null)
        assertEquals("院门", read(plain, mutableMapOf(plain.keys.single() to "院门")))
    }

    @Test fun legacyRulesInheritAndNewRulesKeepIndependentOverrides() {
        val old = AppRule.parse("READ|zh|ja|")
        assertNull(old.context)
        assertNull(old.smart)
        val rule = old.copy(source = "auto", smart = false, context = true)
        assertEquals(rule, AppRule.parse(rule.encode()))
        assertEquals(old, AppRule.parse("READ|zh|ja||unknown|maybe|maybe"))
    }

    @Test fun keysSeparateLanguageDirectionsAndPreserveDelimiters() {
        val key = MemoryKey("auto", "zh", "A|B\nC")
        assertEquals(key, MemoryKey.parse(key.encode()))
        assertNotEquals(key.encode(), key.copy(from = "ja").encode())
        assertNotEquals(key.encode(), key.copy(to = "en").encode())
        assertNull(MemoryKey.parse("invalid"))
    }

    @Test fun pinnedRowsNeverGoToTranslatorOrReuseOldSessionText() = runBlocking {
        val rows = listOf("North", "Gate", "South").mapIndexed { i, s ->
            RegionText(s, 0, i * 30, 300, i * 30 + 25)
        }
        fun plan(fixed: String?) = ReadingPlan.create(rows, 500, listOf(20, 20, 20),
            emptySet(), emptySet(), false, true, true, "en|zh") { if (it == "Gate") fixed else null }
        val shown = mutableMapOf<Int, String>()
        val cache = mutableMapOf<String, String>()
        val p = plan("城门")
        assertNotEquals(p.keys[1], plan(null).keys[1])
        assertNotEquals(p.keys[1], plan("大门").keys[1])
        p.render(rows.indices.toList(), cache, { _, s ->
            assertFalse(s.contains("Gate"))
            Result.success(s.replace("North", "北").replace("South", "南"))
        }) { i, v -> shown[i] = v }
        assertEquals(mapOf(0 to "北", 1 to "城门", 2 to "南"), shown)
    }
}
