package com.hunter.screentranslator.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckedTextView
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.R
import com.hunter.screentranslator.util.Experience
import kotlin.math.roundToInt

private const val PALETTE_KEY = "theme_palette"

private enum class Palette(@StringRes val label: Int, @StyleRes val overlay: Int) {
    JADE(R.string.theme_jade, R.style.PaletteJade),
    OCEAN(R.string.theme_ocean, R.style.PaletteOcean),
    IRIS(R.string.theme_iris, R.style.PaletteIris),
    ROSE(R.string.theme_rose, R.style.PaletteRose),
    AMBER(R.string.theme_amber, R.style.PaletteAmber),
    SLATE(R.string.theme_slate, R.style.PaletteSlate);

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

    protected fun showPalettePicker() {
        val dialog = MaterialAlertDialogBuilder(this)
        val density = resources.displayMetrics.density
        val adapter = object : BaseAdapter() {
            override fun getCount() = Palette.entries.size
            override fun getItem(position: Int) = Palette.entries[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? CheckedTextView ?: layoutInflater.inflate(
                    R.layout.palette_option, parent, false
                ) as CheckedTextView
                val option = getItem(position)
                val attrs = obtainStyledAttributes(option.overlay, intArrayOf(
                    R.attr.heroEnd, R.attr.heroMiddle, R.attr.heroStart
                ))
                val colors = try {
                    IntArray(3) { attrs.getColor(2 - it, 0) }
                } finally {
                    attrs.recycle()
                }
                val sample = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors).apply {
                    cornerRadius = 10 * density
                    setSize((64 * density).roundToInt(), (32 * density).roundToInt())
                }
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(sample, null, null, null)
                row.setText(option.label)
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
