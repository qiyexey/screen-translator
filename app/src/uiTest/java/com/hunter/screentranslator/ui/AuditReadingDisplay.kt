package com.hunter.screentranslator.ui

import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import com.hunter.screentranslator.overlay.RegionCoverView
import com.hunter.screentranslator.util.ImmersivePage
import com.hunter.screentranslator.util.OverlayInk
import com.hunter.screentranslator.util.ReadingDisplay
import com.hunter.screentranslator.util.RegionText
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
class AuditReadingDisplay {
    @Test fun bottomLabelsAreNotCompressedByShorterOrOffsetOverlay() {
        Robolectric.buildActivity(CenterActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val screen = ReadingDisplay(1080, 2400)
            val label = ImmersivePage.toScreen(RegionText("example", 120, 1410, 492, 1440),
                720, 1600, screen.width, screen.height)
            for (insets in listOf(Rect(), Rect(0, 0, 0, 96), Rect(44, 83, 0, 112), Rect(0, 65, 96, 60))) {
                val view = RegionCoverView(activity, true, true) {}
                parent.addView(view)
                parent.layout(0, 0, screen.width, screen.height)
                view.layout(insets.left, insets.top, screen.width - insets.right, screen.height - insets.bottom)
                val origin = IntArray(2)
                view.getLocationOnScreen(origin)
                val box = Rect(label.left, label.top, label.right, label.bottom)
                view.setLines(listOf(RegionCoverView.Line(box, OverlayInk.fallback)))
                view.showChip(0, "示例")
                assertEquals(Rect(180, 2115, 738, 2160), view.pendingChipBounds(0))
                val child = view.getChildAt(view.childCount - 1)
                val params = child.layoutParams as FrameLayout.LayoutParams
                assertEquals(2115 - origin[1], params.topMargin)
                assertEquals(180 - origin[0], params.marginStart)
                view.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY))
                view.layout(view.left, view.top, view.right, view.bottom)
                assertEquals(2115 - origin[1], child.top)
                assertEquals(45, child.height)
                parent.removeView(view)
            }
        }
    }
}
