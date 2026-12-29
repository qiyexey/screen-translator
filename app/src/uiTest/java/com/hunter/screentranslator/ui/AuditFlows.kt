package com.hunter.screentranslator.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.text.InputFilter
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.overlay.RegionCoverView
import com.hunter.screentranslator.util.HistoryStore
import com.hunter.screentranslator.util.OverlayInk
import com.hunter.screentranslator.util.ReadingBook
import java.io.File
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class AuditFlows {
    @Test fun burstOfHistoryChangesPersistsTheLatestState() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        fun field(name: String) = HistoryStore::class.java.getDeclaredField(name).apply { isAccessible = true }
        val cache = field("cache")
        val storage = field("storageFile")
        val writer = field("io").get(null) as java.util.concurrent.ExecutorService
        val originalFile = storage.get(null)
        val originalCache = cache.get(null)
        val temp = File.createTempFile("history-test", ".json", context.cacheDir)
        try {
            storage.set(null, temp)
            cache.set(null, mutableListOf<HistoryStore.Item>())
            synchronized(HistoryStore) {
                repeat(200) { HistoryStore.add("line $it", "result $it", "test", "zh", "offline") }
                val items = HistoryStore.all()
                HistoryStore.toggleFavorite(items.first().id)
                HistoryStore.delete(items.last().id)
            }
            val expected = HistoryStore.all()
            writer.submit {}.get(10, java.util.concurrent.TimeUnit.SECONDS)
            cache.set(null, null)
            assertEquals(199, expected.size)
            assertTrue(expected.first().favorite)
            assertEquals(expected, HistoryStore.all())
        } finally {
            cache.set(null, originalCache)
            storage.set(null, originalFile)
            temp.delete()
        }
    }

    @Test fun fullHistoryOnlyCreatesVisibleRowsAndRebindsWhenScrolled() {
        val cache = HistoryStore::class.java.getDeclaredField("cache").apply { isAccessible = true }
        val previous = cache.get(null)
        val rows = MutableList(500) { i ->
            HistoryStore.Item(i.toLong(), "original $i", "result $i", "test", "zh", "local", 1L, false)
        }
        cache.set(null, rows)
        try {
            Robolectric.buildActivity(HistoryActivity::class.java).setup().use { ctrl ->
                val list = ctrl.get().findViewById<RecyclerView>(R.id.listBox)
                fun layout() {
                    list.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
                    list.layout(0, 0, 390, 600)
                }
                layout()
                assertEquals(500, list.adapter?.itemCount)
                assertTrue(list.childCount in 1..20)
                list.scrollToPosition(499)
                layout()
                val last = requireNotNull(list.findViewHolderForAdapterPosition(499))
                assertEquals("result 499", last.itemView.findViewById<TextView>(R.id.tvTranslated).text.toString())
                ctrl.get().findViewById<EditText>(R.id.etSearch).setText("no-match")
                assertEquals(View.GONE, list.visibility)
            }
        } finally {
            cache.set(null, previous)
        }
    }

    @Test fun selectionWithoutOverlayPermissionKeepsEvenOneCharacter() {
        ShadowSettings.setCanDrawOverlays(false)
        val intent = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, " 雪 ")
        Robolectric.buildActivity(ProcessTextActivity::class.java, intent).setup().use { ctrl ->
            val next = shadowOf(ctrl.get()).nextStartedActivity
            assertEquals(TranslateInputActivity::class.java.name, next.component?.className)
            assertEquals(Intent.ACTION_SEND, next.action)
            assertEquals("雪", next.getStringExtra(Intent.EXTRA_TEXT))
            assertTrue(ctrl.get().isFinishing)
        }
    }

    @Test fun inputSurvivesRecreationWithoutSubmittingAgain() {
        Robolectric.buildActivity(TranslateInputActivity::class.java).setup().use { ctrl ->
            val model = ViewModelProvider(ctrl.get())[InputTranslationModel::class.java]
            var calls = 0
            model.submit("Hello", App.prefs.translationConfiguration()) {
                calls++
                Result.success("你好")
            }
            ctrl.get().findViewById<EditText>(R.id.etInput).setText("Hello")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(620))
            assertEquals(1, calls)
            val previous = model.state.value
            assertEquals("你好", previous.result?.getOrNull())
            ctrl.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Hello", ctrl.get().findViewById<EditText>(R.id.etInput).text.toString())
            assertSame(previous, ViewModelProvider(ctrl.get())[InputTranslationModel::class.java].state.value)
            assertEquals("你好", ctrl.get().findViewById<TextView>(R.id.tvResult).text.toString())
            assertTrue(ctrl.get().findViewById<View>(R.id.btnCopy).isEnabled)
        }
    }

    @Test fun filteredPasteUsesInsertedLength() {
        Robolectric.buildActivity(TranslateInputActivity::class.java).setup().use { ctrl ->
            val activity = ctrl.get()
            val edit = activity.findViewById<EditText>(R.id.etInput)
            edit.filters = arrayOf(InputFilter.LengthFilter(4))
            edit.setText("ab")
            edit.setSelection(1)
            activity.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("sample", "12345"))
            activity.findViewById<View>(R.id.btnPaste).performClick()
            assertEquals("a12b", edit.text.toString())
            assertEquals(3, edit.selectionStart)
            edit.setText("")
        }
    }

    @Test fun subtitleExportIsAnExactSingleUseSnapshotAcrossRecreation() {
        Robolectric.buildActivity(CenterActivity::class.java).setup().use { ctrl ->
            val model = ViewModelProvider(ctrl.get())[SubtitleExportModel::class.java]
            assertTrue(model.prepare("first cue"))
            ctrl.recreate()
            val after = ViewModelProvider(ctrl.get())[SubtitleExportModel::class.java]
            assertEquals("first cue", after.take())
            assertEquals("", after.take())
            assertFalse(after.prepare(""))
        }
    }

    @Test fun previewMasksOnlyTheOccupiedSpaceEvenInRtl() {
        Robolectric.buildActivity(CenterActivity::class.java).setup().use { ctrl ->
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                val view = RegionCoverView(ctrl.get(), true, true) {}
                view.layoutDirection = direction
                view.layout(0, 0, 390, 844)
                val rect = Rect(16, 80, 184, 118)
                view.setLines(listOf(RegionCoverView.Line(rect, OverlayInk.fallback, extra = 140)))
                view.showChip(0, "好")
                assertEquals(rect, view.pendingChipBounds(0))
                assertNull(view.pendingChipBounds(1))
            }
        }
    }

    @Test fun pdfWithEmptyOcrCanBeRetriedFromTranslatedTab() {
        Robolectric.buildActivity(ReadingBookActivity::class.java).setup().use { ctrl ->
            val activity = ctrl.get()
            fun field(name: String) = activity.javaClass.getDeclaredField(name).apply { isAccessible = true }
            val pdf = ReadingBook.Pdf(File.createTempFile("mock", ".pdf", activity.cacheDir), 1)
            field("book").set(activity, pdf)
            field("pageReady").setBoolean(activity, true)
            field("documentMode").setInt(activity, 1)
            val constructor = activity.javaClass.declaredClasses.single { it.simpleName == "DocumentText" }
                .declaredConstructors.single { it.parameterCount == 4 }.apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val cache = field("documentCache").get(activity) as MutableMap<Int, Any>
            cache[0] = constructor.newInstance(emptyList<String>(), emptyList<Any>(), emptyList<String>(), null)
            val update = activity.javaClass.getDeclaredMethod("update").apply { isAccessible = true }
            update.invoke(activity)
            val action = field("pageAction").get(activity) as TextView
            assertEquals(View.VISIBLE, action.visibility)
            assertEquals(activity.getString(R.string.reader_retry), action.text.toString())
            field("documentMode").setInt(activity, 0)
            update.invoke(activity)
            assertEquals(View.GONE, action.visibility)
        }
    }
}
