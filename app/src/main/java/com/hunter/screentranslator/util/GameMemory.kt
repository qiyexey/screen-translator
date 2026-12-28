package com.hunter.screentranslator.util

/** Belongs to one live selection, never persisted. Only commit results accepted for display. */
internal class GameMemory {
    private val turns = ArrayDeque<Pair<String, String>>()
    private val speakers = linkedMapOf<String, String>()
    private data class Example(val at: Long, val turn: Pair<String, String>)
    private val examples = linkedMapOf<String, Example>()
    private val marked = linkedMapOf<String, String>()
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
        examples.clear()
        marked.clear()
        answers.clear()
        lastAt = null
    }

    private fun expire(now: Long) {
        val last = lastAt ?: return
        if (now - last >= 60_000) clear()
    }

    fun history(source: String, now: Long): List<Pair<String, String>> {
        expire(now)
        fun repeats(previous: String) = source == previous || source.startsWith(previous + "\n") ||
            previous.startsWith(source + "\n")
        val recent = turns.filterNot { repeats(it.first) }
        val name = DialogueTerms.speaker(source)?.value ?: return recent
        val example = examples[name]?.takeIf { now - it.at < 60_000 && !repeats(it.turn.first) }
            ?.turn ?: return recent
        if (example in recent) return recent
        return listOf(example) + recent.takeLast(1)
    }

    fun accept(source: String, output: String, now: Long, terms: List<Glossary.Entry>): String {
        expire(now)
        lastAt = now
        val from = DialogueTerms.speaker(source)
        val pairs = DialogueTerms.align(source, output)
        var result = output
        for (p in pairs.asReversed()) {
            val known = if (p.character) speakers else marked
            val fixed = terms.firstOrNull { it.source.equals(p.source, ignoreCase = true) }?.target
            val name = fixed ?: known[p.source] ?: p.translation
            if (name != p.translation) result = result.replaceRange(p.range, name)
            known[p.source] = name
            if (known.size > 32) known.remove(known.keys.first())
        }
        // One text box may grow by a line. Keep only its final version.
        if (turns.lastOrNull()?.first?.let { source == it || source.startsWith(it + "\n") } == true)
            turns.removeLast()
        if (source.length in 1..160 && result.length in 1..200) {
            if (from != null && pairs.firstOrNull()?.character == true && pairs.first().source == from.value) {
                examples.remove(from.value)
                examples[from.value] = Example(now, source to result)
                if (examples.size > 16) examples.remove(examples.keys.first())
            }
            turns.addLast(source to result)
            if (turns.size > 2) turns.removeFirst()
        } else turns.clear()
        return result
    }

}
