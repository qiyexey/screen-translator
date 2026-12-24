package com.hunter.screentranslator.overlay

import kotlin.math.roundToInt

/** Colours are independent of the settings screen's light/dark theme. */
internal enum class CaptionStyle(val start: Int, val end: Int, val accent: Int, val ink: Int) {
    MIST(0xF1FAFF, 0xD5E9FA, 0x396991, 0x142F49),
    MINT(0xF1FFF7, 0xD0F0E4, 0x237968, 0x123830),
    LILAC(0xFAF6FF, 0xE7DFF9, 0x70549A, 0x362747),
    PAPER(0xFFF7DF, 0xF1E6CC, 0x956629, 0x352919),
    TIDE(0x103D48, 0x101D37, 0x81E4D4, 0xF4FFFC),
    IRIS(0x392B55, 0x191D3D, 0xD6BEFF, 0xFFF8FF),
    NIGHT(0x171C27, 0x080B12, 0xB0C7EA, 0xFAFBFF);

    val light get() = (start shr 16) > 128

    fun colors(opacity: Float, cover: Boolean): IntArray {
        val alpha = (opacity.coerceIn(if (cover) .92f else .15f, 1f) * 255).roundToInt() shl 24
        return intArrayOf(alpha or start, alpha or end)
    }
}

internal object CaptionLayout {
    fun sizes(scale: Float): IntRange {
        val factor = scale.coerceIn(.6f, 1.8f)
        return (13 * factor).roundToInt().coerceAtLeast(10)..(23 * factor).roundToInt()
    }

    /** Each page contains whole lines only. Allow nonuniform line heights (emoji and fallback fonts). */
    fun pages(lines: Int, room: Int, top: (Int) -> Int): List<IntRange> {
        val pages = mutableListOf<IntRange>()
        var start = 0
        while (start < lines) {
            var end = start + 1
            while (end < lines && top(end + 1) - top(start) <= room) end++
            pages.add(start until end)
            start = end
        }
        return pages
    }

    fun dwellMs(characters: Int) = (2200L + characters * 145L).coerceIn(3500L, 12000L)
}
