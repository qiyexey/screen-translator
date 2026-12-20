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
import com.hunter.screentranslator.util.RegionText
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
    private val capture: suspend () -> Bitmap?,
    private val background: (Bitmap?, Rect) -> Int
) {
    private val wm = service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private var layer: RegionCoverView? = null
    private var owner: String? = null
    private var stable: Job? = null
    private var refresh: Job? = null
    private var render: Job? = null
    private var current: Page? = null
    private var dirty = false
    private var firstRead = true
    private val cache = linkedMapOf<String, String>()
    private val target get() = com.hunter.screentranslator.util.Experience.rule(owner).target.ifBlank { App.prefs.targetLang }
    val active get() = owner != null

    private data class Page(val window: Int, val labels: List<RegionText>, val buttons: Set<RegionText>)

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
        layer = view
        firstRead = true
        owner = pkg
        OverlayService.markImmersive(true)
        schedule(160)
    }

    fun stop() {
        if (!active) return
        owner = null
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
        render?.cancel()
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
        if (event.packageName?.toString() != owner && service.rootInActiveWindow?.packageName?.toString() != owner) {
            stop()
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
                clearPage()
                schedule(320)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (event.packageName?.toString() == owner) {
                    if (refresh?.isActive == true) dirty = true else schedule(200)
                }
            }
            else -> return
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
                val root = service.rootInActiveWindow
                if (root == null || root.packageName?.toString() != pkg || !App.prefs.autoTranslateAllowedIn(pkg)) {
                    stop()
                    return@launch
                }
                val origin = IntArray(2)
                view.getLocationOnScreen(origin)
                val width = view.width + origin[0]
                val height = view.height + origin[1]
                val page = withContext(Dispatchers.Default) { read(root, pkg, width, height) }
                if (page == null) {
                    hint(R.string.immersive_sensitive)
                    stop()
                    return@launch
                }
                if (page == current) return@launch
                val first = firstRead
                firstRead = false
                clearPage()
                current = page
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
        val buttons = mutableSetOf<RegionText>()
        val inputs = mutableListOf<Rect>()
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
            val text = node.text?.toString()
            if (node.isVisibleToUser && !text.isNullOrBlank()) {
                val box = Rect().also(node::getBoundsInScreen)
                val line = RegionText(text, box.left, box.top, box.right, box.bottom)
                nodes.add(line)
                if (node.className?.toString()?.endsWith("Button") == true) buttons.add(line)
            }
            for (i in 0 until node.childCount) {
                if (sensitive || visited >= 1200) break
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }
        visit(root, 0)
        if (sensitive) return null
        val safe = nodes.filter { n -> inputs.none { Rect.intersects(it, n.bounds()) } }
        val labels = ImmersivePage.select(safe, width, height, target, App.prefs.skipSameLanguage)
        return Page(root.windowId, labels, buttons.intersect(labels.toSet()))
    }

    private fun RegionText.bounds() = Rect(left, top, right, bottom)

    private fun stillHere(page: Page): Boolean {
        if (page !== current) return false
        val root = service.rootInActiveWindow
        return root != null && root.windowId == page.window && root.packageName?.toString() == owner
    }

    private suspend fun draw(page: Page, view: RegionCoverView) {
        try {
            // Sample colors locally after the previous frame has disappeared. Never upload screenshots.
            delay(48)
            if (!stillHere(page)) return
            val shot = if (Build.VERSION.SDK_INT >= 30) capture() else null
            val lines = try {
                page.labels.map {
                    val box = it.bounds()
                    RegionCoverView.Line(box, background(shot, box), it in page.buttons)
                }
            } finally {
                shot?.recycle()
            }
            coroutineContext.ensureActive()
            if (!stillHere(page)) return
            view.setLines(lines)
            val translator = TranslatorFactory.current()
            val src = App.prefs.sourceLang
            val dst = target
            ImmersivePage.translate(page.labels, cache, { text ->
                if (!stillHere(page)) throw CancellationException()
                val result = withContext(Dispatchers.IO) { translator.translate(text, dst, sourceLang = src) }
                if (!stillHere(page)) throw CancellationException()
                result
            }) { i, value ->
                if (current === page) view.showChip(i, value)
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
}
