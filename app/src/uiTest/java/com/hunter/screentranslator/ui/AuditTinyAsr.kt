package com.hunter.screentranslator.ui

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.util.Experience
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-port-mdpi")
class AuditTinyAsr {
    private fun View.labels(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).labels() }
        else -> emptyList()
    }

    @Test fun eachSideOffersOwnModelWithoutOverwritingSettingsOrDraft() {
        Experience.store.edit().putString("talk.top", "ja").putString("talk.bottom", "zh").commit()
        App.prefs.tinyAsrLanguage = "en"
        Robolectric.buildActivity(FaceTalkActivity::class.java).setup().use { controller ->
            val screen = controller.get()
            val labels = screen.window.decorView.labels()
            val controls = labels.filter { it.text.toString() == "TinyASR" && it.visibility == View.VISIBLE }
            assertEquals(2, controls.size)
            assertEquals(2, labels.count { it.text.toString() == screen.getString(R.string.talk_mic) })
            val draft = labels.filterIsInstance<EditText>().first()
            draft.setText("draft")
            controls.forEachIndexed { index, button ->
                button.performClick()
                val dialog = ShadowDialog.getLatestDialog()
                val code = if (index == 0) "ja" else "zh"
                val title = screen.getString(R.string.tiny_missing, com.hunter.screentranslator.api.LANG_DISPLAY.getValue(code))
                assertTrue(dialog.window!!.decorView.labels().any { it.text.toString() == title })
                dialog.dismiss()
                assertEquals("en", App.prefs.tinyAsrLanguage)
                assertEquals("draft", draft.text.toString())
            }
        }
    }
}
