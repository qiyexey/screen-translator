package com.hunter.screentranslator.ui

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.hunter.screentranslator.R
import com.hunter.screentranslator.overlay.BallMenu
import com.hunter.screentranslator.overlay.VideoSubtitleView
import com.hunter.screentranslator.util.Experience
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-port-mdpi")
class AuditVideo {
    @Test
    @Config(qualifiers = "zh-rCN-w780dp-h360dp-land-mdpi")
    fun landscapeKeepsBottomAndContextNeedsOptIn() {
        Robolectric.buildActivity(CenterActivity::class.java).setup().use { controller ->
            val screen = controller.get()
            val preview = screen.findViewById<VideoSubtitleView>(R.id.videoPreview)
            val params = preview.layoutParams as android.widget.FrameLayout.LayoutParams
            assertEquals(android.view.Gravity.BOTTOM, params.gravity and android.view.Gravity.VERTICAL_GRAVITY_MASK)
            assertTrue(Experience.bottom)
            val context = screen.findViewById<android.widget.CompoundButton>(R.id.captionContext)
            assertFalse(context.isChecked)
            context.performClick()
            assertTrue(Experience.captionContext)
            screen.findViewById<View>(R.id.captionTerms).performClick()
            val intent = org.robolectric.Shadows.shadowOf(screen).nextStartedActivity
            assertEquals("caption", intent.getStringExtra("topic"))
        }
    }

    private fun View.labels(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).labels() }
        else -> emptyList()
    }

    @Test fun quickMenuDefaultsOnAndRespectsOptOut() {
        val prefs = com.hunter.screentranslator.App.prefs
        assertTrue(prefs.ballQuickMenu)
        prefs.ballQuickMenu = false
        Robolectric.buildActivity(TriggerSettingsActivity::class.java).setup().use { controller ->
            val toggle = controller.get().findViewById<android.widget.CompoundButton>(R.id.swQuickMenu)
            assertFalse(toggle.isChecked)
            assertFalse(prefs.ballQuickMenu)
        }
    }

    @Test fun quickMenuLaunchAndBilingualPresentation() {
        Robolectric.buildActivity(CenterActivity::class.java).setup().use { controller ->
            val screen = controller.get()
            var selected: BallMenu.Action? = null
            val menu = BallMenu(screen, {}) { selected = it }
            menu.labels().single { it.text.toString() == screen.getString(R.string.video_start) }.performClick()
            assertEquals(BallMenu.Action.VIDEO, selected)
            val preview = screen.findViewById<VideoSubtitleView>(R.id.videoPreview)
            var previous = 0f
            for (style in 0..2) {
                Experience.subtitleSize = style
                Experience.subtitleStyle = style
                preview.show("morning", "早上好", true)
                assertEquals(listOf("morning", "早上好"), preview.labels().map { it.text.toString() })
                assertEquals(style == 1, preview.background == null)
                preview.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
                assertTrue(preview.measuredWidth <= 320)
                val size = preview.labels().last().textSize
                assertTrue(size > preview.labels().first().textSize)
                assertTrue(size > previous)
                previous = size
                preview.show("morning", "早上好", false)
                assertEquals(View.GONE, preview.getChildAt(0).visibility)
                preview.show("hello", "", true)
                assertEquals("hello", preview.labels().last().text.toString())
                preview.show("OK", "OK", true)
                assertEquals(View.GONE, preview.getChildAt(0).visibility)
            }
        }
    }
}
