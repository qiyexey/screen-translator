package com.hunter.screentranslator.service

import com.hunter.screentranslator.App
import com.hunter.screentranslator.overlay.RegionCoverView.Line
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.ReadingPlan
import com.hunter.screentranslator.util.ReadingFont
import com.hunter.screentranslator.util.ReadingRole
import com.hunter.screentranslator.util.ReadingScene
import com.hunter.screentranslator.util.RegionText
import kotlin.math.abs

internal class ReadingPresentation(
    labels: List<RegionText>,
    sampled: List<Line>,
    width: Int,
    target: String,
    density: Float,
    buttons: Set<RegionText> = emptySet(),
    headings: Set<RegionText> = emptySet(),
    chat: Boolean = false,
    ocr: Boolean = false, pkg: String? = null, scene: ReadingScene = ReadingScene.GENERAL,
    mixed: Boolean = false
) {
    private val rule = Experience.rule(pkg)
    private val smart = rule.smart ?: Experience.smartLayout
    private val contextual = Experience.contextFor(pkg)
    private val source = Experience.source(pkg)
    val plan = ReadingPlan.create(labels, width,
        sampled.map { it.source?.size ?: if (ocr) it.box.height() else null },
        buttons, headings, chat, smart, contextual,
        "${rule.engine.ifBlank { App.prefs.engine }}|$source|$target|$contextual|$scene|$smart|${Experience.routing}|$mixed",
        if (mixed) target else null) {
        com.hunter.screentranslator.util.TranslationMemory.find(it, source, target)
    }
    private val roles = if (smart) plan.roles else List(labels.size) { ReadingRole.NORMAL }
    private val sizes = ReadingFont.sizes(labels, sampled.map { it.source?.size }, roles, density, ocr, headings, buttons)
    val lines = sampled.mapIndexed { i, line ->
        val role = roles[i]
        val center = when {
            role == ReadingRole.MESSAGE -> false
            line.source?.centered == true -> true
            ocr -> line.centered
            line.source != null -> false
            else -> role == ReadingRole.HEADING && abs(line.box.centerX() - width / 2) < width / 36 &&
                line.box.width() < width * 0.78f
        }
        // Keep a retained label steady when one neighbouring line scrolls off screen.
        val size = line.readingSize?.takeIf { line.role == role && abs(it - sizes[i]) <= density } ?: sizes[i]
        line.copy(role = role, centered = center, button = labels[i] in buttons || role == ReadingRole.BUTTON,
            readingSize = size,
            translationKey = plan.keys[i], original = labels[i].text)
    }
}
