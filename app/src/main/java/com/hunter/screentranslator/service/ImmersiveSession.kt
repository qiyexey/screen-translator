package com.hunter.screentranslator.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import com.hunter.screentranslator.util.ReadingAnchor
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.overlay.RegionCoverView
import com.hunter.screentranslator.util.HybridReading
import com.hunter.screentranslator.util.ScreenOcr
import com.hunter.screentranslator.util.ImmersivePage
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.Scene
import com.hunter.screentranslator.util.ReadingRole
import com.hunter.screentranslator.api.Translator
import com.hunter.screentranslator.util.RegionText
import com.hunter.screentranslator.util.appearance
import com.hunter.screentranslator.util.retainedRows
import kotlinx.coroutines.withTimeoutOrNull
import com.hunter.screentranslator.util.ReadingHistory
import com.hunter.screentranslator.util.ReadingMode
import com.hunter.screentranslator.util.ReadingScene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Ownership and view updates stay on main. Only the selected app can supply text. */
internal class ImmersiveSession(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val capture: suspend (Int?) -> Bitmap?
) {
    private val wm = service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private var layer: RegionCoverView? = null
    private var owner: String? = null
    private var panel: com.hunter.screentranslator.overlay.ReadingPanel? = null
    @Volatile private var area: com.hunter.screentranslator.util.ReadingArea? = null

    private var peeking = false

    fun peek(active: Boolean) {
        if (active == peeking) return
        peeking = active
        layer?.setPeek(active)
        if (!active && hybrid && panel == null && current?.pictures?.isNotEmpty() == true) {
            needsRender = true
            schedule(120)
        }
    }

    fun openPanel() {
        val view = layer ?: return
        val pkg = owner ?: return
        if (panel != null) return
        val focused = service.windows.firstOrNull {
            it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
        }?.root ?: service.rootInActiveWindow
        if (focused?.packageName?.toString() != pkg) return
        dirty = false
        refresh?.cancel()
        tracking?.cancel()
        render?.cancel()
        view.setPeek(true)
        panel = com.hunter.screentranslator.overlay.ReadingPanel(service, view, pkg, target, area, cache, { next ->
            panel = null
            area = next
            clearPage()
            view.setPeek(false)
            schedule(150)
        }, ::stop)
        panel?.show()
    }
    private var stable: Job? = null
    private var refresh: Job? = null
    private var render: Job? = null
    private var tracking: Job? = null
    private var movedAgain = false
    private var needsRender = false
    private var current: Page? = null
    private var normalTimeout: Long? = null
    private var lastCaptureAt = 0L
    private var dirty = false
    private var hybrid = false
    private var adaptive = false
    private var game = false
    private var firstRead = true
    private val cache = com.hunter.screentranslator.util.ReadingCache()
    private val target get() = com.hunter.screentranslator.util.Experience.rule(owner).target.ifBlank { App.prefs.targetLang }
    val active get() = owner != null

    private data class Page(val window: Int, val labels: List<RegionText>, val buttons: Set<RegionText>,
                            val headings: Set<RegionText>, val pictures: List<RegionText> = emptyList(),
                            val reserved: List<RegionText> = emptyList(),
                            val scene: ReadingScene = ReadingScene.GENERAL) {
        var nativePage: Page? = null
        var samples: HybridReading.Samples? = null
        // Handles are valid only within this page. They do not participate in layout equality.
        val handles = mutableMapOf<RegionText, AccessibilityNodeInfo>()
        val anchors = mutableMapOf<RegionText, ReadingAnchor>()
    }

    private fun hint(message: Int) = Toast.makeText(service, message, Toast.LENGTH_SHORT).show()

    fun start() {
        stop()
        val pkg = service.rootInActiveWindow?.packageName?.toString()
        if (pkg.isNullOrBlank() || pkg == service.packageName || pkg == "android" ||
            pkg == "com.android.systemui" || pkg.endsWith(".permissioncontroller") ||
            !App.prefs.autoTranslateAllowedIn(pkg)) {
            hint(R.string.immersive_blocked)
            return
        }
        val view = RegionCoverView(service, immersive = true) {}
        try {
            view.attachToWindow(wm)
        } catch (_: RuntimeException) {
            hint(R.string.immersive_unavailable)
            return
        }
        view.readingStyle = com.hunter.screentranslator.util.ReadingStyle.load(pkg)
        area = com.hunter.screentranslator.util.ReadingProfiles.area(pkg)
        layer = view
        firstRead = true
        hybrid = Build.VERSION.SDK_INT >= 30 && ReadingMode.effective == ReadingMode.STANDARD &&
            (Experience.rule(pkg).hybrid ?: Experience.hybridReading)
        adaptive = ReadingMode.selected == ReadingMode.SMART && Experience.sceneAdaptation
        game = adaptive && runCatching {
            service.packageManager.getApplicationInfo(pkg, 0).category == android.content.pm.ApplicationInfo.CATEGORY_GAME
        }.getOrDefault(false)
        owner = pkg
        // Android can keep postponing TYPE_VIEW_SCROLLED as long as the list moves.
        // Deliver it immediately in reading mode and debounce only the redraw.
        runCatching {
            service.serviceInfo?.let { info ->
                normalTimeout = info.notificationTimeout
                info.notificationTimeout = 0L
                service.serviceInfo = info
            }
        }
        OverlayService.markImmersive(true)
        schedule(160)
    }

    fun stop() {
        if (!active) return
        owner = null
        peeking = false
        panel?.close()
        panel = null
        area = null
        normalTimeout?.let { timeout ->
            runCatching {
                service.serviceInfo?.let { info ->
                    info.notificationTimeout = timeout
                    service.serviceInfo = info
                }
            }
        }
        normalTimeout = null
        stable?.cancel()
        stable = null
        dirty = false
        refresh?.cancel()
        clearPage()
        cache.clear()
        layer?.detachFromWindow(wm)
        layer = null
        OverlayService.markImmersive(false)
    }

    private fun clearPage() {
        layer?.updateIncomplete(0)
        tracking?.cancel()
        tracking = null
        needsRender = false
        if (current == null) return
        render?.cancel()
        render = null
        current = null
        layer?.setLines(emptyList())
    }

    fun ballMoved() {
        layer?.postInvalidateOnAnimation()
    }

    fun changed(event: AccessibilityEvent) {
        if (event.isPassword) {
            hint(R.string.immersive_sensitive)
            stop()
            return
        }
        if (panel?.editing == true) {
            // Showing the keyboard temporarily moves focus onto our own overlay.
            val active = service.rootInActiveWindow?.packageName?.toString()
            if (active == owner || active == service.packageName) return
        }
        if (event.packageName?.toString() != owner && service.rootInActiveWindow?.packageName?.toString() != owner) {
            stop()
            return
        }
        if (panel != null) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.packageName?.toString() == owner) stop()
            return
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (event.packageName?.toString() != owner) return
                clearPage()
                schedule(220)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (event.packageName?.toString() != owner) return
                followScroll()
                schedule(240)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (event.packageName?.toString() == owner) {
                    if (refresh?.isActive == true) dirty = true else schedule(200)
                }
            }
            else -> return
        }
    }

    private fun retain(page: Page, view: RegionCoverView, moving: Boolean) {
        val old = current
        val matches = if (old == null || old.window != page.window) emptyMap() else
            retainedRows(old.labels, page.labels, moving).filter { (to, from) ->
                (old.labels[from] in old.buttons) == (page.labels[to] in page.buttons)
            }
        view.retainRows(page.labels.map { it.bounds() }, matches)
        current = page
        needsRender = true
    }

    // Coalesce scroll events. Only move existing translations to verified node bounds.
    // No screenshots, new text requests or guessing from list indices while moving.
    private suspend fun trackedPage(page: Page, pkg: String, width: Int, height: Int): Page? {
        val rows = mutableListOf<RegionText>()
        val anchors = mutableMapOf<RegionText, ReadingAnchor>()
        val handles = mutableMapOf<RegionText, AccessibilityNodeInfo>()
        val buttons = mutableSetOf<RegionText>()
        val headings = mutableSetOf<RegionText>()
        for ((label, node) in page.handles) {
            coroutineContext.ensureActive()
            if (!node.refresh() || !node.isVisibleToUser) continue
            if (ImmersivePage.isImageNode(node.className)) continue
            if (node.isPassword || node.packageName?.toString() != pkg || node.windowId != page.window) return null
            if (node.isEditable || node.text?.toString()?.trim()?.lines()?.joinToString(" ") { it.trim() } != label.text) continue
            val box = Rect().also(node::getBoundsInScreen)
            if (!box.intersect(0, 0, width, height)) continue
            val raw = RegionText(label.text, box.left, box.top, box.right, box.bottom)
            val anchor = page.anchors[label]
            val next = if (anchor == null) raw else anchor.follow(raw) ?: continue
            if (area?.allows(next, width, height) == false) continue
            rows.add(next)
            handles[next] = node
            if (anchor != null) anchors[next] = anchor
            if (label in page.buttons) buttons.add(next)
            if (label in page.headings) headings.add(next)
        }
        return Page(page.window, rows, buttons, headings, scene = page.scene).also {
            it.handles.putAll(handles)
            it.anchors.putAll(anchors)
        }
    }

    private fun followScroll() {
        val view = layer ?: return
        val pkg = owner ?: return
        render?.cancel()
        needsRender = true
        if (!view.hasTranslations) return
        if (tracking?.isActive == true) {
            movedAgain = true
            return
        }
        tracking = scope.launch(Dispatchers.Main.immediate) {
            try {
                do {
                    movedAgain = false
                    val root = service.rootInActiveWindow
                    if (root == null || root.packageName?.toString() != pkg || root.windowId != current?.window) {
                        clearPage()
                        return@launch
                    }
                    val origin = IntArray(2)
                    view.getLocationOnScreen(origin)
                    val w = view.width + origin[0]
                    val h = view.height + origin[1]
                    val prior = current ?: return@launch
                    val page = withTimeoutOrNull(160) {
                        withContext(Dispatchers.Default) { trackedPage(prior, pkg, w, h) }
                    }
                    if (page == null) {
                        clearPage()
                        return@launch
                    }
                    retain(page, view, moving = true)
                    delay(32)
                } while (movedAgain && view.hasTranslations)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                clearPage()
            }
        }
    }

    // An application window capture excludes our chips. Only use it when the
    // window and the display share coordinates (never guess split-screen offsets).
    private suspend fun cleanWindow(page: Page): Bitmap? {
        if (Build.VERSION.SDK_INT < 34 || page.pictures.isEmpty() || !hybrid || !Experience.hybridReading) return null
        val bounds = Rect()
        try {
            val window = service.rootInActiveWindow?.window ?: return null
            window.getBoundsInScreen(bounds)
            if (window.id != page.window || bounds != wm.maximumWindowMetrics.bounds ||
                bounds.left != 0 || bounds.top != 0 || page.pictures.any { it.right > bounds.right || it.bottom > bounds.bottom })
                return null
        } catch (_: RuntimeException) {
            return null
        }
        val shot = capture(page.window) ?: return null
        if (shot.width == bounds.width() && shot.height == bounds.height()) return shot
        shot.recycle()
        return null
    }

    private fun schedule(wait: Long) {
        dirty = false
        refresh?.cancel()
        val pkg = owner ?: return
        refresh = scope.launch(Dispatchers.Main.immediate) {
            delay(wait)
            dirty = false
            try {
                val view = layer ?: return@launch
                tracking?.cancel()
                tracking = null
                suspend fun snapshot(): Page? {
                    val root = service.rootInActiveWindow
                    if (root == null || root.packageName?.toString() != pkg || !App.prefs.autoTranslateAllowedIn(pkg)) {
                        stop()
                        return null
                    }
                    val origin = IntArray(2)
                    view.getLocationOnScreen(origin)
                    val width = view.width + origin[0]
                    val height = view.height + origin[1]
                    val page = withContext(Dispatchers.Default) { read(root, pkg, width, height) }
                    if (page == null) {
                        hint(R.string.immersive_sensitive)
                        stop()
                    }
                    return page
                }
                val page = snapshot() ?: return@launch
                val prior = current
                if (prior != null && page == (prior.nativePage ?: prior) && !needsRender) {
                    if (peeking || page.pictures.isEmpty() || (prior.nativePage ?: prior).samples == null)
                        return@launch
                    if (render?.isActive == true) {
                        dirty = true
                        return@launch
                    }
                    render = scope.launch(Dispatchers.Main.immediate) { draw(page, view, ::snapshot, prior) }
                    return@launch
                }
                render?.cancel()
                retain(page, view, moving = false)
                // Some web views emit only content events. Verify text and coordinates
                // twice before sampling colors or starting a translation request.
                delay(120)
                val confirmed = snapshot() ?: return@launch
                if (page != confirmed) {
                    dirty = true
                    return@launch
                }
                val first = firstRead
                firstRead = false
                needsRender = false
                if (page.labels.isEmpty() && page.pictures.isEmpty()) {
                    if (first) hint(R.string.immersive_empty)
                    return@launch
                }
                if (stable == null) {
                    stable = scope.launch {
                        delay(ReadingHistory.STABLE_MS)
                        if (active) ReadingMode.clearDrops()
                    }
                }
                render = scope.launch(Dispatchers.Main.immediate) { draw(page, view, ::snapshot) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                hint(R.string.immersive_unavailable)
                stop()
            } finally {
                if (dirty && refresh === coroutineContext[Job] && active) schedule(200)
            }
        }
    }

    private suspend fun read(root: AccessibilityNodeInfo, pkg: String, width: Int, height: Int): Page? {
        val nodes = mutableListOf<RegionText>()
        val handles = mutableMapOf<RegionText, AccessibilityNodeInfo>()
        val buttons = mutableSetOf<RegionText>()
        val headings = mutableSetOf<RegionText>()
        val inputs = mutableListOf<Rect>()
        val images = mutableListOf<RegionText>()
        var sensitive = false
        var visited = 0
        val job = coroutineContext[Job]!!
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            job.ensureActive()
            if (sensitive || depth > 60 || ++visited > 1200 || node.packageName?.toString() != pkg) return
            if (node.isPassword) {
                sensitive = true
                return
            }
            if (node.isEditable) {
                inputs.add(Rect().also(node::getBoundsInScreen))
                return
            }
            val start = nodes.size
            val text = node.text?.toString()
            if (node.isVisibleToUser && ImmersivePage.isImageNode(node.className)) {
                val box = Rect().also(node::getBoundsInScreen)
                if (!box.isEmpty) {
                    val id = if (hybrid) (text ?: node.contentDescription)?.hashCode()?.toString().orEmpty() else ""
                    images.add(RegionText(id, box.left, box.top, box.right, box.bottom))
                }
            } else if (node.isVisibleToUser && !text.isNullOrBlank()) {
                val box = Rect().also(node::getBoundsInScreen)
                val line = RegionText(text, box.left, box.top, box.right, box.bottom)
                nodes.add(line)
                handles[line] = node
                if (node.className?.toString()?.endsWith("Button") == true) buttons.add(line)
                if (Build.VERSION.SDK_INT >= 28 && node.isHeading) headings.add(line)
            }
            val childStart = nodes.size
            for (i in 0 until node.childCount) {
                if (sensitive || visited >= 1200) break
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
            if (sensitive || visited >= 1200 || nodes.size - start !in 2..25 || !node.isVisibleToUser) return
            val group = nodes.subList(start, nodes.size)
            fun protected(row: RegionText) = row in buttons || row in headings
            fun allowed(row: RegionText) = area?.allows(row, width, height) != false &&
                inputs.none { Rect.intersects(it, row.bounds()) }
            val replacements = if (childStart > start) {
                if (group.any(::protected)) return
                val paragraph = ImmersivePage.paragraph(nodes[start], nodes.subList(childStart, nodes.size), width, height)
                    ?: return
                if (!allowed(paragraph)) return
                listOf(paragraph)
            } else {
                ImmersivePage.paragraphRuns(group, width, height, ::protected, ::allowed) ?: return
            }
            group.clear()
            nodes.addAll(replacements)
        }
        visit(root, 0)
        if (sensitive) return null
        val anchors = mutableMapOf<RegionText, ReadingAnchor>()
        val safe = nodes.filter { n ->
            !ImmersivePage.coversArtwork(n, images) && inputs.none { Rect.intersects(it, n.bounds()) }
        }.map { row ->
            val trimmed = ImmersivePage.avoidIcons(row, images)
            if (trimmed != row) {
                if (row in buttons) buttons.add(trimmed)
                if (row in headings) headings.add(trimmed)
                anchors[trimmed] = ReadingAnchor(row, trimmed.left - row.left, row.right - trimmed.right)
            }
            trimmed
        }
        val scene = if (adaptive) ReadingScene.detect(safe, images, width, height, game,
            inputs.isNotEmpty(), Experience.rule(pkg).scene == Scene.CHAT) else ReadingScene.GENERAL
        val sources = mutableMapOf<RegionText, RegionText>()
        val labels = ImmersivePage.select(safe, width, height, target, App.prefs.skipSameLanguage, area,
            mixed = adaptive, sources = sources)
            .filter { scene.keepChatRow(it, width, images) }
        val candidates = if (scene == ReadingScene.GAME && hybrid && inputs.isEmpty() && visited < 1200 &&
            Build.VERSION.SDK_INT >= 34) {
            // A game canvas often has no image nodes. Only sample the active app's root.
            val rect = Rect().also(root::getBoundsInScreen)
            listOf(RegionText("", rect.left, rect.top, rect.right, rect.bottom))
        } else images.filter { scene.acceptsPicture(it, width, height) }
        val pictures = if (hybrid && labels.size < 64) HybridReading.regions(candidates,
            inputs.map { RegionText("", it.left, it.top, it.right, it.bottom) }, width, height, area) else emptyList()
        val reserved = if (pictures.isEmpty()) emptyList() else safe.map { it.copy(text = "") }
        fun selected(group: Set<RegionText>) = labels.filterTo(mutableSetOf()) { sources.getValue(it) in group }
        return Page(root.windowId, labels, selected(buttons), selected(headings),
            pictures, reserved, scene).also { page ->
            for (label in labels) {
                val source = sources.getValue(label)
                val anchor = anchors[source]
                val node = handles[anchor?.original ?: source] ?: continue
                page.handles[label] = node
                if (anchor != null) page.anchors[label] = anchor
            }
        }
    }

    private fun RegionText.bounds() = Rect(left, top, right, bottom)

    private fun stillHere(page: Page): Boolean {
        if (page !== current) return false
        val root = service.rootInActiveWindow
        return root != null && root.windowId == page.window && root.packageName?.toString() == owner
    }

    private suspend fun supplement(base: Page, shot: Bitmap, snapshot: suspend () -> Page?,
                                   previous: Page?, changes: List<RegionText>): Page {
        val visible = previous ?: base
        val kept = HybridReading.unchanged(visible.labels, base.labels, changes)
        val blocked = (base.reserved + kept).toMutableList()
        val ball = Rect()
        if (OverlayService.ballBounds(ball, IntArray(2))) {
            blocked.add(RegionText("", ball.left, ball.top, ball.right, ball.bottom))
        }
        val model = ScreenOcr.model(Experience.source(owner), target, Experience.script)
        val rows = try {
            HybridReading.recognize(shot, changes, blocked, model, base.scene,
                Experience.source(owner) == "auto" && Experience.script == 0)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return visible // Keep the last good image pass on transient model failures.
        }
        coroutineContext.ensureActive()
        if (!stillHere(visible) || panel != null || !Experience.hybridReading) throw CancellationException()
        val added = kept + HybridReading.additions(changes, blocked, base.labels + kept, rows, shot.width, shot.height,
            target, App.prefs.skipSameLanguage, area, model == "ja", mixed = adaptive)
        // Image OCR can finish after a navigation within the same window.
        val verified = snapshot() ?: throw CancellationException()
        if (!stillHere(visible)) throw CancellationException()
        if (verified != base) {
            needsRender = true
            schedule(150)
            throw CancellationException()
        }
        if (added.isEmpty()) return base
        val merged = base.copy(labels = (base.labels + added).sortedWith(compareBy({ it.top }, { it.left })))
        merged.handles.putAll(base.handles)
        merged.anchors.putAll(base.anchors)
        merged.nativePage = base
        return merged
    }

    private suspend fun draw(base: Page, view: RegionCoverView, snapshot: suspend () -> Page?,
                             recheck: Page? = null) {
        var page = base
        try {
            val needsSample = base.pictures.isNotEmpty() || base.labels.indices.any { view.retainedLine(it) == null }
            // Sample colors locally after the previous frame has disappeared. Never upload screenshots.
            if (needsSample && Build.VERSION.SDK_INT >= 30) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - lastCaptureAt
                val interval = if (recheck == null) 400L else 1100L
                if (elapsed < interval) delay(interval - elapsed)
            }
            if (!stillHere(recheck ?: page)) return
            val sample = needsSample && Build.VERSION.SDK_INT >= 30
            if (sample) lastCaptureAt = android.os.SystemClock.elapsedRealtime()
            val clean = if (sample) cleanWindow(base) else null
            if (recheck != null && clean == null) return
            val shot = clean ?: if (sample) capture(null) else null
            kotlinx.coroutines.coroutineScope {
                var native: Job? = null
                val lines = try {
                    var changes = base.pictures
                    if (clean != null) {
                        val next = withContext(Dispatchers.Default) { HybridReading.samples(base.pictures, clean::getPixel) }
                        if (recheck != null) {
                            val old = (recheck.nativePage ?: recheck).samples ?: return@coroutineScope
                            changes = old.changes(next, base.pictures)
                            if (changes.isEmpty() || snapshot() != base || !stillHere(recheck)) return@coroutineScope
                        }
                        base.samples = next
                    }
                    val measured = mutableMapOf<RegionText, RegionCoverView.Line>()
                    val visible = recheck ?: base
                    if (!stillHere(visible)) return@coroutineScope
                    visible.labels.forEachIndexed { i, row ->
                        view.retainedLine(i)?.let { measured[row] = it }
                    }
                    suspend fun sampleLines(source: Page) = withContext(Dispatchers.Default) {
                        source.labels.map { row ->
                            ensureActive()
                            measured.getOrPut(row) {
                                val box = row.bounds()
                                val look = shot.appearance(box, immersive = true)
                                RegionCoverView.Line(box, look.ink, button = row in source.buttons,
                                    source = look.type, fill = look.fill)
                            }
                        }
                    }
                    if (shot != null && changes.isNotEmpty() &&
                        (base.scene != ReadingScene.GAME || Build.VERSION.SDK_INT < 34 || clean != null)) {
                        // Do not hold native prose behind image recognition. Only a clean, verified
                        // page may publish; image results are merged after native rendering finishes.
                        if (recheck == null && base.labels.isNotEmpty() &&
                            (base.scene == ReadingScene.ARTICLE || base.scene == ReadingScene.CHAT)) {
                            val initial = sampleLines(base)
                            native = launch { present(base, view, initial) }
                        }
                        page = supplement(base, shot, snapshot, recheck, changes)
                        if (page === recheck || (page === base && native != null)) return@coroutineScope
                    }
                    sampleLines(page)
                } finally {
                    shot?.recycle()
                }
                native?.join()
                coroutineContext.ensureActive()
                if (!stillHere(recheck ?: base)) return@coroutineScope
                if (page !== current) {
                    retain(page, view, moving = false)
                    needsRender = false
                }
                present(page, view, lines)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (current === page) {
                hint(R.string.immersive_failed)
                stop()
            }
        }
    }

    private suspend fun present(page: Page, view: RegionCoverView, lines: List<RegionCoverView.Line>) {
        if (!stillHere(page)) return
        val retained = page.labels.indices.map { view.retainedLine(it) }
        val src = Experience.source(owner)
        val dst = target
        val presentation = ReadingPresentation(page.labels, lines, view.width, dst,
            view.resources.displayMetrics.density, page.buttons, page.headings,
            Experience.rule(owner).scene == Scene.CHAT || page.scene == ReadingScene.CHAT,
            pkg = owner, scene = page.scene, mixed = adaptive && App.prefs.skipSameLanguage)
        val missing = page.labels.indices.filter {
            retained[it]?.translationKey != presentation.plan.keys[it] || retained[it]?.role != presentation.lines[it].role ||
                retained[it]?.readingSize != presentation.lines[it].readingSize ||
                retained[it]?.centered != presentation.lines[it].centered
        }
        if (missing.isEmpty()) {
            view.updateIncomplete(0)
            return
        }
        // A neighbouring row can change the context of a still-visible translation.
        // Leave it in place until its replacement is ready.
        val published = mutableSetOf<Int>()
        val translators = mutableMapOf<ReadingRole, Translator>()
        presentation.plan.render(missing, cache, { role, text ->
            val translator = translators.getOrPut(role) { TranslatorFactory.reading(role, owner) }
            if (!stillHere(page)) throw CancellationException()
            val result = withContext(Dispatchers.IO) { translator.translate(text, dst, sourceLang = src) }
            if (!stillHere(page)) throw CancellationException()
            result
        }, viewportHeight = view.height, allowPanelRetry = true) { i, value ->
            // Publish completed blocks only while their verified page is still current.
            if (current === page && panel == null) {
                view.publish(i, presentation.lines[i], value)
                published.add(i)
            }
        }
        coroutineContext.ensureActive()
        if (!stillHere(page)) return
        val keep = page.labels.indices.filter { it !in missing || it in published }.associateWith { it }
        view.updateIncomplete(presentation.plan.incomplete)
        view.retainRows(presentation.lines.map { it.box }, keep)
        view.updateLines(presentation.lines)
    }
}
