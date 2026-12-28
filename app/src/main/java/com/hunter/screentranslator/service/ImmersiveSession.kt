package com.hunter.screentranslator.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.overlay.RegionCoverView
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
    private val capture: suspend () -> Bitmap?
) {
    private val wm = service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private var layer: RegionCoverView? = null
    private var owner: String? = null
    private var panel: com.hunter.screentranslator.overlay.ReadingPanel? = null
    @Volatile private var area: com.hunter.screentranslator.util.ReadingArea? = null

    fun peek(active: Boolean) {
        layer?.setPeek(active)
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
    private var firstRead = true
    private val cache = linkedMapOf<String, String>()
    private val target get() = com.hunter.screentranslator.util.Experience.rule(owner).target.ifBlank { App.prefs.targetLang }
    val active get() = owner != null

    private data class Page(val window: Int, val labels: List<RegionText>, val buttons: Set<RegionText>,
                            val headings: Set<RegionText>) {
        // Handles are valid only within this page. They do not participate in layout equality.
        val handles = mutableMapOf<RegionText, AccessibilityNodeInfo>()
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
        layer = view
        firstRead = true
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
            val next = RegionText(label.text, box.left, box.top, box.right, box.bottom)
            if (area?.allows(next, width, height) == false) continue
            rows.add(next)
            handles[next] = node
            if (label in page.buttons) buttons.add(next)
            if (label in page.headings) headings.add(next)
        }
        return Page(page.window, rows, buttons, headings).also { it.handles.putAll(handles) }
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
                if (page == current && !needsRender) return@launch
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
                if (page.labels.isEmpty()) {
                    if (first) hint(R.string.immersive_empty)
                    return@launch
                }
                if (stable == null) {
                    stable = scope.launch {
                        delay(ReadingHistory.STABLE_MS)
                        if (active) ReadingMode.clearDrops()
                    }
                }
                render = scope.launch(Dispatchers.Main.immediate) { draw(page, view) }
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
                if (!box.isEmpty) images.add(RegionText("", box.left, box.top, box.right, box.bottom))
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
        val safe = nodes.filter { n ->
            !ImmersivePage.coversArtwork(n, images) && inputs.none { Rect.intersects(it, n.bounds()) }
        }
        val labels = ImmersivePage.select(safe, width, height, target, App.prefs.skipSameLanguage, area)
        return Page(root.windowId, labels, buttons.intersect(labels.toSet()), headings.intersect(labels.toSet())).also { page ->
            for (label in labels) handles[label]?.let { page.handles[label] = it }
        }
    }

    private fun RegionText.bounds() = Rect(left, top, right, bottom)

    private fun stillHere(page: Page): Boolean {
        if (page !== current) return false
        val root = service.rootInActiveWindow
        return root != null && root.windowId == page.window && root.packageName?.toString() == owner
    }

    private suspend fun draw(page: Page, view: RegionCoverView) {
        try {
            val retained = page.labels.indices.map { view.retainedLine(it) }
            val needsSample = retained.any { it == null }
            // Sample colors locally after the previous frame has disappeared. Never upload screenshots.
            if (needsSample && Build.VERSION.SDK_INT >= 30) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - lastCaptureAt
                if (elapsed < 400L) delay(400L - elapsed)
            }
            if (!stillHere(page)) return
            val shot = if (needsSample && Build.VERSION.SDK_INT >= 30) {
                lastCaptureAt = android.os.SystemClock.elapsedRealtime()
                capture()
            } else null
            val lines = try {
                withContext(Dispatchers.Default) {
                    page.labels.mapIndexed { index, row ->
                        ensureActive()
                        retained[index]?.let { return@mapIndexed it }
                        val box = row.bounds()
                        val look = shot.appearance(box, immersive = true)
                        RegionCoverView.Line(box, look.ink, button = row in page.buttons,
                            source = look.type, fill = look.fill)
                    }
                }
            } finally {
                shot?.recycle()
            }
            coroutineContext.ensureActive()
            if (!stillHere(page)) return
            val src = Experience.source(owner)
            val dst = target
            val presentation = ReadingPresentation(page.labels, lines, view.width, dst,
                view.resources.displayMetrics.density, page.buttons, page.headings,
                Experience.rule(owner).scene == Scene.CHAT, pkg = owner)
            val missing = page.labels.indices.filter {
                retained[it]?.translationKey != presentation.plan.keys[it] || retained[it]?.role != presentation.lines[it].role ||
                    retained[it]?.readingSize != presentation.lines[it].readingSize ||
                    retained[it]?.centered != presentation.lines[it].centered
            }
            if (missing.isEmpty()) return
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
            }) { i, value ->
                // Publish completed blocks only while their verified page is still current.
                if (current === page && panel == null) {
                    view.publish(i, presentation.lines[i], value)
                    published.add(i)
                }
            }
            coroutineContext.ensureActive()
            if (!stillHere(page)) return
            val keep = page.labels.indices.filter { it !in missing || it in published }.associateWith { it }
            view.retainRows(presentation.lines.map { it.box }, keep)
            view.updateLines(presentation.lines)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (current === page) {
                hint(R.string.immersive_failed)
                stop()
            }
        }
    }
}
