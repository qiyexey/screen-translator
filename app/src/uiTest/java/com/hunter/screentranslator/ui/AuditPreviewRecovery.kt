package com.hunter.screentranslator.ui

import com.hunter.screentranslator.App
import com.hunter.screentranslator.api.TinyAsr
import com.hunter.screentranslator.util.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditPreviewRecovery {
    @Test fun readerInvalidatesOnBothTermLibrariesAndMemoryEdits() {
        var snapshot = App.prefs.readerConfiguration()
        fun changed() {
            val next = App.prefs.readerConfiguration()
            assertNotEquals(snapshot, next)
            snapshot = next
        }
        TermLibrary.save("book", "Sky=天空")
        changed()
        TermLibrary.save("comic", "Sky=天")
        changed()
        val key = MemoryKey("en", "zh", "Sky")
        TranslationMemory.save(key, "蓝天", null)
        changed()
        TranslationMemory.remove(key)
        changed()
        assertEquals(snapshot, App.prefs.readerConfiguration())
    }

    @Test fun newSecretsNeverFallBackToPlaintext() {
        val app = App.instance
        val file = app.getSharedPreferences("screen_translator_secrets", 0)
        val prefs = App.prefs
        file.edit().putString("api_key", "old-test-value").apply()
        assertTrue(prefs.hasLegacySecrets())
        prefs.migrateSecrets()
        assertEquals("old-test-value", prefs.apiKey)
        prefs.apiKey = "new-test-value"
        assertEquals("new-test-value", prefs.apiKey)
        assertNotEquals("new-test-value", file.getString("api_key", null))
        if (prefs.hasTemporarySecrets) assertEquals("old-test-value", file.getString("api_key", null))
        prefs.apiKey = ""
        assertFalse(prefs.hasTemporarySecrets)
        assertFalse(prefs.hasLegacySecrets())
    }

    @Test fun tinyAsrDistinguishesTruncatedAndFailedPacksFromLegacyDownloads() {
        val app = App.instance
        val rev = TinyAsr::class.java.getDeclaredField("REV").apply { isAccessible = true }.get(null)
        val dir = app.noBackupFilesDir.resolve("tinyasr/$rev")
        dir.mkdirs()
        val info = app.getSharedPreferences("tinyasr.$rev", 0)
        val model = TinyAsr.model("en")
        dir.resolve("silero_vad.onnx").writeBytes(ByteArray(8))
        dir.resolve(model).writeBytes(ByteArray(16))
        assertEquals(0, TinyAsr.remaining(app, "en"))
        info.edit().putLong(model, 32L).apply()
        assertTrue(TinyAsr.remaining(app, "en") in 1 until TinyAsr.repairBytes("en"))
        info.edit().putBoolean("failed.$model", true).apply()
        assertEquals(TinyAsr.repairBytes("ru"), TinyAsr.remaining(app, "ru"))
    }
}
