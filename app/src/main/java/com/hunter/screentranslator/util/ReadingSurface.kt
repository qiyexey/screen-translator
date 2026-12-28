package com.hunter.screentranslator.util

/** Local colour and stroke analysis. Only keep a reconstructed patch when the
 * background agrees with the sampled paper and contains visible detail. */
internal data class ReadingSurface(val ink: OverlayInk, val type: SourceType?, val paper: IntArray?) {
    companion object {
        fun inspect(pixels: IntArray, width: Int, sampled: OverlayInk, immersive: Boolean = false): ReadingSurface {
            val height = pixels.size / width
            // Dense coloured glyphs can tint the median in tightly cropped labels.
            // Prefer two matching, quiet edges, never one edge alone or a different panel.
            val base = if (immersive && sampled.start == sampled.end) {
                val top = IntArray(21) { pixels[it * (width - 1) / 20] }
                val bottom = IntArray(21) { pixels[(height - 1) * width + it * (width - 1) / 20] }
                val paper = OverlayInk.median(top + bottom)
                if (OverlayInk.distance(paper, sampled.start) in 8..22 &&
                    top.count { OverlayInk.distance(paper, it) <= 7 } >= 15 &&
                    bottom.count { OverlayInk.distance(paper, it) <= 7 } >= 15)
                    OverlayInk(paper, sampled.text) else sampled
            } else sampled
            val length = if (base.vertical) height else width
            val ramp = IntArray(length) {
                OverlayInk.blend(base.start, base.end, it, maxOf(1, length - 1))
            }
            val mask = ByteArray(pixels.size)
            val colors = IntArray(256)
            var written = 0
            var strokes = 0
            var detail = 0
            var uncertain = 0
            var flat = 0
            for (i in pixels.indices) {
                val bg = ramp[if (base.vertical) i / width else i % width]
                val diff = OverlayInk.distance(pixels[i], bg)
                if (diff <= 7) flat++
                when {
                    diff <= 24 -> if (diff >= 3) detail++
                    diff < 56 -> { mask[i] = 1; uncertain++ }
                    else -> {
                        mask[i] = 2
                        strokes++
                        if (OverlayInk.contrast(bg, pixels[i]) >= 4.5) {
                            colors[written++ % colors.size] = pixels[i]
                        }
                    }
                }
            }
            if (strokes < 12 || strokes > pixels.size * .48 || uncertain > pixels.size * .22) {
                return ReadingSurface(base, null, null)
            }
            var ink = if (written >= 8) {
                val color = OverlayInk.median(colors.copyOf(minOf(written, colors.size)))
                if (OverlayInk.contrast(base.start, color) >= 4.5 &&
                    OverlayInk.contrast(base.end, color) >= 4.5) base.copy(text = color) else base
            } else base
            // Measure against a binary foreground so a changing background cannot thicken strokes.
            val row = IntArray(width)
            // On coloured controls the highest-contrast fallback may have the opposite
            // polarity to the actual glyphs. Measure them before choosing the replacement ink.
            val edgeX = minOf(maxOf(6, height / 6), width / 80)
            val edgeY = minOf(10, height / 12)
            val wide = width > height * 3
            // Wide paragraphs can start close to the edge. Exclude full rules separately
            // so a tight crop does not shave pixels from the first and last line.
            val trimY = if (wide) minOf(edgeY, height / 20) else edgeY
            val type = SourceType.measure(width, height, OverlayInk(-1, -16777216)) { y ->
                var marks = 0
                var interior = false
                val margin = minOf(width / 24, height / 2)
                for (x in row.indices) {
                    val i = y * width + x
                    val bg = ramp[if (base.vertical) y else x]
                    val mark = if (immersive) x in edgeX until width - edgeX && y in trimY until height - trimY
                        else OverlayInk.distance(pixels[i], ink.text) * 3 < OverlayInk.distance(bg, ink.text) * 2
                    if (mask[i].toInt() == 2 && mark) {
                        row[x] = -16777216
                        marks++
                        if (x in margin until width - margin) interior = true
                    } else row[x] = -1
                }
                // A shifted crop can put the rounded corners and divider into a
                // separate apparent line. Do not count them toward the type or alignment.
                if (immersive && wide && (y < height / 4 || y >= height * 3 / 4) &&
                    (!interior || marks > width * .8f)) {
                    row.fill(-1)
                }
                row
            }
            // Very short text can still have a clear colour even if layout cannot
            // establish a font size. Require a quiet background in that case.
            if (immersive && (type != null || flat >= pixels.size * .60)) {
                ink = originalInk(pixels, width, mask, ramp, ink, edgeX, edgeY, strokes)
                if (type == null) return ReadingSurface(ink, null, null)
                // On a solid background interpolating between JPEG halos leaves a ghost
                // of the original lettering, especially when the translation is shorter.
                if ((flat >= pixels.size * .50 || base != sampled) && base.start == base.end) {
                    val paper = if (type.centered && wide) {
                        // The centered run has clear margins. Leave the original corners
                        // and the horizontal rules at the top and bottom of the bar alone.
                        val patch = IntArray(pixels.size) { ink.start }
                        val keep = minOf(width / 24, height / 2)
                        for (y in 0 until height) {
                            val start = y * width
                            val end = start + width
                            if ((y < edgeY || y >= height - edgeY) &&
                                (start until end).count { mask[it].toInt() != 0 } > width * .8f) {
                                pixels.copyInto(patch, start, start, end)
                            } else {
                                pixels.copyInto(patch, start, start, start + keep)
                                pixels.copyInto(patch, end - keep, end - keep, end)
                            }
                        }
                        patch
                    } else null
                    return ReadingSurface(ink, type, paper)
                }
            }
            if (type == null || detail < pixels.size / 40) return ReadingSurface(ink, type, null)

            // Expand one pixel over antialiasing, without propagating the expansion.
            for (i in mask.indices) {
                if (mask[i].toInt() != 2) continue
                fun mark(j: Int) { if (mask[j].toInt() == 0) mask[j] = 1 }
                if (i % width != 0) mark(i - 1)
                if (i % width != width - 1) mark(i + 1)
                if (i >= width) mark(i - width)
                if (i < mask.size - width) mark(i + width)
            }
            val paper = pixels.copyOf()
            val gaps = IntArray(mask.size) { Int.MAX_VALUE }
            // Prefer the shortest bracket through a stroke. Both anchors must be original paper.
            fun interpolate(start: Int, stride: Int, count: Int) {
                var left = -1
                for (pos in 0 until count) {
                    val i = start + pos * stride
                    if (mask[i].toInt() != 0) continue
                    val gap = pos - left
                    if (left >= 0 && gap in 2..64) {
                        val a = pixels[start + left * stride]
                        for (k in 1 until gap) {
                            val index = start + (left + k) * stride
                            if (gap < gaps[index]) {
                                gaps[index] = gap
                                paper[index] = OverlayInk.blend(a, pixels[i], k, gap)
                            }
                        }
                    }
                    left = pos
                }
            }
            for (y in 0 until height) interpolate(y * width, 1, width)
            for (x in 0 until width) interpolate(x, width, height)
            for (i in mask.indices) {
                if (mask[i].toInt() != 0 && gaps[i] == Int.MAX_VALUE) {
                    paper[i] = ramp[if (base.vertical) i / width else i % width]
                }
                if (i % 7 == 0 && OverlayInk.contrast(paper[i], ink.text) < 4.5) {
                    return ReadingSurface(ink, type, null)
                }
            }
            return ReadingSurface(ink, type, paper)
        }

        /** Recover the hue of the strongest interior strokes, even when no antialiased
         * pixel meets the display contrast target. Ignore thin rules along control edges. */
        private fun originalInk(
            pixels: IntArray, width: Int, mask: ByteArray, ramp: IntArray, ink: OverlayInk,
            edgeX: Int, edgeY: Int, strokes: Int
        ): OverlayInk {
            val height = pixels.size / width
            val samples = IntArray(384)
            val strengths = IntArray(samples.size)
            var n = 0
            // Sample across the full label rather than collecting just the last word.
            val stride = (strokes + samples.size - 1) / samples.size
            var seen = 0
            for (i in pixels.indices) {
                if (mask[i].toInt() != 2) continue
                if (seen++ % stride != 0) continue
                val x = i % width
                val y = i / width
                if (x !in edgeX until width - edgeX || y !in edgeY until height - edgeY) continue
                val slot = n++
                val bg = ramp[if (ink.vertical) y else x]
                samples[slot] = pixels[i]
                strengths[slot] = OverlayInk.distance(bg, pixels[i])
            }
            if (n < 12) return ink
            return ink.strokeColor(samples, strengths, n) ?: ink
        }
    }
}
