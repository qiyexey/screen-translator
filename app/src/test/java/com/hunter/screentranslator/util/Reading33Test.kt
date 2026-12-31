package com.hunter.screentranslator.util

import com.hunter.screentranslator.api.ProtectedTerms
import com.hunter.screentranslator.api.Translator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Reading33Test {
    @Test fun appMemoryIsSeparateAndPreservesDelimiters() {
        val global = MemoryKey("auto", "zh", "@some|text\nmore")
        val app = global.copy(pkg = "reader.example")
        assertNotEquals(global.encode(), app.encode())
        assertEquals(global, MemoryKey.parse(global.encode()))
        assertEquals(app, MemoryKey.parse(app.encode()))
    }

    @Test fun olderRulesFollowGlobalHybrid() {
        val old = AppRule.parse("READ|zh|ja||auto|true|false")
        assertNull(old.hybrid)
        assertEquals("auto", old.source)
        for (flag in listOf(true, false, null)) {
            val rule = old.copy(hybrid = flag)
            assertEquals(rule, AppRule.parse(rule.encode()))
        }
    }

    @Test fun savedAreaPreservesExclusionAndScales() {
        val a = ReadingArea(10, 20, 90, 100, 100, 200, true)
        val loaded = ReadingProfiles.decode(ReadingProfiles.encode(a))!!
        assertEquals(a, loaded)
        assertFalse(loaded.allows(RegionText("text", 20, 40, 180, 190), 200, 400))
        assertTrue(loaded.allows(RegionText("text", 20, 200, 180, 220), 200, 400))
        for (raw in listOf(null, "", "1|2|3|4|0|0|true", "-1|0|1|2|2|2|false", "1|2|3|4|6|6|no"))
            assertNull(ReadingProfiles.decode(raw))
    }

    @Test fun scopeOverridesOnlySameSource() {
        val global = Glossary.parse("Dark Knight = 黑骑士\nAsh = 灰\nDark = 暗")
        val local = Glossary.parse("ASH = 小智\nDark = 黑")
        val merged = TermLibrary.merge(local, global)
        assertEquals("黑骑士 小智 黑", Glossary.preReplace("Dark Knight Ash Dark", merged))
        assertEquals("灰", TermLibrary.exact(global, "Ash"))
        assertNotEquals(Glossary.fingerprint(merged), Glossary.fingerprint(global))
    }

    @Test fun filesRoundTripAndKeepExistingChoices() {
        val items = listOf(Glossary.Entry("Ash, \"A\"", "小智"), Glossary.Entry("RPG", "RPG"),
            Glossary.Entry("Test", "甲 = 乙"))
        for (json in listOf(true, false)) {
            val restored = TermFile.read("\uFEFF" + TermFile.export(items, json))
            assertEquals(items, restored)
            val raw = TermFile.append("# 注释\nRPG = 角色扮演", restored)
            assertTrue(raw.startsWith("# 注释"))
            assertEquals("角色扮演", TermLibrary.exact(Glossary.parse(raw), "RPG"))
        }
    }

    @Test fun badImportsAreAtomic() {
        for (text in listOf("", "x,y,z", "a,", "\"bad,z", "[{}]", "[{\"source\":1,\"target\":\"x\"}]",
            "bad => term,go", (1..501).joinToString("\n") { "x$it,y" })) {
            assertTrue(runCatching { TermFile.read(text) }.isFailure)
        }
    }

    @Test fun protectedLiteralsSurviveWithoutExtraRequests() = runBlocking {
        var calls = 0
        var bad = false
        val fake = object : Translator {
            override suspend fun translate(text: String, targetLang: String, sourceLang: String): Result<String> {
                calls++
                return Result.success(if (bad) "丢失" else text.replace("and", "和").lowercase())
            }
        }
        val wrapped = ProtectedTerms(fake, Glossary.parse("Qingyi = Qingyi\nAsh = 小智"))
        assertEquals("小智", wrapped.translate("Ash", "zh").getOrThrow())
        assertEquals(0, calls)
        assertEquals("Qingyi 和 QINGYI", wrapped.translate("Qingyi and QINGYI", "zh").getOrThrow())
        assertEquals(1, calls)
        bad = true
        assertTrue(wrapped.translate("by Qingyi", "zh").isFailure)
    }

    @Test fun longScrollRequiresTwoConsistentRows() {
        val old = listOf(RegionText("First", 0, 300, 320, 344), RegionText("Second", 0, 356, 320, 400))
        val next = old.map { it.copy(top = it.top - 200, bottom = it.bottom - 200) }
        assertEquals(mapOf(0 to 0, 1 to 1), retainedRows(old, next, true))
        assertTrue(retainedRows(old, next.take(1), true).isEmpty())
        assertTrue(retainedRows(old, next, false).isEmpty())
        assertTrue(retainedRows(old, next + next, true).isEmpty())
    }

    @Test fun fontStaysStillUntilARealResize() {
        assertEquals(48, ReadingFont.steady(48, 52, 3f, null))
        assertEquals(52, ReadingFont.steady(48, 52, 3f, 52))
        assertEquals(36, ReadingFont.steady(48, 36, 3f, null))
    }

    @Test fun iconTrimRequiresEdgeAndOverlap() {
        val row = RegionText("profile", 0, 20, 400, 60)
        val icons = listOf(RegionText("", 0, 20, 38, 60), RegionText("", 360, 20, 400, 60))
        assertEquals(row.copy(left = 40, right = 358), ImmersivePage.avoidIcons(row, icons))
        assertEquals(row, ImmersivePage.avoidIcons(row, listOf(RegionText("", 130, 20, 170, 60))))
        assertEquals(row, ImmersivePage.avoidIcons(row, listOf(RegionText("", 0, 57, 40, 97))))
    }
}
