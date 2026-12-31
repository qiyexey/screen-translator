package com.hunter.screentranslator.util

import kotlin.math.abs
import kotlin.math.roundToInt

/** Base caps in screen pixels, before the reader's own scale. An accessibility rectangle
 * can include several lines, padding, an icon or an entire card. Its height is not a font. */
internal object ReadingFont {
    /** A neighbouring line can move the median. Keep small changes, never mask a genuine resize. */
    fun steady(previous: Int?, computed: Int, density: Float, measured: Int?): Int {
        if (previous == null || previous <= 0) return computed
        val tolerance = if (measured == null) minOf(2f * density, computed * .1f) else density
        return if (abs(previous - computed) <= tolerance) previous else computed
    }

    fun sizes(
        rows: List<RegionText>, measured: List<Int?>, roles: List<ReadingRole>, density: Float,
        ocr: Boolean, headings: Set<RegionText>, buttons: Set<RegionText>
    ): List<Int> {
        require(measured.size == rows.size && roles.size == rows.size)
        val samples = rows.mapIndexed { i, r ->
            val height = (r.bottom - r.top).toFloat()
            val size = measured[i]?.toFloat() ?: if (ocr) height * .8f else null
            size?.takeIf {
                r !in headings && r !in buttons && roles[i] != ReadingRole.BUTTON && roles[i] != ReadingRole.HEADING &&
                    it in 10f * density..20f * density && it <= height * 1.15f
            }
        }
        return rows.mapIndexed { i, row ->
            val height = (row.bottom - row.top).coerceAtLeast(1)
            val lineHeight = height.toFloat() / (1 + row.text.count { it == '\n' })
            val nearby = rows.indices.filter { j ->
                val other = rows[j]
                i != j && samples[j] != null && abs(other.top - row.top) <= 240 * density &&
                    minOf(row.right, other.right) > maxOf(row.left, other.left)
            }.sortedBy { abs(rows[it].top - row.top) }.take(6).mapNotNull { samples[it] }.sorted()
            val base = if (nearby.size >= 2) nearby[(nearby.size - 1) / 2] else density * 16
            val raw = measured[i]?.toFloat()?.takeIf { it in 6f * density..30f * density && it <= lineHeight * 1.15f }
            val title = roles[i] == ReadingRole.HEADING
            val cap = when {
                row in buttons || roles[i] == ReadingRole.BUTTON -> 16f * density
                title && row in headings -> minOf(26f * density, base * 1.75f)
                title && (raw != null || ocr && lineHeight <= density * 34) ->
                    minOf(23f * density, base * 1.5f)
                roles[i] == ReadingRole.MESSAGE -> minOf(18f * density, base * 1.15f)
                else -> minOf(20f * density, base * 1.2f)
            }
            val fallback = if (title && (row in headings || ocr && lineHeight <= density * 34))
                minOf(cap, 21f * density) else base
            val natural = raw ?: minOf(lineHeight * .8f, fallback)
            minOf(natural, cap).roundToInt().coerceAtLeast(1)
        }
    }
}

internal object ReadingFit {
    fun spacing(natural: Float, available: Int, plain: Int, lines: Int): Float {
        if (lines <= 1 || plain <= 0 || natural <= 1f) return natural
        val gaps = plain.toFloat() * (lines - 1) / lines
        return (1f + (available - plain) / gaps).coerceIn(1f, natural)
    }
}
