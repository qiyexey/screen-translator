package com.hunter.screentranslator.util

/** Belongs to one live selection, never persisted. Only commit results accepted for display. */
internal class GameMemory {
    private val turns = ArrayDeque<Pair<String, String>>()
    private val speakers = linkedMapOf<String, String>()
    private data class Answer(val context: List<Pair<String, String>>, val text: String)
    private val answers = LinkedHashMap<String, Answer>(32, .75f, true)

    fun cached(source: String, context: List<Pair<String, String>>): String? =
        answers[source]?.takeIf { it.context == context }?.text

    fun remember(source: String, context: List<Pair<String, String>>, output: String) {
        if (source.length !in 1..160 || output.isBlank() || output.length > 200) return
        answers[source] = Answer(context, output)
        if (answers.size > 32) answers.remove(answers.keys.first())
    }
    private var lastAt: Long? = null

    fun clear() {
        turns.clear()
        speakers.clear()
        answers.clear()
        lastAt = null
    }

    private fun expire(now: Long) {
        val last = lastAt ?: return
        if (now - last >= 60_000) clear()
    }

    fun history(source: String, now: Long): List<Pair<String, String>> {
        expire(now)
        return turns.filterNot { (previous, _) ->
            source == previous || source.startsWith(previous + "\n") || previous.startsWith(source + "\n")
        }
    }

    fun accept(source: String, output: String, now: Long, terms: List<Glossary.Entry>): String {
        expire(now)
        lastAt = now
        val from = speaker(source)
        val to = speaker(output)
        var result = output
        if (from != null && to != null) {
            val fixed = terms.firstOrNull { it.source == from.value }?.target
            val name = fixed ?: speakers[from.value] ?: to.value
            if (name != to.value) result = output.replaceRange(to.range, name)
            speakers[from.value] = name
            if (speakers.size > 32) speakers.remove(speakers.keys.first())
        }
        // One text box may grow by a line. Keep only its final version.
        if (turns.lastOrNull()?.first?.let { source == it || source.startsWith(it + "\n") } == true)
            turns.removeLast()
        if (source.length in 1..160 && result.length in 1..200) {
            turns.addLast(source to result)
            if (turns.size > 2) turns.removeFirst()
        } else turns.clear()
        return result
    }

    private fun speaker(text: String): MatchGroup? {
        val match = label.find(text) ?: return null
        val group = match.groups[1] ?: match.groups[2] ?: return null
        return group.takeIf { it.value == it.value.trim() && it.value.any(Char::isLetter) &&
            text.substring(match.range.last + 1).isNotBlank() }
    }

    companion object {
        // Only replace a labelled prefix. Never rewrite occurrences inside the dialogue body.
        private val label = Regex("""^(?:[【\[]([\p{L}·・' -]{1,16})[】\]]|([\p{L}·・'-]{1,12})[：:])""")
    }
}
