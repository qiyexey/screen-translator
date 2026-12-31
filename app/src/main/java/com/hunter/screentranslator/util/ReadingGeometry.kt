package com.hunter.screentranslator.util

/** Coordinate space mirrored by MediaProjection. The floating window may exclude system bars.
 * Only the renderer subtracts the window origin, never the recognition or tracking stages. */
internal data class ReadingDisplay(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }

    fun selection(box: RegionText, exclude: Boolean): ReadingArea? {
        val l = maxOf(0, box.left)
        val t = maxOf(0, box.top)
        val r = minOf(width, box.right)
        val b = minOf(height, box.bottom)
        return if (l >= r || t >= b) null else ReadingArea(l, t, r, b, width, height, exclude)
    }

    fun mask(box: RegionText, fw: Int, fh: Int): RegionText {
        fun x(px: Int) = (px.toLong() * fw / width).toInt()
        fun y(px: Int) = (px.toLong() * fh / height).toInt()
        return RegionText("", x(box.left) - 3, y(box.top) - 3, x(box.right) + 3, y(box.bottom) + 3)
    }
}

/** Preserve edge-icon insets only while the same node moves without a layout change. */
internal data class ReadingAnchor(val original: RegionText, val insetLeft: Int, val insetRight: Int) {
    fun follow(next: RegionText): RegionText? {
        if (next.left != original.left || next.right != original.right ||
            next.bottom - next.top != original.bottom - original.top ||
            insetLeft < 0 || insetRight < 0 || next.right - next.left <= insetLeft + insetRight) return null
        return next.copy(left = next.left + insetLeft, right = next.right - insetRight)
    }
}
