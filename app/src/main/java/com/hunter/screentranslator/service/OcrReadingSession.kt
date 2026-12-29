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
import com.hunter.screentranslator.util.ReadingProgress
import com.hunter.screentranslator.util.ReadingStartup
import com.hunter.screentranslator.util.ReadingPeek
import com.hunter.screentranslator.util.CoverMotion
import com.hunter.screentranslator.util.ReadingPatch
import com.hunter.screentranslator.util.ReadingDelta
import com.hunter.screentranslator.util.ReadingReview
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
    private val cache = com.hunter.screentranslator.util.ReadingCache()
    private var area: com.hunter.screentranslator.util.ReadingArea? = null
    private var panel: com.hunter.screentranslator.overlay.ReadingPanel? = null
    private val peek = ReadingPeek()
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
                peek.set(true, SystemClock.elapsedRealtime())
                cover.setPeek(true)
            }
            true
        }
        setOnTouchListener { _, event ->
            if (peek.held && (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                    event.actionMasked == android.view.MotionEvent.ACTION_CANCEL)) {
                peek.set(false, SystemClock.elapsedRealtime())
                cover.setPeek(false)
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
        cover.updateIncomplete(0)
        button.removeCallbacks(singleTap)
        tapPending = false
        panel?.close()
        panel = null
        peek.set(false, SystemClock.elapsedRealtime())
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
            val tracing = android.util.Log.isLoggable("QingyiOcr", android.util.Log.DEBUG) &&
                context.packageName == "com.hunter.screentranslator.preview" &&
                context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
            var scan = 0
            var polls = 0
            var frames = 0
            var started = SystemClock.elapsedRealtime()
            var beat = started
            var phase = "start"
            var ok = 0
            var failed = 0
            var translatedCount = 0
            var translatedLatin = 0
            fun trace(stage: String, counts: String = "") {
                if (!tracing) return
                phase = stage
                android.util.Log.i("QingyiOcr", "scan=$scan stage=$stage frames=$frames/$polls " +
                    "ms=${SystemClock.elapsedRealtime() - started} ok=$ok failed=$failed " +
                    "translated=$translatedCount translatedLatin=$translatedLatin $counts")
            }
            trace("start")
            var idleSince = SystemClock.elapsedRealtime()
            var last: Page? = null
            val motion = ReadingMotion()
            var coverMotion: CoverMotion? = null
            var patch: ReadingPatch? = null
            var patchSource: ReadingProbe? = null
            var original: ReadingProbe? = null
            var shifts = emptyMap<Int, Int>()
            var waitingSince = SystemClock.elapsedRealtime()
            val startup = ReadingStartup()
            suspend fun refreshCapture(): Boolean {
                val refreshed = withContext(Dispatchers.Default) { grabber.refreshReadingSurface() }
                trace(if (refreshed) "surface_refreshed" else "surface_failed")
                if (refreshed) {
                    motion.awaitOriginal()
                    waitingSince = SystemClock.elapsedRealtime()
                }
                return refreshed
            }
            suspend fun poll(): ReadingProbe? {
                while (true) {
                    while (!peek.ready(SystemClock.elapsedRealtime())) {
                        delay(50)
                        if (waitingSince != 0L) waitingSince = SystemClock.elapsedRealtime()
                    }
                    val revision = peek.revision
                    val frame = withContext(Dispatchers.Default) { grabber.pollReading(area) }
                    if (peek.ready(SystemClock.elapsedRealtime(), revision)) {
                        if (tracing) {
                            polls++
                            if (frame != null) frames++
                            val time = SystemClock.elapsedRealtime()
                            if (time - beat >= 3000) {
                                trace(phase, "heartbeat")
                                beat = time
                            }
                        }
                        return frame
                    }
                }
            }
            suspend fun changed(): Boolean {
                val frame = poll()
                val now = SystemClock.elapsedRealtime()
                if (frame != null) waitingSince = 0L
                if (waitingSince != 0L) {
                    val wait = now - waitingSince
                    if (startup.missing(wait) && refreshCapture()) return true
                    if (wait > 5000) throw NoProjectionFrames()
                }
                val visible = coverMotion
                if (visible != null) {
                    if (!visible.shouldHide(frame, now) { changedBox ->
                            hasNewText(changedBox, visible, last)
                        }) return false
                    coverMotion = null
                    val old = last
                    val crop = old?.let { page ->
                        visible.patch(grabber.frameWidth, grabber.frameHeight, page.rows.map {
                            val r = it.box
                            RegionText("", r.left, r.top, r.right, r.bottom)
                        }, area)
                    }
                    if (crop != null && old.width == cover.width && old.height == cover.height) {
                        val keep = visible.retainedIndices(crop, shifts.keys)
                        if (keep.isNotEmpty()) {
                            patch = crop
                            patchSource = visible.sourceFrame
                            val untouched = keep.size == shifts.size
                            shifts = keep.associateWith { 0 }
                            cover.retainRows(old.lines.map { it.box }, keep.associateWith { it })
                            motion.awaitOriginal()
                            idleSince = now
                            if (untouched) {
                                // There may be no further frame if no overlay had to move.
                                motion.observe(patchSource, now - 300)
                            } else {
                                waitingSince = now
                                delay(100)
                            }
                            return true
                        }
                    }
                    cover.visibility = View.INVISIBLE
                    motion.awaitOriginal()
                    waitingSince = now
                    idleSince = now
                    delay(100)
                    return true
                }
                val activePatch = patch
                if (activePatch != null && frame != null) {
                    // Movement elsewhere invalidates the patch. Never pass a partially
                    // covered capture to full-screen OCR.
                    if (patchSource?.differs(frame, listOf(activePatch.box)) != false) {
                        patch = null
                        patchSource = null
                        cover.visibility = View.INVISIBLE
                        motion.awaitOriginal()
                        waitingSince = now
                        delay(100)
                        return true
                    }
                    return motion.observe(frame, now)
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
                    if (changed()) continue
                    val now = SystemClock.elapsedRealtime()
                    if (!motion.ready(now)) continue

                    val w = cover.width
                    val h = cover.height
                    val partial = patch
                    if (tracing) {
                        started = now
                        scan++
                        ok = 0
                        failed = 0
                        translatedCount = 0
                        translatedLatin = 0
                        trace("scan", "patch=${partial != null} selected=${area != null}")
                    }
                    val page = readPage(last, partial, tracing)
                    if (page == null) {
                        trace("snapshot_unavailable")
                        if (partial != null) {
                            patch = null
                            patchSource = null
                            cover.visibility = View.INVISIBLE
                            motion.awaitOriginal()
                            waitingSince = SystemClock.elapsedRealtime()
                            delay(100)
                        }
                        continue
                    }
                    if (!unlocked()) break
                    fun latin(value: String) = value.count { it in 'a'..'z' || it in 'A'..'Z' } >= 4
                    if (tracing) trace("recognized", "rows=${page.rows.size} latinRows=${page.rows.count { latin(it.text) }}" +
                        " kept=${page.labels.size} keptLatin=${page.labels.count { latin(it.text) }}")
                    if (changed()) {
                        trace("changed_after_scan")
                        continue
                    }
                    val blank = page.rows.isEmpty() && partial == null && area == null &&
                        motion.reference?.nearlyUniform() == true
                    if (startup.scanned(page.rows.isEmpty(), blank) && refreshCapture()) continue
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
                    val staged = mutableSetOf<Int>()
                    val canStage = partial == null && matches.isEmpty() && cover.visibility != View.VISIBLE
                    var progress: ReadingProgress? = null
                    fun mask(r: Rect) = RegionText("", r.left * grabber.frameWidth / w - 3,
                        r.top * grabber.frameHeight / h - 3, r.right * grabber.frameWidth / w + 3,
                        r.bottom * grabber.frameHeight / h + 3)
                    suspend fun invalidated(): Boolean {
                        val guard = progress ?: return changed()
                        val frame = poll()
                        val time = SystemClock.elapsedRealtime()
                        if (w == cover.width && h == cover.height && !guard.moved(frame, time)) return false
                        cover.visibility = View.INVISIBLE
                        cover.setLines(emptyList())
                        shifts = emptyMap()
                        if (guard.included || frame == null) {
                            motion.awaitOriginal()
                            waitingSince = time
                            delay(100)
                        } else motion.observe(frame, time)
                        return true
                    }
                    fun showReady() {
                        if (!canStage || translated.size == staged.size || w != cover.width || h != cover.height) return
                        val source = motion.reference ?: return
                        if (progress == null) {
                            cover.setLines(page.lines)
                            progress = ReadingProgress(source)
                        }
                        val boxes = mutableListOf<RegionText>()
                        for ((index, value) in translated) {
                            if (!staged.add(index)) continue
                            cover.showChip(index, value)
                            cover.pendingChipBounds(index)?.let { boxes.add(mask(it)) }
                        }
                        if (boxes.isNotEmpty()) {
                            progress?.record(boxes, SystemClock.elapsedRealtime())
                            cover.visibility = View.VISIBLE
                            if (tracing) trace("progress", "ready=${staged.size}")
                        }
                    }
                    if (missing.isNotEmpty()) {
                        trace("translate")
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
                                        .also { result ->
                                            if (tracing) {
                                                if (result.getOrNull().isNullOrBlank()) failed++ else ok++
                                            }
                                        }
                                }, viewportHeight = h, allowPanelRetry = true) { index, value ->
                                    translated[index] = value
                                    if (tracing) {
                                        translatedCount++
                                        if (latin(page.labels[index].text)) translatedLatin++
                                    }
                                }
                            }
                            while (!request.isCompleted) {
                                delay(85)
                                if (!unlocked() || invalidated()) {
                                    request.cancel()
                                    return@coroutineScope false
                                }
                                if (!request.isCompleted) showReady()
                            }
                            request.await()
                            true
                        }
                        if (!valid) {
                            trace("translation_cancelled")
                            continue
                        }
                    }
                    if (invalidated()) {
                        trace("changed_before_draw")
                        continue
                    }
                    if (!unlocked()) break
                    if (w != cover.width || h != cover.height) {
                        trace("resized")
                        continue
                    }
                    if (page.labels.isEmpty() && last == null) {
                        Toast.makeText(context, if (blank) R.string.mode_ocr_blank else R.string.mode_ocr_empty, Toast.LENGTH_SHORT).show()
                    }
                    if (progress == null) cover.retainRows(page.lines.map { it.box }, matches)
                    cover.updateLines(page.lines)
                    translated.forEach { (index, value) -> if (index !in staged) cover.showChip(index, value) }
                    last = page
                    cover.updateIncomplete(page.presentation.plan.incomplete)
                    patch = null
                    patchSource = null
                    original = motion.reference
                    shifts = page.labels.indices.filter { cover.retainedLine(it) != null }.associateWith { 0 }
                    if (tracing) trace("prepared", "reused=${matches.size} chips=${shifts.size}")
                    if (!cover.hasTranslations) {
                        if (page.rows.isEmpty()) motion.emptyScan(SystemClock.elapsedRealtime())
                        else motion.published(null)
                        continue
                    }
                    cover.visibility = View.VISIBLE
                    delay(180)
                    var rendered = poll()
                    if (rendered == null) {
                        delay(160)
                        rendered = poll()
                    }
                    var shown = 0
                    var shownLatin = 0
                    val masks = shifts.keys.map { i ->
                        val line = page.lines[i]
                        val visible = cover.visibleChipBounds(i)
                        if (tracing && visible != null && visible.intersects(0, 0, w, h)) {
                            shown++
                            if (latin(page.labels[i].text)) shownLatin++
                        }
                        mask(visible ?: cover.pendingChipBounds(i) ?: line.box)
                    }
                    val before = original
                    if (rendered == null) rendered = progress?.latest
                    val included = partial != null || progress?.included == true ||
                        (rendered != null && before != null && before.differs(rendered, inside = masks))
                    if (motion.movedOutside(rendered, masks)) {
                        trace("hidden_motion")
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
                    val displayed = rendered ?: before
                    if (included && displayed != null) {
                        coverMotion = CoverMotion(displayed, masks, SystemClock.elapsedRealtime())
                    }
                    motion.publishedFrame(rendered, included, SystemClock.elapsedRealtime())
                    if (tracing) trace("published", "shown=$shown shownLatin=$shownLatin")
                }
                stop()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: NoProjectionFrames) {
                trace("no_frames")
                Toast.makeText(context, R.string.mode_ocr_no_frames, Toast.LENGTH_LONG).show()
                stop()
            } catch (_: Exception) {
                trace("error")
                Toast.makeText(context, R.string.mode_ocr_error, Toast.LENGTH_LONG).show()
                stop()
            } finally {
                trace("stop")
            }
        }
    }

    private class NoProjectionFrames : Exception()

    private data class Page(
        val labels: List<RegionText>, val presentation: ReadingPresentation,
        val delta: ReadingDelta?, val rows: List<OcrEngine.Line>,
        val width: Int, val height: Int, val opacity: Float
    ) {
        val lines get() = presentation.lines
    }

    // Local-only check. Never send a captured translation to an engine. If a
    // new label appears we still use a clean frame for the real translation.
    private suspend fun recognizeScreen(frame: Bitmap, model: String) = ScreenOcr.recognize(
        frame, model, autoScript = App.prefs.sourceLang == "auto" && Experience.script == 0
    )

    private suspend fun hasNewText(change: RegionText, visible: CoverMotion, previous: Page?): Boolean {
        if (previous == null || previous.width != cover.width || previous.height != cover.height) return true
        val selection = area
        val target = App.prefs.targetLang
        val model = ScreenOcr.model(App.prefs.sourceLang, target, Experience.script)
        val skipSame = App.prefs.skipSameLanguage
        return withContext(Dispatchers.Default) {
            val width = grabber.frameWidth
            val height = grabber.frameHeight
            val crop = Rect(change.left, change.top, change.right, change.bottom)
            crop.inset(-96, -48)
            if (!crop.intersect(0, 0, width, height)) return@withContext true
            val patch = grabber.readingSnapshot(crop) ?: return@withContext true
            try {
                val rows = withContext(NonCancellable) { recognizeScreen(patch, model) }
                val candidates = rows.mapNotNull { line ->
                    val box = Rect(line.box).apply { offset(crop.left, crop.top) }
                    if (!box.intersects(change.left, change.top, change.right, change.bottom)) return@mapNotNull null
                    val row = RegionText(line.text, box.left, box.top, box.right, box.bottom)
                    if (!visible.uncovered(row)) return@mapNotNull null
                    if (previous.rows.any { it.text == line.text && Rect.intersects(it.box, box) }) return@mapNotNull null
                    ImmersivePage.toScreen(row, width, height, previous.width, previous.height)
                }
                ImmersivePage.select(candidates, previous.width, previous.height, target, skipSame,
                    selection, japaneseOcr = model == "ja").isNotEmpty()
            } finally {
                patch.recycle()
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
                recognizeScreen(patch, language).mapNotNull { row ->
                    val box = Rect(row.box)
                    // A word cut by a selection boundary should not be sent as a complete label.
                    if (box.left <= 0 || box.top <= 0 || box.right >= w || box.bottom >= h) null
                    else row.copy(box = box.apply { offset(r.left, r.top) })
                }
            } finally {
                if (patch !== frame) patch.recycle()
            }
        }
        val old = previous?.rows.orEmpty()
        if (old.isEmpty()) return recognizeScreen(frame, language)
        val bands = delta.changes(previous?.delta, old.map { it.box.top until it.box.bottom })
            ?: return recognizeScreen(frame, language)
        if (bands.isEmpty()) return old
        val rows = old.filterTo(mutableListOf()) { row ->
            bands.none { it.first < row.box.bottom && it.last >= row.box.top }
        }
        for (band in bands) {
            val top = maxOf(0, band.first - 64)
            val end = minOf(frame.height, band.last + 65)
            val crop = Bitmap.createBitmap(frame, 0, top, frame.width, end - top)
            val found = try {
                recognizeScreen(crop, language)
            } finally {
                if (crop !== frame) crop.recycle()
            }
            for (row in found) {
                val box = Rect(row.box).apply { offset(0, top) }
                if (box.bottom <= band.first || box.top > band.last) continue
                // New text spanning the seam can merge with a retained line.
                if (box.top < band.first || box.bottom > band.last + 1) {
                    return recognizeScreen(frame, language)
                }
                rows.add(row.copy(box = box))
            }
        }
        return rows.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private suspend fun scanPatch(frame: Bitmap, language: String, patch: ReadingPatch, previous: Page): List<OcrEngine.Line>? {
        val b = patch.box
        val updated = ReadingReview.review(frame, recognizeScreen(frame, language), language,
            App.prefs.sourceLang == "auto" && Experience.script == 0).map { line ->
            line.copy(box = Rect(line.box).apply { offset(b.left, b.top) })
        }
        // A new line may extend beyond the old text bounds. Retry on a clean frame.
        if (updated.any { line ->
                val r = line.box
                (b.left > 0 && r.left <= b.left + 1) || (b.right < patch.width && r.right >= b.right - 1) ||
                    (b.top > 0 && r.top <= b.top + 1) || (b.bottom < patch.height && r.bottom >= b.bottom - 1)
            }) return null
        val unchanged = previous.rows.filterNot {
            val r = it.box
            patch.intersects(r.left, r.top, r.right, r.bottom)
        }
        return (unchanged + updated).sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private suspend fun readPage(previous: Page?, patch: ReadingPatch?, tracing: Boolean): Page? {
        val w = cover.width
        val h = cover.height
        if (w <= 0 || h <= 0 || !unlocked()) return null
        // Acquire under a non-cancellable owner so a cancelled handoff cannot leak the bitmap.
        val crop = patch?.box?.let { Rect(it.left, it.top, it.right, it.bottom) }
        val frame = withContext(NonCancellable) {
            withContext(Dispatchers.Default) { grabber.readingSnapshot(crop) }
        } ?: return null
        try {
            coroutineContext.ensureActive()
            val language = ScreenOcr.model(App.prefs.sourceLang, App.prefs.targetLang, Experience.script)
            val fw = patch?.width ?: frame.width
            val fh = patch?.height ?: frame.height
            if (fw != grabber.frameWidth || fh != grabber.frameHeight) return null
            // Retained overlays must never enter the source fingerprint.
            val delta = if (patch != null) null else withContext(Dispatchers.Default) {
                ReadingDelta.capture(frame.width, frame.height, language) { top, count, buffer ->
                    ensureActive()
                    frame.getPixels(buffer, 0, frame.width, 0, top, frame.width, count)
                }
            }
            val rows = withContext(NonCancellable + Dispatchers.Default) {
                if (tracing && patch == null) {
                    val probe = ReadingProbe.columns(frame.width, frame.height) { x ->
                        IntArray(frame.height).also { frame.getPixels(it, 0, 1, x, 0, 1, frame.height) }
                    }
                    android.util.Log.i("QingyiOcr", "stage=snapshot uniform=${probe.nearlyUniform()}")
                }
                val auto = App.prefs.sourceLang == "auto" && Experience.script == 0
                if (patch == null) {
                    val raw = scan(frame, language, requireNotNull(delta), previous)
                    val old = previous?.rows.orEmpty()
                    val reused = if (old.isEmpty()) emptySet() else {
                        val retained = old.associateBy { it.box }
                        raw.indices.filterTo(mutableSetOf()) { retained[raw[it].box] === raw[it] }
                    }
                    val reviewed = ReadingReview.review(frame, raw, language, auto, reused)
                    ReadingReview.stabilize(reviewed, old, delta, previous?.delta)
                } else scanPatch(frame, language, patch, requireNotNull(previous))
            } ?: return null
            coroutineContext.ensureActive()
            if (cover.width != w || cover.height != h) return null
            val pos = IntArray(2)
            button.getLocationOnScreen(pos)
            val nodes = rows.map {
                val r = it.box
                ImmersivePage.toScreen(RegionText(it.text, r.left, r.top, r.right, r.bottom),
                    fw, fh, w, h)
            }.filterNot {
                (it.left + it.right) / 2 in pos[0]..(pos[0] + size) &&
                    (it.top + it.bottom) / 2 in pos[1]..(pos[1] + size)
            }
            val eligible = if (area == null) nodes else nodes.filter { area?.allows(it, w, h) == true }
            val labels = ImmersivePage.select(ScreenOcr.separate(eligible), w, h, App.prefs.targetLang, App.prefs.skipSameLanguage,
                area, japaneseOcr = language == "ja")
            val opacity = cover.wmParams.alpha
            return withContext(Dispatchers.Default) {
                val prior = previous?.takeIf { it.width == w && it.height == h && it.opacity == opacity }
                    ?.let { it.labels.zip(it.lines).toMap() }.orEmpty()
                fun x(value: Int) = (value * fw + w / 2) / w
                fun y(value: Int) = (value * fh + h / 2) / h
                val lines = labels.map { label ->
                    ensureActive()
                    val box = Rect(label.left, label.top, label.right, label.bottom)
                    val sample = Rect(x(box.left), y(box.top), x(box.right), y(box.bottom))
                    if (crop != null) {
                        if (!Rect.intersects(crop, sample)) return@map prior[label] ?: return@withContext null
                        // Merged lines crossing a crop boundary need a clean full frame.
                        if (!crop.contains(sample)) return@withContext null
                        sample.offset(-crop.left, -crop.top)
                    }
                    val old = prior[label]?.takeIf { delta?.unchanged(previous?.delta, sample.top, sample.bottom) == true }
                    val look = if (old != null) old else {
                        val sampleLook = frame.appearance(sample, opacity, immersive = true)
                        val source = sampleLook.type?.let {
                            it.copy(size = (it.size.toFloat() * h / fh).roundToInt(), inset = 0)
                        }
                        RegionCoverView.Line(box, sampleLook.ink, fill = sampleLook.fill, source = source)
                    }
                    val centered = look.source?.centered == true ||
                        kotlin.math.abs(box.centerX() - w / 2) <= w / 50 && box.width() < w * 0.8f
                    val limit = nodes.asSequence().filter {
                        it.left >= box.right && it.top < box.bottom && it.bottom > box.top
                    }.minOfOrNull { it.left } ?: w
                    val extra = if (centered || area != null) 0 else frame.blankRight(sample, look.ink, x(limit) - (crop?.left ?: 0)) * w / fw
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
