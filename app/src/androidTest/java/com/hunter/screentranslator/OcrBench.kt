package com.hunter.screentranslator

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import com.hunter.screentranslator.util.OcrEngine
import com.hunter.screentranslator.util.ReadingProbe
import com.hunter.screentranslator.util.RegionText
import kotlinx.coroutines.runBlocking

/** Device benchmark using only generated text. Never captures the device screen. */
class OcrBench : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { start() }

    override fun onStart() {
        val report = Bundle()
        try {
            runBlocking {
                val original = Bitmap.createBitmap(1256, 2760, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(original)
                canvas.drawColor(-1)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                val cases = listOf("Gate B12 opens at 08:45", "Order 30875 total 19.95", "第36页 Chapter 7 明天见",
                    "Read the small print.", "WiFi 5GHz 频道 48", "The river turns east.")
                val expected = List(30) { i -> cases[i % cases.size] }
                expected.forEachIndexed { i, line ->
                    paint.textSize = 16f + i / 6 * 6
                    canvas.drawText(line, 88f, 120f + i * 90f, paint)
                }
                fun clean(s: String) = s.filterNot { it.isWhitespace() }
                for (height in listOf(1600, 2560)) {
                    val frame = Bitmap.createScaledBitmap(original, 1256 * height / 2760, height, true)
                    val lines = if (height == 1600) OcrEngine.recognizeFor(frame, "zh", throwOnFailure = true)
                        else OcrEngine.recognizeReading(frame, "zh")
                    val matches = expected.indices.filter { i ->
                        lines.any { kotlin.math.abs(it.box.centerY() * 2760 / height - (120 + i * 90)) < 45 &&
                            clean(it.text) == clean(expected[i]) }
                    }
                    report.putString("errors$height", (expected.indices - matches.toSet()).joinToString(" | ") { i ->
                        "$i=" + lines.filter { kotlin.math.abs(it.box.centerY() * 2760 / height - (120 + i * 90)) < 45 }.joinToString { it.text }
                    })
                    report.putString("height$height", "exact=${matches.size}/30 small=${matches.count { it < 12 }}/12 rows=${lines.size} missed=${expected.indices - matches.toSet()}")
                    if (height == 2560) {
                        fun probe(bitmap: Bitmap): ReadingProbe {
                            val column = IntArray(height)
                            return ReadingProbe.columns(bitmap.width, height) { x ->
                                bitmap.getPixels(column, 0, 1, x, 0, 1, height)
                                column
                            }
                        }
                        val base = probe(frame)
                        val shifted = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
                        val shiftedCanvas = Canvas(shifted)
                        shiftedCanvas.drawColor(-1)
                        shiftedCanvas.drawBitmap(original, 0f, -35f, null)
                        val moved = Bitmap.createScaledBitmap(shifted, frame.width, height, true)
                        val next = probe(moved)
                        val offsets = lines.map { line ->
                            val r = line.box
                            base.follow(next, RegionText(line.text, r.left, r.top, r.right, r.bottom), frame.width, height, 0)
                        }
                        report.putString("motion", "correct=${offsets.count { it == -32 || it == -33 }} " +
                            "hidden=${offsets.count { it == null }} wrong=${offsets.filterNot { it == null || it == -32 || it == -33 }}")
                        moved.recycle()
                        shifted.recycle()
                    }
                    frame.recycle()
                }
                original.recycle()
            }
            finish(-1, report)
        } catch (e: Exception) {
            report.putString("error", e.toString())
            finish(0, report)
        }
    }
}
