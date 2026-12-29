package com.hunter.screentranslator.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

enum class ReadingRole {
    NORMAL, HEADING, BODY, BUTTON, MESSAGE, STORY;

    internal val hint: String get() = when (this) {
        NORMAL -> ""
        HEADING -> "用自然、简明的标题措辞，保留专有名词。"
        STORY -> "按叙事段落翻译，保留人称、时态、对白语气与引号，保持人物译名和指代一致，不添加情节。"
        BODY -> "结合相邻行判断词义、指代和语气，保持人名与术语一致。"
        BUTTON -> "用简短常用的界面操作词，保留操作意图，避免添加句号。"
        MESSAGE -> "按对话顺序理解上下文，保持说话人的口吻与称呼，勿代替对方回答。"
    }
}

/** Access order keeps frequently revisited screens warm for the current reading session. */
internal class ReadingCache : LinkedHashMap<String, String>(128, .75f, true) {
    var retryMissing = false
    var returning = false
    var failedKeys: Set<String> = emptySet()
    override fun clear() {
        retryMissing = false
        returning = false
        failedKeys = emptySet()
        super.clear()
    }
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 512
}

internal class ReadingPlan private constructor(
    private val rows: List<RegionText>,
    val roles: List<ReadingRole>,
    private val blocks: List<List<Int>>,
    private val scope: String, private val pinned: List<String?>, private val mixed: List<MixedReading?>
) {
    companion object {
        private val quoted = Regex("""[「『“"]..+?[」』”"]""")
        private val narrative = Regex("""(?i)\b(?:said|whispered|replied|murmured|shouted|asked)\b|と言った|と答えた|つぶやいた|と尋ねた|说道|答道|低声说""")
        fun create(
            rows: List<RegionText>, width: Int, sizes: List<Int?>,
            buttons: Set<RegionText>, headings: Set<RegionText>, chat: Boolean,
            smart: Boolean, context: Boolean, scope: String, mixedTarget: String? = null,
            memory: (String) -> String? = { null }
        ): ReadingPlan {
            require(rows.size == sizes.size)
            val pinned = rows.map { memory(it.text) }
            val mixed = rows.map { row -> mixedTarget?.let { MixedReading.split(row.text, it) } }
            val measured = sizes.filterNotNull().sorted()
            val normal = measured.getOrNull((measured.size - 1) / 2)
            // A left/right/left exchange is a useful visual hint on OCR pages without app metadata.
            fun side(r: RegionText): Int = when {
                r.right - r.left > width * 0.68 -> 0
                r.left < width * 0.18 && r.right < width * 0.8 -> -1
                r.right > width * 0.82 && r.left > width * 0.2 -> 1
                else -> 0
            }
            val bubbles = mutableSetOf<Int>()
            for (i in 1 until rows.lastIndex) {
                val a = rows[i - 1]
                val b = rows[i]
                val c = rows[i + 1]
                val gap = (sizes[i] ?: minOf(width / 20, b.bottom - b.top)) * 2
                if (side(b) != 0 && side(a) == -side(b) && side(c) == side(a) &&
                    b.top - a.bottom in 0..gap && c.top - b.bottom in 0..gap) {
                    bubbles.addAll(listOf(i - 1, i, i + 1))
                }
            }
            val roles = rows.mapIndexed { i, r ->
                val w = r.right - r.left
                val h = r.bottom - r.top
                val size = sizes[i]
                val short = r.text.length <= 48
                val toolbar = short && w < width * 0.38 && rows.any { other ->
                    other != r && other.text.length <= 24 &&
                        (other.left >= r.right || r.left >= other.right) &&
                        abs(other.top + other.bottom - r.top - r.bottom) < h / 2
                }
                when {
                    r in buttons -> ReadingRole.BUTTON
                    !smart && !context -> ReadingRole.NORMAL
                    r in headings -> ReadingRole.HEADING
                    toolbar -> ReadingRole.BUTTON
                    (chat && w < width * 0.94) || i in bubbles -> ReadingRole.MESSAGE
                    short && normal != null && size != null && size >= normal * 1.23 -> ReadingRole.HEADING
                    else -> ReadingRole.BODY
                }
            }
            val blocks = mutableListOf<MutableList<Int>>()
            for (i in rows.indices) {
                val last = blocks.lastOrNull()
                val row = rows[i]
                val prev = last?.lastOrNull()?.let(rows::get)
                val join = if (mixed[i] != null || mixed.getOrNull(i - 1) != null ||
                    pinned[i] != null || pinned.getOrNull(i - 1) != null || !context || last == null || prev == null || last.size >= 8 ||
                    last.sumOf { rows[it].text.length + 1 } + row.text.length > 800) false else {
                    val gap = row.top - prev.bottom
                    val em = sizes[i] ?: minOf(row.bottom - row.top, prev.bottom - prev.top, width / 20)
                    val sameColumn = abs(prev.left - row.left) <= em &&
                        minOf(row.right, prev.right) > maxOf(row.left, prev.left)
                    val prior = roles[last.last()]
                    when (roles[i]) {
                        ReadingRole.MESSAGE -> prior == ReadingRole.MESSAGE && gap in 0..(em * 2)
                        ReadingRole.BODY -> sameColumn && gap in 0..em &&
                            (prior == ReadingRole.BODY || prior == ReadingRole.HEADING)
                        else -> false
                    }
                }
                if (join && last != null) last.add(i) else blocks.add(mutableListOf(i))
            }
            val resolved = roles.toMutableList()
            if (context && !chat) {
                for (block in blocks) {
                    if (block.any { roles[it] != ReadingRole.BODY }) continue
                    val text = block.joinToString(" ") { rows[it].text }
                    if (text.length >= 45 && quoted.containsMatchIn(text) && narrative.containsMatchIn(text)) {
                        block.forEach { resolved[it] = ReadingRole.STORY }
                    }
                }
            }
            return ReadingPlan(rows, resolved, blocks, scope, pinned, mixed)
        }
    }

    // Include order and repeated lines. Keep only the visible block in the session key.
    val keys: List<String> = MutableList(rows.size) { "" }.also { keys ->
        for (block in blocks) {
            val text = block.joinToString("\n") { rows[it].text }
            val prefix = "$scope|${roles[block.first()]}|${roles[block.last()]}|"
            for ((position, i) in block.withIndex()) keys[i] = "$prefix$position|${pinned[i].orEmpty().length}:${pinned[i].orEmpty()}|$text"
        }
    }

    private data class Work(val block: List<Int>, val pending: List<Int>, val role: ReadingRole, val priority: Int)

    private class BlockFailure(cause: Throwable) : Exception(cause)

    var incomplete = 0
        private set

    suspend fun render(
        missing: List<Int>, cache: MutableMap<String, String>,
        request: suspend (ReadingRole, String) -> Result<String>,
        viewportHeight: Int = 0, allowPanelRetry: Boolean = false, paint: (Int, String) -> Unit
    ) {
        val missingRows = missing.toSet()
        val retry = (cache as? ReadingCache)?.retryMissing == true
        val deferred = if (cache is ReadingCache && cache.returning && !retry) cache.failedKeys else emptySet()
        if (cache is ReadingCache) {
            cache.retryMissing = false
            cache.returning = false
        }
        incomplete = 0
        val destinations = rows.indices.filter { it in missingRows }.groupBy { keys[it] }
        // Use the first occurrence of each entire context block as the source, even
        // if only a later copy needs repainting. The position is part of the key.
        val needed = rows.indices.distinctBy { keys[it] }.filterTo(mutableSetOf()) {
            keys[it] in destinations && (keys[it] !in deferred || cache.containsKey(keys[it]) || pinned[it] != null)
        }
        var hasTranslation = missingRows.size < rows.size
        fun display(i: Int, value: String) {
            if (value == rows[i].text) return
            for (index in destinations.getValue(keys[i])) paint(index, value)
            hasTranslation = true
        }
        val singles = mutableListOf<Int>()
        val work = mutableListOf<Work>()
        val height = viewportHeight.takeIf { it > 0 } ?: (rows.maxOfOrNull { it.bottom } ?: 0).coerceAtLeast(1)
        fun priority(i: Int): Int {
            val penalty = when (roles[i]) {
                ReadingRole.BUTTON -> 3 * height
                ReadingRole.HEADING -> height / 2
                else -> 0
            }
            return destinations.getValue(keys[i]).minOf { index ->
                val row = rows[index]
                abs(row.top + row.bottom - height)
            } + penalty
        }
        fun publish(i: Int, value: String) {
            if (cache !is ReadingCache && cache.size >= 256) cache.remove(cache.keys.first())
            cache[keys[i]] = value
            display(i, value)
        }
        for (block in blocks) {
            coroutineContext.ensureActive()
            if (block.size == 1) {
                val i = block.first()
                if (i in needed) {
                    // A correction made for this session can override a saved translation.
                    val fixed = cache[keys[i]] ?: pinned[i]
                    if (fixed == null && mixed[i] != null) work.add(Work(block, block, roles[i], priority(i)))
                    else if (fixed == null) singles.add(i)
                    else display(i, fixed)
                }
                continue
            }
            val pending = block.filter { i ->
                if (i !in needed) return@filter false
                val hit = cache[keys[i]]
                if (hit != null) display(i, hit)
                hit == null
            }
            if (pending.isEmpty()) continue
            if (retry && pending.size < block.size) {
                // The merged request was already tried. Do not resend completed lines.
                singles.addAll(pending)
                continue
            }
            val role = roles[block.last()]
            work.add(Work(block, pending, role, pending.minOf(::priority)))
        }
        for ((role, indices) in singles.groupBy { roles[it] }) {
            // Keep document order inside a batch, including duplicate lines.
            val batches = indices.groupBy { rows[it].text }.values.sortedBy { group -> group.minOf(::priority) }
            for (group in batches.chunked(8)) {
                val batch = group.flatten().sorted()
                work.add(Work(emptyList(), batch, role, batch.minOf(::priority)))
            }
        }
        val permits = Semaphore(2)
        var failure: Throwable? = null
        var consecutiveFailures = 0
        suspend fun ask(role: ReadingRole, text: String) = permits.withPermit {
            coroutineContext.ensureActive()
            // Already queued per-line fallbacks share the outage limit.
            if (consecutiveFailures >= 2) return@withPermit Result.failure<String>(BlockFailure(requireNotNull(failure)))
            val result = try {
                request(role, text)
            } catch (e: java.io.IOException) {
                Result.failure(e)
            }
            coroutineContext.ensureActive()
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            if (error is Error) throw error
            if (result.getOrNull().isNullOrBlank()) {
                val cause = error ?: IllegalStateException("引擎返回了空译文")
                if (failure == null) failure = cause
                consecutiveFailures++
                Result.failure(BlockFailure(cause))
            } else {
                consecutiveFailures = 0
                result
            }
        }
        suspend fun run(item: Work) {
            val (block, pending, role) = item
            if (block.size == 1) {
                val i = block.single()
                val result = requireNotNull(mixed[i]).translate { ask(role, it) }
                coroutineContext.ensureActive()
                if (result != null) publish(i, result)
                return
            }
            if (block.isEmpty()) {
                ImmersivePage.translate(pending.map { rows[it] }, cache, { ask(role, it) },
                    keyAt = { keys[pending[it]] }) { i, value -> display(pending[i], value) }
                return
            }
            val result = ask(role, block.joinToString("\n") { rows[it].text }).getOrThrow()
            coroutineContext.ensureActive()
            val split = result.trim().lines().map(String::trim)
            if (split.size == block.size && split.none { it.isBlank() }) {
                block.forEachIndexed { j, i -> if (i in pending) publish(i, split[j]) }
            } else {
                // Never attach a merged paragraph to an arbitrary row.
                for (i in pending) {
                    coroutineContext.ensureActive()
                    val value = ask(roles[i], rows[i].text).getOrNull()?.trim() ?: continue
                    coroutineContext.ensureActive()
                    if (value.isNotBlank()) publish(i, value)
                }
            }
        }
        // Both reading sessions run on Main. Only engine calls leave that dispatcher.
        // Deliver cached rows above before starting either worker.
        val queue = work.sortedBy { it.priority }.iterator()
        coroutineScope {
            List(minOf(2, work.size)) {
                async {
                    // Stop scheduling new batches on a persistent outage. Keep good rows,
                    // including cached ones, and let a later refresh retry missing rows.
                    while (consecutiveFailures < 2 && queue.hasNext()) {
                        try {
                            run(queue.next())
                        } catch (_: BlockFailure) {
                            // Only an engine response may fail independently of the page.
                        }
                    }
                }
            }.awaitAll()
        }
        val gaps = if (failure != null || deferred.isNotEmpty()) missingRows.filter {
            pinned[it] == null && !cache.containsKey(keys[it])
        } else emptyList()
        incomplete = gaps.size
        if (cache is ReadingCache) cache.failedKeys = gaps.mapTo(mutableSetOf()) { keys[it] }
        if (!hasTranslation && !allowPanelRetry) failure?.let { throw it }
    }
}
