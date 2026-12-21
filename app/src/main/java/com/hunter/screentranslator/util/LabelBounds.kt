package com.hunter.screentranslator.util

import kotlin.math.ceil

/** Coordinates in overlay pixels. The source has already been clipped to the viewport. */
internal data class LabelBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top

    fun fit(
        screenWidth: Int, screenHeight: Int, textWidth: Int, lineHeight: Int,
        neighbors: List<LabelBounds>
    ): LabelBounds {
        var limitX = screenWidth
        for (other in neighbors) {
            if (other.left >= right && other.top < bottom && other.bottom > top) {
                limitX = minOf(limitX, other.left)
            }
        }
        val w = maxOf(width, textWidth).coerceAtMost(limitX - left)
        val rows = ceil(textWidth.toDouble() / w).toInt().coerceIn(1, 4)
        if (rows == 1) return copy(right = left + w)
        var limitY = screenHeight
        for (other in neighbors) {
            if (other.top >= bottom && other.left < left + w && other.right > left) {
                limitY = minOf(limitY, other.top)
            }
        }
        return copy(right = left + w, bottom = minOf(limitY, top + maxOf(height, rows * lineHeight)))
    }
}
