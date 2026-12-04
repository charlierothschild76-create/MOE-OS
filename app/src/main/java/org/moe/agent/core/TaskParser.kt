package org.moe.agent.core

/**
 * Deterministic local parser for the commands the prototype understands.
 *
 * Successor to [org.moe.agent.LocalPlanner], written against the review findings
 * on that file. The differences are deliberate and each one is covered by a test:
 *
 *  1. Prefixes are matched case-insensitively on the ORIGINAL string, and the
 *     payload is cut by the matched prefix's own length. The old code matched on
 *     a lowercased copy and then cut from the original, so `Öffne HTTPS://x`
 *     matched the prefix, failed the scheme check and threw instead of being
 *     refused.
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
     * Prefix to action. Sorted by length at construction time rather than kept
     * in a hand-ordered list, so that adding `suche bilder ` later cannot be
     * shadowed by `suche ` without anyone noticing.
     */
    private val prefixes: List<Pair<String, (String) -> AgentAction>> =
        listOf<Pair<String, (String) -> AgentAction>>(
            "öffne seite " to { v: String -> AgentAction.OpenUrl(v) },
            "öffne " to { v: String -> AgentAction.OpenUrl(v) },
            "oeffne " to { v: String -> AgentAction.OpenUrl(v) },
            "suche nach " to { v: String -> AgentAction.Search(v) },
            "suche " to { v: String -> AgentAction.Search(v) },
            "zeige karte " to { v: String -> AgentAction.ShowMap(v) },
            "karte " to { v: String -> AgentAction.ShowMap(v) }
        ).sortedByDescending { it.first.length }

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

        // Matching runs on a left-trimmed string, NOT a fully trimmed one. With
        // both ends trimmed, "Suche nach   " loses its trailing space, no longer
        // matches the prefix "suche nach ", falls through to "suche " and turns
        // into a search for the word "nach". Keeping the right side intact lets
        // the longest prefix match and the empty payload be refused.
        val candidate = input.trimStart()

        // A bare URL is the most direct form.
        if (candidate.startsWith("https://", ignoreCase = true)) {
            return proposal(AgentAction.OpenUrl(trimmed), "Direkte Adresse im Auftrag erkannt.")
        }

        for ((prefix, build) in prefixes) {
            if (candidate.startsWith(prefix, ignoreCase = true)) {
                // Cut by the matched prefix's own length on the original string.
                val payload = candidate.substring(prefix.length).trim()
                if (payload.isEmpty()) {
                    return refusal("empty-payload", "Auftrag '${prefix.trim()}' ohne Inhalt.")
                }
                return proposal(build(payload), "Lokales Muster '${prefix.trim()}' erkannt.")
            }
        }
        return null
    }

    private fun proposal(action: AgentAction, why: String) =
        Proposal(action, Origin.USER, why, null)

    private fun refusal(code: String, why: String) =
        Proposal(AgentAction.Unknown(code), Origin.USER, why, null)
}
