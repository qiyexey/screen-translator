package com.hunter.screentranslator.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckedTextView
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.R
import com.hunter.screentranslator.util.Experience
import kotlin.math.roundToInt

private const val PALETTE_KEY = "theme_palette"

private enum class Palette(@StringRes val label: Int, @StringRes val title: Int, @StyleRes val overlay: Int) {
    JADE(R.string.theme_jade, R.string.scene_ferry, R.style.PaletteJade),
    OCEAN(R.string.theme_ocean, R.string.scene_lighthouse, R.style.PaletteOcean),
    IRIS(R.string.theme_iris, R.string.scene_observatory, R.style.PaletteIris),
    ROSE(R.string.theme_rose, R.string.scene_blossom, R.style.PaletteRose),
    AMBER(R.string.theme_amber, R.string.scene_dunes, R.style.PaletteAmber),
    SLATE(R.string.theme_slate, R.string.scene_alpine, R.style.PaletteSlate);

    companion object {
        fun current(): Palette {
            val saved = Experience.store.getString(PALETTE_KEY, null)
            return entries.firstOrNull { it.name == saved } ?: JADE
        }
    }
}

abstract class ThemedActivity : AppCompatActivity() {
    private lateinit var palette: Palette
    protected val paletteLabel get() = palette.label

    override fun onCreate(savedInstanceState: Bundle?) {
        palette = Palette.current()
        theme.applyStyle(palette.overlay, true)
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        // 从设置返回时，栈里的旧页面也要应用新配色。
        if (palette != Palette.current()) {
            recreate()
            return
        }
        if (this !is BackgroundActivity) {
            lifecycleScope.launch {
                val content = findViewById<View>(android.R.id.content)
                val background = ThemeBackground.load()
                if (background != null || content.background is BackgroundDrawable) {
                    content.background = background?.drawable(this@ThemedActivity)
                }
            }
        }
    }

    protected fun themeScene() = sceneFor(this)

    private fun sceneFor(owner: android.content.Context): android.graphics.drawable.Drawable {
        val value = android.util.TypedValue()
        check(owner.theme.resolveAttribute(R.attr.heroScene, value, true))
        return requireNotNull(AppCompatResources.getDrawable(owner, value.resourceId))
    }

    protected fun showPalettePicker() {
        val dialog = MaterialAlertDialogBuilder(this)
        val density = resources.displayMetrics.density
        val previews = Palette.entries.associateWith { option ->
            val owner = ContextThemeWrapper(this, option.overlay)
            val attrs = owner.obtainStyledAttributes(intArrayOf(R.attr.heroStart, R.attr.heroMiddle, R.attr.heroEnd))
            val colors = try {
                IntArray(3) { attrs.getColor(it, 0) }
            } finally {
                attrs.recycle()
            }
            val w = (80 * density).roundToInt()
            val h = (46 * density).roundToInt()
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors).apply {
                setBounds(0, 0, w, h)
                draw(canvas)
            }
            sceneFor(owner).apply {
                setBounds(w - h * 2, -h / 5, w, h)
                draw(canvas)
            }
            RoundedBitmapDrawableFactory.create(resources, bitmap).apply { cornerRadius = 10 * density }
        }
        val adapter = object : BaseAdapter() {
            override fun getCount() = Palette.entries.size
            override fun getItem(position: Int) = Palette.entries[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? CheckedTextView ?: layoutInflater.inflate(
                    R.layout.palette_option, parent, false
                ) as CheckedTextView
                val option = getItem(position)
                val preview = previews.getValue(option)
                if (parent.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    row.setCompoundDrawablesWithIntrinsicBounds(null, null, preview, null)
                } else {
                    row.setCompoundDrawablesWithIntrinsicBounds(preview, null, null, null)
                }
                val label = getString(option.label)
                val caption = getString(option.title)
                row.text = android.text.SpannableString(label + "\n" + caption).apply {
                    setSpan(android.text.style.RelativeSizeSpan(0.8f), label.length + 1, length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                return row
            }
        }
        dialog.setTitle(R.string.theme_title)
            .setSingleChoiceItems(adapter, palette.ordinal) { picker, index ->
                picker.dismiss()
                val next = adapter.getItem(index)
                if (next != palette) {
                    Experience.store.edit().putString(PALETTE_KEY, next.name).apply()
                    recreate()
                }
            }
            .setNeutralButton(R.string.theme_background) { _, _ ->
                startActivity(Intent(this, BackgroundActivity::class.java))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
