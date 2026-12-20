package com.hunter.screentranslator.util

import com.hunter.screentranslator.App

internal enum class ReadingMode {
    SMART, STANDARD, OCR, COMPAT;

    companion object {
        private val device by lazy { App.instance.getSharedPreferences("reading_device", 0) }

        fun parse(name: String?) = entries.firstOrNull { it.name == name } ?: SMART

        var selected: ReadingMode
            get() = parse(Experience.store.getString("reading_mode", null))
            set(value) {
                Experience.store.edit().putString("reading_mode", value.name).apply()
            }

        var disconnected: Boolean
            get() = device.getBoolean("disconnected", false)
            set(value) {
                device.edit().putBoolean("disconnected", value).apply()
            }

        private var history: ReadingHistory
            get() = ReadingHistory(device.getLong("last_drop", 0L), device.getBoolean("prefer_ocr", false))
            set(value) {
                device.edit().putLong("last_drop", value.lastDrop)
                    .putBoolean("prefer_ocr", value.preferOcr).apply()
            }

        fun recordDrop() {
            history = history.dropped(System.currentTimeMillis())
        }

        fun clearDrops() {
            history = ReadingHistory()
        }

        fun recommendation(connected: Boolean): ReadingMode =
            history.resolve(SMART, connected, System.currentTimeMillis())

        fun usesOcr(connected: Boolean) =
            history.resolve(selected, connected, System.currentTimeMillis()) == OCR

        // The accessibility service calls this while connected.
        val effective: ReadingMode get() = history.resolve(selected, true, System.currentTimeMillis())
    }
}

/** Only unbinding during node reading counts. A successful retry clears the local preference. */
internal data class ReadingHistory(val lastDrop: Long = 0L, val preferOcr: Boolean = false) {
    private fun recent(now: Long) = lastDrop > 0 && now >= lastDrop && now - lastDrop <= DAY_MS

    fun dropped(now: Long) = ReadingHistory(now, preferOcr || recent(now))

    fun resolve(mode: ReadingMode, connected: Boolean, now: Long): ReadingMode = when {
        mode != ReadingMode.SMART -> mode
        preferOcr || (!connected && recent(now)) -> ReadingMode.OCR
        else -> ReadingMode.STANDARD
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        const val STABLE_MS = 60_000L
    }
}
