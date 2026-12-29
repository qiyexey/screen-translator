package com.hunter.screentranslator.ui

import android.content.res.Configuration
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
open class AuditScreens {
    private fun <T: android.app.Activity> checkScreen(cls: Class<T>) {
        Robolectric.buildActivity(cls).setup().use { ctrl ->
            val config = ctrl.get().resources.configuration
            val wide = this is AuditWideScreens
            assertEquals(if (wide) 35 else 34, Build.VERSION.SDK_INT)
            assertEquals(if (wide) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT,
                config.orientation)
            if (!ctrl.get().isFinishing) ctrl.recreate()
        }
    }
    @Test fun testBackground() = checkScreen(BackgroundActivity::class.java)
    @Test fun testReadingBook() = checkScreen(ReadingBookActivity::class.java)
    @Test fun testFaceTalk() = checkScreen(FaceTalkActivity::class.java)
    @Test fun testCenter() = checkScreen(CenterActivity::class.java)
    @Test fun testMain() = checkScreen(MainActivity::class.java)
    @Test fun testProcessText() = checkScreen(ProcessTextActivity::class.java)
    @Test fun testTranslateInput() = checkScreen(TranslateInputActivity::class.java)
    @Test fun testVoiceTranslate() = checkScreen(VoiceTranslateActivity::class.java)
    @Test fun testImageTranslate() = checkScreen(ImageTranslateActivity::class.java)
    @Test fun testLiveTranslate() = checkScreen(LiveTranslateActivity::class.java)
    @Test fun testCameraTranslate() = checkScreen(CameraTranslateActivity::class.java)
    @Test fun testOnboarding() = checkScreen(OnboardingActivity::class.java)
    @Test fun testSettings() = checkScreen(SettingsActivity::class.java)
    @Test fun testEngineSettings() = checkScreen(EngineSettingsActivity::class.java)
    @Test fun testTriggerSettings() = checkScreen(TriggerSettingsActivity::class.java)
    @Test fun testAppFilter() = checkScreen(AppFilterActivity::class.java)
    @Test fun testGlossary() = checkScreen(GlossaryActivity::class.java)
    @Test fun testTtsSettings() = checkScreen(TtsSettingsActivity::class.java)
    @Test fun testAsrSettings() = checkScreen(AsrSettingsActivity::class.java)
    @Test fun testBallStyle() = checkScreen(BallStyleActivity::class.java)
    @Test fun testPermission() = checkScreen(PermissionActivity::class.java)
    @Test fun testAbout() = checkScreen(AboutActivity::class.java)
    @Test fun testHistory() = checkScreen(HistoryActivity::class.java)
}

@Config(sdk = [35], qualifiers = "zh-rCN-w844dp-h390dp-land-night-mdpi")
class AuditWideScreens : AuditScreens()
