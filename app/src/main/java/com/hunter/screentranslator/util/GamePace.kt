package com.hunter.screentranslator.util

/** Burst after a new page, back off on static frames. Respect explicit slower intervals. */
internal class GamePace {
    private var quiet = 0
    private var burst = 0

    fun reset() {
        quiet = 0
        burst = 0
    }

    fun changed() {
        quiet = 0
        burst = 5
    }

    fun idle() {
        if (burst > 0) burst--
        quiet = (quiet + 1).coerceAtMost(15)
    }

    fun delayMs(base: Long, confirmation: Long?, overlap: Boolean): Long {
        if (base > 400 || overlap) return confirmation ?: base
        return when {
            confirmation != null -> if (confirmation <= 180) 125L else confirmation
            burst > 0 -> 220L
            quiet >= 12 -> 650L
            quiet >= 7 -> 500L
            else -> base
        }
    }
}
