package org.moe.agent.core

import java.util.Locale

/**
 * Deterministic local parser for the commands the prototype understands.
 *
 * This is the single parser in the project. [org.moe.agent.LocalPlanner] is a
 * thin adapter over it that maps a [Proposal] onto the UI's older
 * `PlanResult` type; it no longer carries a prefix table of its own. Two tables
 * that are meant to agree will eventually disagree, and the finding fixed in
 * this file is exactly what that looks like in practice.
 *
 * Written against the review findings on the original `LocalPlanner`. The
 * differences are deliberate and each one is covered by a test:
 *
 *  1. Prefixes are matched case-insensitively, but the payload is always cut by
 *     index out of the ORIGINAL string. The old code matched on a lowercased
 *     copy and then cut from the original, so `Öffne HTTPS://x` matched the
 *     prefix, failed the scheme check and threw instead of being refused.
 *  2. No hard-coded cut index. `substring(11)` only works while every prefix
 *     character keeps its length through `lowercase()`, which is a property of
 *     ASCII, not of strings.
 *  3. No exceptions for ordinary input. A task this parser does not understand
 *     returns null so the caller can try a cloud planner; a task that is empty
 *     or oversized returns a refusable proposal. Bad user input is an expected
 *     case, not a precondition violation.
 *  4. Values are not validated here. Validation belongs to [PolicyGate], so
 *     there is exactly one place where "may this run" is decided.
 *
 * Returns null when the task is not one of the known patterns.
 */
object TaskParser {

    private const val MAX_TASK_CHARS = 2000

    /**
     * Command prefixes as WORD SEQUENCES, not as literal strings with a
     * trailing space.
     *
     * A literal prefix such as `"suche nach "` only matches when the user put
     * exactly one space between the two words and at least one character after
     * them. Everything else fell through to the shorter prefix `"suche "` and
     * became a search for the word `nach`:
     *
     *   `Suche nach`      -> search for "nach"
     *   `Suche nach<TAB>` -> search for "nach"
     *   `Suche   nach X`  -> search for "nach X"
     *   `Öffne Seite`     -> open the URL "Seite"
     *
     * Matching word by word removes the whole family at once: a run of any
     * whitespace separates words, the longest word sequence wins, and a
     * complete prefix with nothing after it is refused as an empty payload
     * instead of being re-read as a shorter command. There is no shorter-prefix
     * fallback left to fall into.
     */
    private val prefixes: List<Pair<List<String>, (String) -> AgentAction>> =
        listOf<Pair<List<String>, (String) -> AgentAction>>(
            listOf("öffne", "seite") to { v: String -> AgentAction.OpenUrl(v) },
            listOf("zeige", "karte") to { v: String -> AgentAction.ShowMap(v) },
            listOf("suche", "nach") to { v: String -> AgentAction.Search(v) },
            listOf("öffne") to { v: String -> AgentAction.OpenUrl(v) },
            listOf("oeffne") to { v: String -> AgentAction.OpenUrl(v) },
            listOf("suche") to { v: String -> AgentAction.Search(v) },
            listOf("karte") to { v: String -> AgentAction.ShowMap(v) }
        ).sortedByDescending { it.first.size }

    private val maxPrefixWords: Int = prefixes.maxOf { it.first.size }

    /**
     * @return a proposal when the task is understood or clearly invalid, null
     *   when a cloud planner should be asked instead.
     */
    fun parse(task: TaggedText): Proposal? {
        val input = task.asTrustedCommand()
        val trimmed = input.trim()

        if (trimmed.isEmpty()) {
            return refusal("empty-task", "Auftrag ist leer.")
        }
        if (trimmed.length > MAX_TASK_CHARS) {
            return refusal("task-too-long", "Auftrag überschreitet $MAX_TASK_CHARS Zeichen.")
        }
        if (trimmed.any { it.isISOControl() }) {
            return refusal("control-characters", "Auftrag enthält Steuerzeichen.")
        }

        // A bare URL is the most direct form.
        if (trimmed.startsWith("https://", ignoreCase = true)) {
            return proposal(AgentAction.OpenUrl(trimmed), "Direkte Adresse im Auftrag erkannt.")
        }

        val words = leadingWords(trimmed)
        for ((prefix, build) in prefixes) {
            if (!matches(words, prefix)) continue
            // Cut by index out of the original string, never out of a
            // lowercased copy and never by rejoining the words: rejoining would
            // collapse whitespace inside the payload the user typed.
            val payload = trimmed.substring(words[prefix.size - 1].endExclusive).trim()
            val name = prefix.joinToString(" ")
            if (payload.isEmpty()) {
                return refusal("empty-payload", "Auftrag '$name' ohne Inhalt.")
            }
            return proposal(build(payload), "Lokales Muster '$name' erkannt.")
        }
        return null
    }

    /** One leading word: its lowercased form for comparison, its end for cutting. */
    private class Word(val lowercase: String, val endExclusive: Int)

    /**
     * The first [maxPrefixWords] whitespace-separated words of [text], each with
     * the index just past it. Scanning stops there because no prefix is longer.
     */
    private fun leadingWords(text: String): List<Word> {
        val words = ArrayList<Word>(maxPrefixWords)
        var i = 0
        while (words.size < maxPrefixWords) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) break
            val start = i
            while (i < text.length && !text[i].isWhitespace()) i++
            words.add(Word(text.substring(start, i).lowercase(Locale.ROOT), i))
        }
        return words
    }

    private fun matches(words: List<Word>, prefix: List<String>): Boolean =
        words.size >= prefix.size && prefix.indices.all { words[it].lowercase == prefix[it] }

    private fun proposal(action: AgentAction, why: String) =
        Proposal(action, Origin.USER, why, null)

    private fun refusal(code: String, why: String) =
        Proposal(AgentAction.Unknown(code), Origin.USER, why, null)
}
