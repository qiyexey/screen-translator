package com.hunter.screentranslator.ui

import android.content.Intent
import android.view.View
import android.widget.EditText
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.util.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class AuditProfiles {
    private val pkg = "example.book"
    @Test fun appEditorAndReadingUseTheSameTerms() {
        val intent = Intent().putExtra("appTerms", pkg).putExtra("appLabel", "测试阅读器")
        TermLibrary.save("", "Luna = 月亮")
        Robolectric.buildActivity(GlossaryActivity::class.java, intent).setup().use { screen ->
            val input = screen.get().findViewById<EditText>(R.id.etGlossary)
            assertEquals("", input.text.toString())
            input.setText("Luna = 露娜")
            screen.get().findViewById<View>(R.id.btnSave).performClick()
        }
        assertEquals("Luna = 露娜", TermLibrary.raw(TermLibrary.app(pkg)))
        assertEquals(Scene.DEFAULT, Experience.rule(pkg).scene)
        assertTrue(pkg in ReadingProfiles.choices())
        assertEquals("Luna = 月亮", TermLibrary.raw(""))
        runBlocking {
            // Exact terms are resolved locally without a network call.
            assertEquals("露娜", TranslatorFactory.reading(ReadingRole.NORMAL, pkg, false)
                .translate("Luna", "zh").getOrThrow())
            assertEquals("月亮", TranslatorFactory.reading(ReadingRole.NORMAL, null, false)
                .translate("Luna", "zh").getOrThrow())
        }
    }

    @Test fun appMemoryFallsBackOnlyToGlobal() {
        val base = MemoryKey("ja", "zh", "こんにちは")
        val privateKey = base.copy(pkg = pkg)
        TranslationMemory.save(base, "你好", null)
        TranslationMemory.save(privateKey, "您好", null)
        assertEquals("您好", TranslationMemory.find(base.original, "ja", "zh", pkg))
        assertEquals("你好", TranslationMemory.find(base.original, "ja", "zh", "example.other"))
        assertNull(TranslationMemory.find(base.original, "auto", "zh", pkg))
        assertTrue(TranslationMemory.entries().any { it.first == privateKey })
        TranslationMemory.remove(privateKey)
        assertEquals("你好", TranslationMemory.find(base.original, "ja", "zh", pkg))
    }

    @Test fun savedAreasRespectBlockAndClear() {
        val pkg = "example.blocked"
        val area = ReadingArea(0, 0, 120, 55, 390, 844, true)
        ReadingProfiles.saveArea(pkg, area)
        assertEquals(area, ReadingProfiles.area(pkg))
        assertNull(ReadingProfiles.area(null))
        assertTrue(pkg in ReadingProfiles.choices())
        Experience.save(pkg, AppRule(scene = Scene.BLOCK))
        assertFalse(pkg in ReadingProfiles.choices())
        ReadingProfiles.saveArea(pkg, null)
        assertNull(ReadingProfiles.area(pkg))
    }

    @Test fun topicLibrariesDoNotCrossOver() {
        TermLibrary.save("game", "Luna = 游戏")
        TermLibrary.save("comic", "Luna = 漫画")
        TermLibrary.save("book", "Luna = 小说")
        assertEquals("游戏", TermLibrary.exact(TermLibrary.entries("game"), "Luna"))
        assertEquals("漫画", TermLibrary.exact(TermLibrary.entries("comic"), "Luna"))
        assertEquals("小说", TermLibrary.exact(TermLibrary.entries("book"), "Luna"))
    }
}
