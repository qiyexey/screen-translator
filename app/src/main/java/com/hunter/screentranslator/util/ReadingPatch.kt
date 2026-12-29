package com.hunter.screentranslator.util

/** Coordinates in the captured frame, not display pixels. A crop is safe only
 * after all labels intersecting it have been removed from the visible overlay. */
internal data class ReadingPatch(val box: RegionText, val width: Int, val height: Int) {
    fun intersects(left: Int, top: Int, right: Int, bottom: Int) =
        box.left < right && box.right > left && box.top < bottom && box.bottom > top

    fun affects(row: RegionText) = intersects(row.left, row.top, row.right, row.bottom)

    companion object {
        fun plan(change: RegionText, width: Int, height: Int, rows: List<RegionText>,
                 masks: List<RegionText>, area: ReadingArea?): ReadingPatch? {
            if (width <= 0 || height <= 0) return null
            val limit = if (area == null || area.exclude) RegionText("", 0, 0, width, height)
                else area.scaled(width, height) ?: return null
            val padX = (width / 20).coerceIn(12, 80)
            val padY = (height / 80).coerceIn(8, 32)
            var l = maxOf(limit.left, change.left - padX)
            var t = maxOf(limit.top, change.top - padY)
            var r = minOf(limit.right, change.right + padX)
            var b = minOf(limit.bottom, change.bottom + padY)
            if (l >= r || t >= b) return null
            val anchors = masks + rows
            // Never cut off a previous word or leave half a translated label in the crop.
            do {
                val previousSpan = (r - l) + (b - t)
                for (a in anchors) {
                    if (a.right <= l || a.left >= r || a.top >= b || a.bottom <= t) continue
                    l = minOf(l, maxOf(limit.left, a.left - 2))
                    t = minOf(t, maxOf(limit.top, a.top - 2))
                    r = maxOf(r, minOf(limit.right, a.right + 2))
                    b = maxOf(b, minOf(limit.bottom, a.bottom + 2))
                }
                if ((r - l).toLong() * (b - t) * 2 >= width.toLong() * height) return null
            } while (previousSpan != (r - l) + (b - t))
            val box = RegionText("", l, t, r, b)
            return if (area?.allows(box, width, height) == false) null else ReadingPatch(box, width, height)
        }
    }
}
