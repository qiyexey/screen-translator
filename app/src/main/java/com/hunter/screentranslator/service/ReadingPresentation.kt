package com.hunter.screentranslator.service

import com.hunter.screentranslator.App
import com.hunter.screentranslator.overlay.RegionCoverView.Line
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.ReadingPlan
import com.hunter.screentranslator.util.ReadingRole
import com.hunter.screentranslator.util.RegionText
import kotlin.math.abs

internal class ReadingPresentation(
    labels: List<RegionText>,
    sampled: List<Line>,
    width: Int,
    target: String,
    buttons: Set<RegionText> = emptySet(),
    headings: Set<RegionText> = emptySet(),
    chat: Boolean = false,
    ocr: Boolean = false
) {
    private val smart = Experience.smartLayout
    val plan = ReadingPlan.create(labels, width,
        sampled.map { it.source?.size ?: if (ocr) it.box.height() else null },
        buttons, headings, chat, smart, Experience.contextual,
        "${App.prefs.engine}|${App.prefs.sourceLang}|$target|${Experience.contextual}")
    val lines = sampled.mapIndexed { i, line ->
        val role = if (smart) plan.roles[i] else ReadingRole.NORMAL
        val center = when (role) {
            ReadingRole.HEADING -> abs(line.box.centerX() - width / 2) < width / 36 &&
                line.box.width() < width * 0.78f
            ReadingRole.MESSAGE -> false
            else -> ocr && line.centered
        }
        line.copy(role = role, centered = center, button = labels[i] in buttons || role == ReadingRole.BUTTON,
            translationKey = plan.keys[i], original = labels[i].text)
    }
}
