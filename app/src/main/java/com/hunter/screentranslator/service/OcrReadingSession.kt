package com.hunter.screentranslator.service

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.overlay.RegionCoverView
import com.hunter.screentranslator.util.FrameGrabber
import com.hunter.screentranslator.util.ImmersivePage
import com.hunter.screentranslator.util.OcrEngine
import com.hunter.screentranslator.util.RegionText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** MediaProjection is owned by LiveTranslateService. Only this session owns the OCR overlays. */
internal class OcrReadingSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val grabber: FrameGrabber,
    private val onReading: (Boolean) -> Unit,
    private val stop: () -> Unit
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val lock = context.getSystemService(KeyguardManager::class.java)
    private val cover = RegionCoverView(context, immersive = true, projection = true) {}
    private var loop: Job? = null
    private val size = (48 * context.resources.displayMetrics.density).toInt()
    private val button = TextView(context).apply {
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.WHITE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xED24344D.toInt())
        }
        setOnClickListener { if (loop == null) startReading() else pause() }
        setOnLongClickListener { stop(); true }
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                pause()
                stop()
            }
        }
    }

    fun attach() {
        ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        cover.visibility = View.INVISIBLE
        cover.attachToWindow(wm)
        val params = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = size / 6
        }
        wm.addView(button, params)
        foreground(OverlayService.ownAppForeground)
    }

    fun foreground(own: Boolean) {
        if (own) pause()
        button.visibility = if (own) View.GONE else View.VISIBLE
        if (loop == null) updateButton(false)
    }

    private fun updateButton(active: Boolean) {
        button.setText(if (active) R.string.immersive_original else R.string.mode_ocr_button)
        button.contentDescription = context.getString(if (active) R.string.mode_ocr_pause else R.string.mode_ocr_play)
    }

    fun pause() {
        loop?.cancel()
        loop = null
        cover.visibility = View.INVISIBLE
        cover.setLines(emptyList())
        button.alpha = 1f
        updateButton(false)
        onReading(false)
    }

    fun close() {
        loop?.cancel()
        loop = null
        runCatching { context.unregisterReceiver(screenOff) }
        cover.detachFromWindow(wm)
        runCatching { wm.removeView(button) }
    }

    private fun unlocked() = power.isInteractive && !lock.isKeyguardLocked

    private fun startReading() {
        if (!unlocked() || OverlayService.ownAppForeground) return
        updateButton(true)
        onReading(true)
        loop = scope.launch {
            val cache = linkedMapOf<String, String>()
            var last: List<RegionText>? = null
            var missed = 0
            try {
                while (isActive && unlocked()) {
                    // Drain old queued frames before hiding our own text and requesting a fresh frame.
                    grabber.discardPending()
                    cover.visibility = View.INVISIBLE
                    button.alpha = 0f
                    delay(200)
                    val page = try {
                        readPage()
                    } finally {
                        button.alpha = 1f
                    }
                    if (!unlocked()) break
                    if (page == null) {
                        if (++missed >= 4) error("No projection frames")
                        delay(400)
                        continue
                    }
                    missed = 0
                    if (page != last) {
                        if (page.isEmpty() && last == null) {
                            Toast.makeText(context, R.string.mode_ocr_empty, Toast.LENGTH_SHORT).show()
                        }
                        cover.setLines(page.map {
                            RegionCoverView.Line(Rect(it.left, it.top, it.right, it.bottom), 0xFF19202B.toInt())
                        })
                        cover.visibility = View.VISIBLE
                        val translator = TranslatorFactory.current()
                        val src = App.prefs.sourceLang
                        val dst = App.prefs.targetLang
                        ImmersivePage.translate(page, cache, { text ->
                            coroutineContext.ensureActive()
                            check(unlocked())
                            withContext(Dispatchers.IO) { translator.translate(text, dst, sourceLang = src) }
                        }) { index, value -> cover.showChip(index, value) }
                        last = page
                    } else cover.visibility = View.VISIBLE
                    delay(App.prefs.liveIntervalMs.toLong().coerceIn(1500L, 5000L))
                }
                stop()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.mode_ocr_error, Toast.LENGTH_LONG).show()
                stop()
            }
        }
    }

    private suspend fun readPage(): List<RegionText>? {
        val w = cover.width
        val h = cover.height
        if (w <= 0 || h <= 0 || !unlocked()) return null
        // Acquire under a non-cancellable owner so a cancelled handoff cannot leak the bitmap.
        val frame = withContext(NonCancellable) {
            withContext(Dispatchers.Default) { grabber.grabRoi(null) }
        } ?: return null
        try {
            coroutineContext.ensureActive()
            button.alpha = 1f
            cover.visibility = View.VISIBLE
            val rows = withContext(NonCancellable) {
                OcrEngine.recognizeFor(frame, App.prefs.sourceLang, OcrEngine.Script.CHINESE)
            }
            coroutineContext.ensureActive()
            if (cover.width != w || cover.height != h) return null
            val nodes = rows.map {
                val r = it.box
                ImmersivePage.toScreen(RegionText(it.text, r.left, r.top, r.right, r.bottom),
                    frame.width, frame.height, w, h)
            }
            return ImmersivePage.select(nodes, w, h, App.prefs.targetLang, App.prefs.skipSameLanguage)
        } finally {
            frame.recycle()
        }
    }
}
