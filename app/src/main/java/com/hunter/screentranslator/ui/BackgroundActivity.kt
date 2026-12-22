package com.hunter.screentranslator.ui

import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.activity.addCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.viewModels
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.hunter.screentranslator.R
import com.hunter.screentranslator.databinding.ActivityBackgroundBinding
import com.hunter.screentranslator.databinding.BackgroundOptionBinding
import com.hunter.screentranslator.util.EdgeToEdge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class BackgroundActivity : BaseActivity() {
    private val model by viewModels<BackgroundModel>()
    private val picker = registerForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) model.select(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = ActivityBackgroundBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        val content = findViewById<View>(android.R.id.content)
        b.topAppBar.setNavigationOnClickListener { finish() }
        val preview = b.topAppBar.menu.add(R.string.theme_preview)
        preview.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        val exitPreview = onBackPressedDispatcher.addCallback(this, enabled = false) {
            b.topAppBar.isVisible = true
            b.controls.isVisible = true
            b.root.contentDescription = null
            b.root.isClickable = false
            isEnabled = false
        }
        b.root.setOnClickListener { exitPreview.handleOnBackPressed() }
        b.root.isClickable = false
        preview.setOnMenuItemClickListener {
            b.controls.isVisible = false
            b.topAppBar.isVisible = false
            b.root.isClickable = true
            b.root.contentDescription = getString(R.string.theme_exit_preview)
            exitPreview.isEnabled = true
            toast(getString(R.string.theme_exit_preview))
            true
        }
        val options = BackgroundPreset.entries.associateWith { preset ->
            val option = BackgroundOptionBinding.inflate(layoutInflater, b.presets, true)
            option.title.setText(preset.title)
            option.root.setOnClickListener { model.select(preset) }
            lifecycleScope.launch {
                option.preview.setImageBitmap(withContext(Dispatchers.IO) { preset.decode(4) })
            }
            option.root
        }
        val highlight = themeColor(androidx.appcompat.R.attr.colorPrimary)
        val outline = themeColor(com.google.android.material.R.attr.colorOutlineVariant)
        b.pick.setOnClickListener {
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        }
        b.reset.setOnClickListener { model.reset() }
        b.save.setOnClickListener { model.save() }
        b.transparency.setLabelFormatter { getString(R.string.theme_percent, it.toInt()) }
        b.transparency.addOnChangeListener { _, value, user ->
            if (user) model.adjust(value.toInt())
        }
        lifecycleScope.launch {
            model.state.collect { state ->
                if (state.saved) {
                    finish()
                    return@collect
                }
                if (state.error != null) {
                    toast(getString(state.error))
                    model.state.value = state.copy(error = null)
                }
                val draft = state.draft
                preview.isVisible = draft != null && !state.busy
                options.forEach { (preset, card) ->
                    val selected = draft?.preset == preset
                    card.isEnabled = !state.busy
                    card.isSelected = selected
                    card.strokeWidth = dp(if (selected) 3 else 1)
                    card.strokeColor = if (selected) highlight else outline
                }
                val current = content.background as? BackgroundDrawable
                if (draft != null && current != null && current.bitmap === draft.image) {
                    current.alpha = backgroundAlpha(draft.transparency)
                } else {
                    content.background = draft?.drawable(this@BackgroundActivity)
                }
                b.progress.isVisible = state.busy
                b.pick.isEnabled = !state.busy
                b.pick.setText(if (draft != null && draft.preset == null) R.string.theme_replace else R.string.theme_pick)
                b.save.isEnabled = !state.busy && state.changed
                b.reset.isEnabled = !state.busy && draft != null
                b.transparency.isEnabled = !state.busy && draft != null
                b.transparency.value = draft?.transparency?.toFloat() ?: DEFAULT_TRANSPARENCY.toFloat()
                b.percent.text = if (draft == null) null else getString(R.string.theme_percent, draft.transparency)
            }
        }
    }
}

internal data class BackgroundState(
    val draft: ThemeBackground? = null,
    val busy: Boolean = true,
    val changed: Boolean = false,
    val saved: Boolean = false,
    val error: Int? = null
)

internal class BackgroundModel : ViewModel() {
    val state = MutableStateFlow(BackgroundState())
    private val initial: Job = viewModelScope.launch {
        state.value = BackgroundState(ThemeBackground.load(), busy = false)
    }

    fun adjust(percent: Int) {
        val current = state.value
        state.value = current.copy(draft = current.draft?.copy(transparency = percent), changed = true)
    }

    fun reset() {
        state.value = BackgroundState(busy = false, changed = true)
    }

    fun select(uri: Uri) = viewModelScope.launch {
        initial.join()
        update(R.string.theme_read_error) { before ->
            val image = ThemeBackground.decode(uri)
            BackgroundState(ThemeBackground(image, before.draft?.transparency ?: DEFAULT_TRANSPARENCY), busy = false, changed = true)
        }
    }

    fun select(preset: BackgroundPreset) = viewModelScope.launch {
        update(R.string.theme_read_error) { before ->
            val image = withContext(Dispatchers.IO) { preset.decode() }
            val draft = ThemeBackground(image, before.draft?.transparency ?: DEFAULT_TRANSPARENCY, preset)
            BackgroundState(draft, busy = false, changed = true)
        }
    }

    fun save() = viewModelScope.launch {
        update(R.string.theme_save_error) { before ->
            ThemeBackground.save(before.draft)
            before.copy(saved = true)
        }
    }

    private suspend fun update(message: Int, block: suspend (BackgroundState) -> BackgroundState) {
        val before = state.value
        if (before.busy) return
        state.value = before.copy(busy = true)
        state.value = try {
            block(before)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            before.copy(error = message)
        }
    }
}
