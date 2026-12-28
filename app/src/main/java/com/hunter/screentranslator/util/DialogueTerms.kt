package com.hunter.screentranslator.util

/** Only structurally aligned names and marked terms. Never align unmarked words by position. */
internal object DialogueTerms {
    private val label = Regex("""^(?:[【\[]([\p{L}·・' -]{1,16})[】\]]|([\p{L}·・'-]{1,12})[：:])""")
    private val marked = Regex("""【([^【】\n]{1,28})】|\[([^\[\]\n]{1,28})]|《([^《》\n]{1,28})》|〈([^〈〉\n]{1,28})〉""")
    private val term = Regex("""[\p{L}\p{M}\p{N}·・'’ -]{1,28}""")
    private val ignored = setOf("hp", "mp", "exp", "atk", "def", "spd", "lv", "level", "time", "score", "system", "warning",
        "error", "name", "tip", "tips", "quest", "item", "技能", "物品", "系统", "提示", "任务", "等级")

    fun speaker(text: String): MatchGroup? {
        val match = label.find(text) ?: return null
        val group = match.groups[1] ?: match.groups[2] ?: return null
        return group.takeIf { it.value == it.value.trim() && it.value.any(Char::isLetter) &&
            it.value.lowercase() !in ignored && text.substring(match.range.last + 1).isNotBlank() }
    }

    data class Pairing(val source: String, val translation: String, val range: IntRange, val character: Boolean)

    fun align(source: String, translated: String): List<Pairing> {
        if (source.length > 2000 || translated.length > 2000) return emptyList()
        val src = source.lines()
        val dst = translated.split('\n')
        if (src.size != dst.size) return emptyList()
        val pairs = mutableListOf<Pairing>()
        var offset = 0
        for (i in src.indices) {
            val a = speaker(src[i])
            val b = speaker(dst[i])
            fun add(x: MatchGroup, y: MatchGroup, character: Boolean) {
                if (x.value.length == 1 && x.value[0] in "ABXY" && src[i].startsWith("[")) return
                if (!term.matches(x.value) || !term.matches(y.value) ||
                    x.value.none(Char::isLetter) || y.value.none(Char::isLetter) ||
                    x.value.lowercase() in ignored || y.value.lowercase() in ignored) return
                pairs += Pairing(x.value, y.value, offset + y.range.first..offset + y.range.last, character)
            }
            if (a != null && b != null) add(a, b, true)
            fun terms(line: String, who: MatchGroup?) = marked.findAll(line)
                .mapNotNull { m -> (1..4).firstNotNullOfOrNull { m.groups[it] } }
                .filter { it.range != who?.range }.toList()
            val left = terms(src[i], a)
            val right = terms(dst[i], b)
            // With several marked names translation can reverse their order.
            if (left.size == 1 && right.size == 1) add(left.single(), right.single(), false)
            offset += dst[i].length + 1
        }
        return pairs
    }

    data class Suggestion(val entry: Glossary.Entry, val count: Int)
    fun suggestions(records: List<Pair<String, String>>, existing: List<Glossary.Entry>): List<Suggestion> {
        val taken = existing.mapTo(hashSetOf()) { it.source.lowercase() }
        val votes = linkedMapOf<String, MutableList<Glossary.Entry>>()
        for ((source, output) in records) {
            for (p in align(source, output).distinctBy { it.source.lowercase() to it.translation }) {
                val key = p.source.lowercase()
                if (key in taken || p.source.equals(p.translation, true)) continue
                votes.getOrPut(key) { mutableListOf() }.add(Glossary.Entry(p.source, p.translation))
            }
        }
        return votes.values.mapNotNull { entries ->
            val best = entries.groupBy { it.target }.values.maxBy { it.size }
            if (best.size * 2 <= entries.size) null else Suggestion(best.first(), best.size)
        }.sortedByDescending { it.count }.take(60)
    }
}
