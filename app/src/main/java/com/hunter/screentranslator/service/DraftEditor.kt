package com.hunter.screentranslator.service

import android.accessibilityservice.AccessibilityService
import android.app.AlertDialog
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.LANG_DISPLAY
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.util.Experience
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DraftEditor(private val service: AccessibilityService, private val scope: CoroutineScope) {
    private data class Field(val pkg: String, val node: AccessibilityNodeInfo, val text: String)
    private var undo: Pair<Field, String>? = null
    private var expiry: Job? = null
    private var task: Job? = null
    private var dialog: AlertDialog? = null
    private var owner: String? = null

    fun windowChanged(pkg: String?) {
        if (pkg != owner) clear()
    }

    fun clear() {
        task?.cancel()
        expiry?.cancel()
        dialog?.dismiss()
        dialog = null
        owner = null
        undo = null
    }

    private fun focused(): Field? {
        // A non-focusable floating menu can briefly become the active accessibility window.
        // Only consult the application window that still owns input focus.
        val window = service.windows.firstOrNull {
            it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
        }
        val root = (window?.root ?: service.rootInActiveWindow) ?: return null
        val node = (root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)) ?: return null
        if (root.windowId != node.windowId || !node.refresh()) return null
        val pkg = node.packageName?.toString() ?: return null
        if (root.packageName?.toString() != pkg || pkg == service.packageName ||
            !App.prefs.autoTranslateAllowedIn(pkg)) return null
        if (node.isPassword || !node.isEnabled || !node.isFocused || !node.isEditable)
            return null
        if (!node.isVisibleToUser) return null
        if (node.isShowingHintText) return null
        val text = node.text?.toString()?.takeIf { it.isNotBlank() } ?: return null
        return Field(pkg, node, text)
    }

    private fun message(id: Int) = Toast.makeText(service, id, Toast.LENGTH_SHORT).show()

    private fun show(builder: AlertDialog.Builder) {
        val view = builder.create()
        view.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog = view
        view.setOnDismissListener { if (dialog === view) dialog = null }
        runCatching { view.show() }.onFailure {
            dialog = null
            message(R.string.draft_window_error)
        }
    }

    private fun replace(before: Field, value: String, remember: Boolean) {
        val live = focused()
        if (live != before || live.node.windowId != before.node.windowId ||
            !live.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            })) {
            message(R.string.v2_draft_changed)
            return
        }
        undo = if (remember) before.copy(text = value) to before.text else null
        expiry?.cancel()
        expiry = scope.launch(Dispatchers.Main) {
            delay(60_000)
            undo = null
        }
    }

    fun chatDraftReady(): Boolean {
        val pkg = service.rootInActiveWindow?.packageName?.toString() ?: return false
        return Experience.rule(pkg).scene == com.hunter.screentranslator.util.Scene.CHAT && focused() != null
    }

    fun open() {
        task?.cancel()
        dialog?.dismiss()
        task = scope.launch(Dispatchers.Main) {
            delay(180)
            val field = focused() ?: return@launch message(R.string.v2_draft_bad)
            preview(field)
        }
    }

    private fun preview(field: Field) {
        owner = field.pkg
        val lang = Experience.rule(field.pkg).reply.ifBlank { Experience.reply }
        val builder = AlertDialog.Builder(service)
            .setTitle(service.getString(R.string.v2_draft_intro, LANG_DISPLAY[lang] ?: lang))
            .setMessage(service.getString(R.string.v2_draft_notice) + "\n\n" + field.text.take(400))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.v2_draft_go) { _, _ -> translate(field, lang) }
        undo?.takeIf { it.first == field }?.let { previous ->
            builder.setNeutralButton(R.string.v2_draft_undo) { _, _ -> replace(field, previous.second, false) }
        }
        show(builder)
    }

    private fun translate(field: Field, lang: String) {
        task = scope.launch(Dispatchers.Main) {
            if (focused() != field) return@launch message(R.string.v2_draft_changed)
            val progress = AlertDialog.Builder(service).setMessage(R.string.v2_draft_wait)
                .setNegativeButton(android.R.string.cancel) { _, _ -> task?.cancel() }
                .setCancelable(false)
            show(progress)
            val result = try {
                withContext(Dispatchers.IO) { TranslatorFactory.draft().translate(field.text, lang, com.hunter.screentranslator.api.SOURCE_AUTO).getOrThrow() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            } finally {
                if (task === coroutineContext[Job]) dialog?.dismiss()
            }
            if (result.isBlank()) return@launch message(R.string.v2_draft_failed)
            if (focused() != field) return@launch message(R.string.v2_draft_changed)
            show(AlertDialog.Builder(service).setTitle(R.string.v2_draft_preview)
                .setMessage(result).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.v2_draft_replace) { _, _ -> replace(field, result, true) })
        }
    }
}
