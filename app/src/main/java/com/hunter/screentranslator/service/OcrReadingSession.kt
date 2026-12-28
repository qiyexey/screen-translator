package com.hunter.screentranslator.service

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.os.SystemClock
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
import com.hunter.screentranslator.util.ScreenOcr
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.appearance
import com.hunter.screentranslator.util.blankRight
import com.hunter.screentranslator.util.RegionText
import com.hunter.screentranslator.util.ReadingMotion
import com.hunter.screentranslator.util.CoverMotion
import com.hunter.screentranslator.util.ReadingDelta
import com.hunter.screentranslator.util.ReadingProbe
import com.hunter.screentranslator.util.ReadingRole
import com.hunter.screentranslator.api.Translator
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.math.roundToInt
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
    private val cache = linkedMapOf<String, String>()
    private var area: com.hunter.screentranslator.util.ReadingArea? = null
    private var panel: com.hunter.screentranslator.overlay.ReadingPanel? = null
    private var peeking = false
    private var settleUntil = 0L
    private var tapPending = false
    private val singleTap = Runnable {
        tapPending = false
        if (panel == null && loop != null) pause()
    }
    private val size = (48 * context.resources.displayMetrics.density).toInt()
    @Suppress("ClickableViewAccessibility")
    private val button = TextView(context).apply {
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.WHITE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xED24344D.toInt())
        }
        setOnClickListener {
            when {
                panel != null -> Unit
                loop == null -> startReading()
                tapPending -> {
                    removeCallbacks(singleTap)
                    tapPending = false
                    openPanel()
                }
                else -> {
                    tapPending = true
                    postDelayed(singleTap, android.view.ViewConfiguration.getDoubleTapTimeout().toLong())
                }
            }
        }
        setOnLongClickListener {
            if (loop == null) stop() else {
                peeking = true
                cover.setPeek(true)
            }
            true
        }
        setOnTouchListener { _, event ->
            if (peeking && (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                    event.actionMasked == android.view.MotionEvent.ACTION_CANCEL)) {
                peeking = false
                cover.setPeek(false)
                settleUntil = SystemClock.elapsedRealtime() + 180
            }
            false
        }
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

    private fun openPanel() {
        if (!unlocked() || panel != null) return
        loop?.cancel()
        loop = null
        cover.visibility = View.INVISIBLE
        button.visibility = View.GONE
        panel = com.hunter.screentranslator.overlay.ReadingPanel(context, cover, null, App.prefs.targetLang,
            area, cache, { next ->
                panel = null
                area = next
                cover.setLines(emptyList())
                button.visibility = View.VISIBLE
                if (unlocked() && !OverlayService.ownAppForeground) startReading() else pause()
            }, stop)
        panel?.show()
    }

    private fun resetControls() {
        button.removeCallbacks(singleTap)
        tapPending = false
        panel?.close()
        panel = null
        peeking = false
        cover.setPeek(false)
        cache.clear()
    }

    fun pause() {
        resetControls()
        button.visibility = if (OverlayService.ownAppForeground) View.GONE else View.VISIBLE
        loop?.cancel()
        loop = null
        cover.visibility = View.INVISIBLE
        cover.setLines(emptyList())
        updateButton(false)
        onReading(false)
    }

    fun close() {
        resetControls()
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
            cover.readingStyle = com.hunter.screentranslator.util.ReadingStyle.load(null)
            var idleSince = SystemClock.elapsedRealtime()
            var last: Page? = null
            val motion = ReadingMotion()
            var coverMotion: CoverMotion? = null
            var original: ReadingProbe? = null
            var shifts = emptyMap<Int, Int>()
            var waitingSince = SystemClock.elapsedRealtime()
            suspend fun poll() = withContext(Dispatchers.Default) { grabber.pollReading(area) }
            suspend fun changed(): Boolean {
                if (peeking || SystemClock.elapsedRealtime() < settleUntil) return false
                val frame = poll()
                val now = SystemClock.elapsedRealtime()
                if (frame != null) waitingSince = 0L
                if (waitingSince != 0L && now - waitingSince > 5000) error("No projection frames")
                val visible = coverMotion
                if (visible != null) {
                    if (!visible.shouldHide(frame, now) { changedBox ->
                            hasNewText(changedBox, visible, last)
                        }) return false
                    coverMotion = null
                    cover.visibility = View.INVISIBLE
                    motion.awaitOriginal()
                    waitingSince = now
                    idleSince = now
                    delay(100)
                    return true
                }
                if (frame == null || !motion.observe(frame, now)) return false
                idleSince = now
                val base = original
                val page = last
                if (cover.visibility != View.VISIBLE) return true
                if (base != null && page != null) {
                    val w = cover.width
                    val h = cover.height
                    val moved = withContext(Dispatchers.Default) {
                        shifts.mapNotNull { (i, prior) ->
                            ensureActive()
                            base.follow(frame, page.labels[i], w, h, prior)?.let { i to it }
                        }.toMap()
                    }
                    shifts = moved
                    val boxes = page.lines.mapIndexed { i, line ->
                        Rect(line.box).apply { offset(0, moved[i] ?: 0) }
                    }
                    val retained = moved.keys.filter { i ->
                        val row = page.labels[i]
                        area?.allows(row.copy(top = boxes[i].top, bottom = boxes[i].bottom), w, h) != false
                    }
                    cover.retainRows(boxes, retained.associateWith { it })
                    if (!cover.hasTranslations) cover.visibility = View.INVISIBLE
                } else cover.visibility = View.INVISIBLE
                return true
            }
            try {
                while (isActive && unlocked()) {
                    delay(if (SystemClock.elapsedRealtime() - idleSince > 3000) 180L else 85L)
                    if (peeking || SystemClock.elapsedRealtime() < settleUntil) continue
                    if (changed()) continue
                    val now = SystemClock.elapsedRealtime()
                    if (!motion.ready(now)) continue

                    val w = cover.width
                    val h = cover.height
                    val page = readPage(last) ?: continue
                    if (!unlocked()) break
                    if (changed()) continue
                    val previous = last
                    val matches = mutableMapOf<Int, Int>()
                    val prior = previous?.labels?.mapIndexed { index, label ->
                        val dy = shifts[index] ?: 0
                        label.copy(top = label.top + dy, bottom = label.bottom + dy) to index
                    }?.toMap().orEmpty()
                    for ((index, label) in page.labels.withIndex()) {
                        val from = prior[label] ?: continue
                        val old = cover.retainedLine(from) ?: continue
                        val updated = page.lines[index]
                        if (old.translationKey == updated.translationKey && old.role == updated.role &&
                            old.box == updated.box && old.source == updated.source && old.readingSize == updated.readingSize &&
                            old.extra == updated.extra && old.centered == updated.centered &&
                            old.fill === updated.fill && old.ink.similar(updated.ink)) matches[index] = from
                    }
                    val missing = page.labels.indices.filterNot { matches.containsKey(it) }
                    val translated = linkedMapOf<Int, String>()
                    if (missing.isNotEmpty()) {
                        val translators = mutableMapOf<ReadingRole, Translator>()
                        val src = App.prefs.sourceLang
                        val dst = App.prefs.targetLang
                        val valid = coroutineScope {
                            val request = async {
                                page.presentation.plan.render(missing, cache, { role, text ->
                                    val translator = translators.getOrPut(role) { TranslatorFactory.reading(role) }
                                    coroutineContext.ensureActive()
                                    check(unlocked())
                                    withContext(Dispatchers.IO) { translator.translate(text, dst, sourceLang = src) }
                                }) { index, value -> translated[index] = value }
                            }
                            while (!request.isCompleted) {
                                delay(85)
                                if (!unlocked() || changed()) {
                                    request.cancel()
                                    return@coroutineScope false
                                }
                            }
                            request.await()
                            true
                        }
                        if (!valid) continue
                    }
                    if (changed()) continue
                    if (!unlocked()) break
                    if (w != cover.width || h != cover.height) continue
                    if (page.labels.isEmpty() && last == null) {
                        Toast.makeText(context, R.string.mode_ocr_empty, Toast.LENGTH_SHORT).show()
                    }
                    cover.retainRows(page.lines.map { it.box }, matches)
                    cover.updateLines(page.lines)
                    translated.forEach { (index, value) -> cover.showChip(index, value) }
                    last = page
                    original = motion.reference
                    shifts = page.labels.indices.filter { cover.retainedLine(it) != null }.associateWith { 0 }
                    if (!cover.hasTranslations) {
                        motion.published(null)
                        continue
                    }
                    cover.visibility = View.VISIBLE
                    delay(180)
                    var rendered = poll()
                    if (rendered == null) {
                        delay(160)
                        rendered = poll()
                    }
                    val masks = shifts.keys.map { i ->
                        val line = page.lines[i]
                        val r = cover.visibleChipBounds(i) ?: line.box
                        RegionText("", r.left * grabber.frameWidth / w - 3, r.top * grabber.frameHeight / h - 3,
                            r.right * grabber.frameWidth / w + 3, r.bottom * grabber.frameHeight / h + 3)
                    }
                    val before = original
                    val included = rendered != null && before != null && before.differs(rendered, inside = masks)
                    if (motion.movedOutside(rendered, masks)) {
                        cover.visibility = View.INVISIBLE
                        if (included) {
                            motion.awaitOriginal()
                            waitingSince = SystemClock.elapsedRealtime()
                            delay(100)
                        } else motion.observe(rendered, SystemClock.elapsedRealtime())
                        continue
                    }
                    // The visible frame (including small changes around label edges)
                    // is the baseline. Rechecking the pre-draw frame creates a loop.
                    if (included) {
                        coverMotion = CoverMotion(rendered, masks, SystemClock.elapsedRealtime())
                    }
                    motion.published(rendered)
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

    private data class Page(
        val labels: List<RegionText>, val presentation: ReadingPresentation,
        val delta: ReadingDelta, val rows: List<OcrEngine.Line>,
        val width: Int, val height: Int, val opacity: Float
    ) {
        val lines get() = presentation.lines
    }

    // Local-only check. Never send a captured translation to an engine. If a
    // new label appears we still use a clean frame for the real translation.
    private suspend fun hasNewText(change: RegionText, visible: CoverMotion, previous: Page?): Boolean {
        if (previous == null || previous.width != cover.width || previous.height != cover.height) return true
        val selection = area
        val target = App.prefs.targetLang
        val model = ScreenOcr.model(App.prefs.sourceLang, target, Experience.script)
        val skipSame = App.prefs.skipSameLanguage
        return withContext(Dispatchers.Default) {
            val full = grabber.readingSnapshot() ?: return@withContext true
            try {
                val crop = Rect(change.left, change.top, change.right, change.bottom)
                crop.inset(-96, -48)
                if (!crop.intersect(0, 0, full.width, full.height)) return@withContext true
                val patch = Bitmap.createBitmap(full, crop.left, crop.top, crop.width(), crop.height())
                val rows = try {
                    withContext(NonCancellable) { ScreenOcr.recognize(patch, model) }
                } finally {
                    if (patch !== full) patch.recycle()
                }
                val candidates = rows.mapNotNull { line ->
                    val box = Rect(line.box).apply { offset(crop.left, crop.top) }
                    if (!box.intersects(change.left, change.top, change.right, change.bottom)) return@mapNotNull null
                    val row = RegionText(line.text, box.left, box.top, box.right, box.bottom)
                    if (!visible.uncovered(row)) return@mapNotNull null
                    if (previous.rows.any { it.text == line.text && Rect.intersects(it.box, box) }) return@mapNotNull null
                    ImmersivePage.toScreen(row, full.width, full.height, previous.width, previous.height)
                }
                ImmersivePage.select(candidates, previous.width, previous.height, target, skipSame,
                    selection, japaneseOcr = model == "ja").isNotEmpty()
            } finally {
                full.recycle()
            }
        }
    }

    private suspend fun scan(
        frame: Bitmap, language: String, delta: ReadingDelta, previous: Page?
    ): List<OcrEngine.Line> {
        val selected = area
        if (selected != null && !selected.exclude) {
            val r = selected.scaled(frame.width, frame.height) ?: return emptyList()
            val w = r.right - r.left
            val h = r.bottom - r.top
            if (w < 32 || h < 32) return emptyList()
            val patch = Bitmap.createBitmap(frame, r.left, r.top, w, h)
            return try {
                ScreenOcr.recognize(patch, language).mapNotNull { row ->
                    val box = Rect(row.box)
                    // A word cut by a selection boundary should not be sent as a complete label.
                    if (box.left <= 0 || box.top <= 0 || box.right >= w || box.bottom >= h) null
                    else OcrEngine.Line(row.text, box.apply { offset(r.left, r.top) })
                }
            } finally {
                if (patch !== frame) patch.recycle()
            }
        }
        val old = previous?.rows.orEmpty()
        val bands = delta.changes(previous?.delta, old.map { it.box.top until it.box.bottom })
            ?: return ScreenOcr.recognize(frame, language)
        if (bands.isEmpty()) return old
        val rows = old.filterTo(mutableListOf()) { row ->
            bands.none { it.first < row.box.bottom && it.last >= row.box.top }
        }
        for (band in bands) {
            val top = maxOf(0, band.first - 64)
            val end = minOf(frame.height, band.last + 65)
            val crop = Bitmap.createBitmap(frame, 0, top, frame.width, end - top)
            val found = try {
                ScreenOcr.recognize(crop, language)
            } finally {
                if (crop !== frame) crop.recycle()
            }
            for (row in found) {
                val box = Rect(row.box).apply { offset(0, top) }
                if (box.bottom <= band.first || box.top > band.last) continue
                // New text spanning the seam can merge with a retained line.
                if (box.top < band.first || box.bottom > band.last + 1) {
                    return ScreenOcr.recognize(frame, language)
                }
                rows.add(OcrEngine.Line(row.text, box))
            }
        }
        return rows.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private suspend fun readPage(previous: Page?): Page? {
        val w = cover.width
        val h = cover.height
        if (w <= 0 || h <= 0 || !unlocked()) return null
        // Acquire under a non-cancellable owner so a cancelled handoff cannot leak the bitmap.
        val frame = withContext(NonCancellable) {
            withContext(Dispatchers.Default) { grabber.readingSnapshot() }
        } ?: return null
        try {
            coroutineContext.ensureActive()
            val language = ScreenOcr.model(App.prefs.sourceLang, App.prefs.targetLang, Experience.script)
            val delta = withContext(Dispatchers.Default) {
                ReadingDelta.capture(frame.width, frame.height, language) { top, count, buffer ->
                    ensureActive()
                    frame.getPixels(buffer, 0, frame.width, 0, top, frame.width, count)
                }
            }
            val rows = withContext(NonCancellable + Dispatchers.Default) {
                scan(frame, language, delta, previous)
            }
            coroutineContext.ensureActive()
            if (cover.width != w || cover.height != h) return null
            val pos = IntArray(2)
            button.getLocationOnScreen(pos)
            val nodes = rows.map {
                val r = it.box
                ImmersivePage.toScreen(RegionText(it.text, r.left, r.top, r.right, r.bottom),
                    frame.width, frame.height, w, h)
            }.filterNot {
                (it.left + it.right) / 2 in pos[0]..(pos[0] + size) &&
                    (it.top + it.bottom) / 2 in pos[1]..(pos[1] + size)
            }
            val labels = ImmersivePage.select(nodes, w, h, App.prefs.targetLang, App.prefs.skipSameLanguage,
                area, japaneseOcr = language == "ja")
            val opacity = cover.wmParams.alpha
            return withContext(Dispatchers.Default) {
                val prior = previous?.takeIf { it.width == w && it.height == h && it.opacity == opacity }
                    ?.let { it.labels.zip(it.lines).toMap() }.orEmpty()
                fun x(value: Int) = (value * frame.width + w / 2) / w
                fun y(value: Int) = (value * frame.height + h / 2) / h
                val lines = labels.map { label ->
                    ensureActive()
                    val box = Rect(label.left, label.top, label.right, label.bottom)
                    val sample = Rect(x(box.left), y(box.top), x(box.right), y(box.bottom))
                    val old = prior[label]?.takeIf { delta.unchanged(previous?.delta, sample.top, sample.bottom) }
                    val look = if (old != null) old else {
                        val sampleLook = frame.appearance(sample, opacity, immersive = true)
                        val source = sampleLook.type?.let {
                            it.copy(size = (it.size.toFloat() * h / frame.height).roundToInt(), inset = 0)
                        }
                        RegionCoverView.Line(box, sampleLook.ink, fill = sampleLook.fill, source = source)
                    }
                    val centered = look.source?.centered == true ||
                        kotlin.math.abs(box.centerX() - w / 2) <= w / 50 && box.width() < w * 0.8f
                    val limit = nodes.asSequence().filter {
                        it.left >= box.right && it.top < box.bottom && it.bottom > box.top
                    }.minOfOrNull { it.left } ?: w
                    val extra = if (centered || area != null) 0 else frame.blankRight(sample, look.ink, x(limit)) * w / frame.width
                    look.copy(extra = extra, centered = centered)
                }
                Page(labels, ReadingPresentation(labels, lines, w, App.prefs.targetLang,
                    cover.resources.displayMetrics.density, ocr = true), delta, rows, w, h, opacity)
            }
        } finally {
            frame.recycle()
        }
    }
}
