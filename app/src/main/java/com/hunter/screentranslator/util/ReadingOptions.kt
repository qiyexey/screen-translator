package com.hunter.screentranslator.util

/** Only send whole labels within the reading area. Scale the bounds when the display changes. */
internal data class ReadingArea(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val width: Int, val height: Int, val exclude: Boolean
) {
    fun scaled(w: Int, h: Int): RegionText? {
        if (width <= 0 || height <= 0 || w <= 0 || h <= 0) return null
        val l = ((left.toLong() * w + width - 1) / width).toInt().coerceIn(0, w)
        val t = ((top.toLong() * h + height - 1) / height).toInt().coerceIn(0, h)
        val r = (right.toLong() * w / width).toInt().coerceIn(0, w)
        val b = (bottom.toLong() * h / height).toInt().coerceIn(0, h)
        return if (l < r && t < b) RegionText("", l, t, r, b) else null
    }

    fun allows(row: RegionText, w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0 || width <= 0 || height <= 0) return false
        val l = left.toLong() * w
        val t = top.toLong() * h
        val r = right.toLong() * w
        val b = bottom.toLong() * h
        val x = row.left.toLong() * width
        val y = row.top.toLong() * height
        val end = row.right.toLong() * width
        val base = row.bottom.toLong() * height
        return if (exclude) end <= l || base <= t || x >= r || y >= b
        else x >= l && y >= t && end <= r && base <= b
    }
}

internal enum class Paper(val title: String, val ink: OverlayInk?) {
    AUTO("跟随原文", null),
    LIGHT("白纸", OverlayInk(0xfffafafa.toInt(), 0xff15202c.toInt())),
    WARM("暖黄", OverlayInk(0xfffff1d4.toInt(), 0xff49321c.toInt())),
    NIGHT("夜读", OverlayInk(0xff142039.toInt(), 0xffebefff.toInt()))
}

internal data class ReadingStyle(
    val scale: Int = 100, val spacing: Int = 100, val opacity: Int = 100,
    val paper: Paper = Paper.AUTO, val paired: Boolean = false
) {
    fun encode() = listOf(scale, spacing, opacity, paper.name, paired).joinToString("|")

    companion object {
        fun parse(value: String?): ReadingStyle {
            val parts = value.orEmpty().split('|')
            fun number(i: Int, range: IntRange) = parts.getOrNull(i)?.toIntOrNull()?.coerceIn(range) ?: 100
            return ReadingStyle(number(0, 75..150), number(1, 90..150), number(2, 40..100),
                Paper.entries.find { it.name == parts.getOrNull(3) } ?: Paper.AUTO, parts.getOrNull(4) == "true")
        }

        fun load(pkg: String?): ReadingStyle {
            val global = Experience.store.getString("reader.style", null)
            return parse(if (pkg == null) global else Experience.store.getString("reader.style.$pkg", global))
        }
    }
}
