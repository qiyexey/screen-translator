package com.hunter.screentranslator.overlay

import kotlin.math.roundToInt

internal data class Contacts(val x: Float, val y: Float, val span: Float = 0f)

internal data class CaptionBox(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun fit(sw: Int, sh: Int): CaptionBox {
        val w = width.coerceIn(1, sw)
        val h = height.coerceIn(1, sh)
        return CaptionBox(x.coerceIn(0, sw - w), y.coerceIn(0, sh - h), w, h)
    }

    /** Scale around the original finger midpoint and follow its motion in screen coordinates. */
    fun transform(from: Contacts, to: Contacts, sw: Int, sh: Int, minW: Int, minH: Int): CaptionBox {
        val lower = maxOf(minW.toFloat() / width, minH.toFloat() / height).coerceAtMost(1f)
        val upper = minOf(sw.toFloat() / width, sh.toFloat() / height).coerceAtLeast(1f)
        val scale = if (from.span <= 0f) 1f else (to.span / from.span).coerceIn(lower, upper)
        return CaptionBox(
            (to.x - (from.x - x) * scale).roundToInt(),
            (to.y - (from.y - y) * scale).roundToInt(),
            (width * scale).roundToInt(), (height * scale).roundToInt()
        ).fit(sw, sh)
    }

    fun overlaps(other: CaptionBox) = x < other.x + other.width && x + width > other.x &&
        y < other.y + other.height && y + height > other.y

    fun dock(w: Int, h: Int, gap: Int, sw: Int, sh: Int, source: CaptionBox): CaptionBox {
        val right = x + width
        val bottom = y + height
        val options = listOf(
            CaptionBox(right + gap, bottom - h, w, h),
            CaptionBox(right - w, bottom + gap, w, h),
            CaptionBox(right - w, y - h - gap, w, h),
            CaptionBox(x - gap - w, bottom - h, w, h)
        ).map { it.fit(sw, sh) }
        return options.firstOrNull { !it.overlaps(this) && !it.overlaps(source) }
            ?: options.firstOrNull { !it.overlaps(this) }
            ?: CaptionBox(right - w, bottom - h, w, h).fit(sw, sh)
    }
}
