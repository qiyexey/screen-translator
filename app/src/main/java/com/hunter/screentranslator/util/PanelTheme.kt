package com.hunter.screentranslator.util

internal enum class PanelTheme {
    PAGE, SYSTEM, LIGHT, DARK;

    fun isDark(pageDark: Boolean?, systemDark: Boolean): Boolean = when (this) {
        PAGE -> pageDark ?: systemDark
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: PAGE

        // Median brightness rejects isolated glyphs, the floating ball and small icons.
        fun sample(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean? {
            if (width <= 0 || height <= 0) return null
            val values = IntArray(99)
            var count = 0
            for (row in 0..8) for (column in 0..10) {
                val c = pixel((2 * column + 1) * width / 22, (2 * row + 1) * height / 18)
                if (c ushr 24 < 128) continue
                values[count++] = ((c shr 16 and 255) * 54 + (c shr 8 and 255) * 183 + (c and 255) * 19) / 256
            }
            if (count < 50) return null
            values.sort(0, count)
            return values[count / 2] < 138
        }
    }
}

internal enum class PanelColors(
    val surface: Int, val text: Int, val secondary: Int, val hint: Int,
    val icon: Int, val divider: Int, val error: Int, val warning: Int, val chip: Int
) {
    LIGHT(0xfffafbff.toInt(), 0xff16202c.toInt(), 0xff354253.toInt(), 0xff455467.toInt(),
        0xff344354.toInt(), 0x32212c3c, 0xff9b201a.toInt(), 0xff744300.toInt(), 0x12212c3c),
    DARK(0xff191e26.toInt(), -1, 0xffd6dce6.toInt(), 0xffc0c9d7.toInt(),
        0xffe0e6ee.toInt(), 0x36ffffff, 0xffffaca5.toInt(), 0xffffd180.toInt(), 0x24ffffff);

    fun accent(color: Int): Int {
        fun mix(channel: Int) = if (this == DARK) (channel * 2 + 255 * 3) / 5 else channel * 45 / 100
        return (255 shl 24) or (mix(color shr 16 and 255) shl 16) or
            (mix(color shr 8 and 255) shl 8) or mix(color and 255)
    }
}
