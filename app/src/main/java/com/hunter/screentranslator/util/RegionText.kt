package com.hunter.screentranslator.util

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext

internal data class RegionText(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    private fun area() = (right - left).toLong() * (bottom - top)

    // 同一文本的父子节点、OCR 紧框和控件宽框，只要较小框大半重合就视为同一处。
    internal fun substantialOverlap(other: RegionText): Boolean {
        val w = minOf(right, other.right) - maxOf(left, other.left)
        val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
        return w > 0 && h > 0 && w.toLong() * h >= minOf(area(), other.area()) * 0.6
    }

    companion object {
        fun merge(nodes: List<RegionText>, ocr: List<RegionText>): List<RegionText> {
            val kept = mutableListOf<RegionText>()
            for (node in nodes.sortedBy { it.area() }) {
                if (kept.none { it.text == node.text && it.substantialOverlap(node) }) kept.add(node)
            }
            // 优先保留无障碍原文，避免识别误差导致同一行被盖两次。
            val extra = ocr.filter { line -> kept.none { it.substantialOverlap(line) } }
            return (kept + extra).sortedWith(compareBy({ it.top }, { it.left }))
        }
    }
}

/** 一次整段请求失败时保留错误。只有成功但无法对齐时才按不同原文补译。 */
internal suspend fun translateRegionLines(
    lines: List<String>,
    translate: suspend (String) -> Result<String>,
    publish: suspend (Int, String) -> Unit
): List<String?> = coroutineScope {
    val groups = lines.indices.groupBy { lines[it] }
    val whole = translate(groups.keys.joinToString("\n")).getOrThrow()
    ensureActive()
    check(whole.isNotBlank()) { "引擎返回了空译文" }
    val split = if (groups.size == 1) listOf(whole.trim()) else whole.trim().lines().map { it.trim() }
    val aligned = split.size == groups.size && split.none { it.isBlank() }
    val out = MutableList<String?>(lines.size) { null }
    val permits = Semaphore(3)
    groups.entries.mapIndexed { i, (text, positions) ->
        async {
            val value = if (aligned) split[i] else permits.withPermit {
                coroutineContext.ensureActive()
                translate(text).getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            }
            if (value != null) for (index in positions) {
                coroutineContext.ensureActive()
                out[index] = value
                publish(index, value)
            }
        }
    }.awaitAll()
    out
}
