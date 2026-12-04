package org.moe.agent.core

/**
 * Where a piece of content came from. This is the single most important type in
 * the agent core: it decides what the content is allowed to do.
 *
 * USER  - typed or spoken by the person using this app. May express intent.
 * MODEL - proposed by a language model. A proposal, never a command. Must pass
 *         the policy gate and an explicit user approval before it does anything.
 * WORLD - read from a web page, an app surface or a file. Data only. Content
 *         with this origin may NEVER express intent, however it is phrased.
 *         See [org.moe.agent.core.InjectionScanner].
 */
enum class Origin { USER, MODEL, WORLD }

/** What kind of surface an observation was taken from. */
enum class ObservationKind { USER_INPUT, PAGE_TEXT, PAGE_TITLE, SCREEN_TREE, ERROR, SYSTEM }

/**
 * Text whose origin is tracked. The agent core never accepts a bare [String]
 * from the outside world; it accepts this, so that the compiler forces every
 * call site to state where the text came from.
 *
 * [value] is deliberately not exposed as a plain property on a trusted path:
 * use [asDataForPrompt] when the text goes into a model prompt and
 * [asTrustedCommand] only when the origin really is the user.
 */
class TaggedText(val origin: Origin, private val raw: String) {

    val length: Int get() = raw.length

    /** The text as inert data, safe to show or to embed in a prompt data block. */
    fun asDataForPrompt(): String = raw

    /**
     * The text as something that may express intent. Only USER content qualifies.
     * Any other origin throws, which turns a design mistake into a failing test
     * rather than a silent privilege escalation.
     */
    fun asTrustedCommand(): String {
        check(origin == Origin.USER) {
            "Content of origin $origin may not be treated as a command."
        }
        return raw
    }

    override fun toString(): String = "TaggedText(origin=$origin, length=${raw.length})"

    override fun equals(other: Any?): Boolean =
        other is TaggedText && other.origin == origin && other.raw == raw

    override fun hashCode(): Int = 31 * origin.hashCode() + raw.hashCode()

    companion object {
        fun fromUser(text: String) = TaggedText(Origin.USER, text)
        fun fromModel(text: String) = TaggedText(Origin.MODEL, text)
        fun fromWorld(text: String) = TaggedText(Origin.WORLD, text)
    }
}

/**
 * One thing the agent saw at one point in time.
 *
 * [capturedAtMillis] exists so that a plan can be rejected when it was built on
 * a screen that has since changed. An agent acting on a stale observation taps
 * whatever moved into that position in the meantime.
 */
data class Observation(
    val runId: String,
    val step: Int,
    val kind: ObservationKind,
    val text: TaggedText,
    val capturedAtMillis: Long,
    val sourceLabel: String
) {
    val origin: Origin get() = text.origin

    fun isStaleAt(nowMillis: Long, maxAgeMillis: Long): Boolean =
        nowMillis < capturedAtMillis || nowMillis - capturedAtMillis > maxAgeMillis
}

/** Coarse category of an action, used by the policy gate and the allowlist. */
enum class ActionKind {
    // Read-only and navigation actions. Allowed from milestone 0.1 on.
    SEARCH, OPEN_URL, SHOW_MAP, ANSWER, READ_SCREEN, FINISH,

    // Writing actions. They are part of the vocabulary so that the gate can
    // refuse them by name and so that the step from 0.1 to 0.2 is a reviewed
    // config change rather than a new action type nobody has reasoned about.
    // Not in the milestone 0.1 allowlist.
    CLICK_NODE, INPUT_TEXT,

    /** Anything the core does not know. Always refused. */
    UNKNOWN
}

/**
 * A single thing the agent may propose to do.
 *
 * A sealed hierarchy rather than an enum plus a free string: the payload of each
 * action has its own type, so the policy gate cannot be handed a URL where a
 * search term was expected. [ActionKind.UNKNOWN] has a case of its own so that
 * an unparsable model response becomes a value the gate refuses, not a crash.
 */
sealed interface AgentAction {
    val kind: ActionKind

    data class Search(val query: String) : AgentAction {
        override val kind get() = ActionKind.SEARCH
    }

    data class OpenUrl(val url: String) : AgentAction {
        override val kind get() = ActionKind.OPEN_URL
    }

    data class ShowMap(val place: String) : AgentAction {
        override val kind get() = ActionKind.SHOW_MAP
    }

    /** Answer the user in text. Never touches the network or another app. */
    data class Answer(val text: String) : AgentAction {
        override val kind get() = ActionKind.ANSWER
    }

    /** Read the current surface into an observation. Read-only by construction. */
    data class ReadScreen(val reason: String) : AgentAction {
        override val kind get() = ActionKind.READ_SCREEN
    }

    /** The agent considers the task done. */
    data object Finish : AgentAction {
        override val kind get() = ActionKind.FINISH
    }

    /**
     * Tap a node on the current surface. Writing action, refused in 0.1.
     * [label] is the visible text of the node, kept for the approval dialog and
     * the journal so a person can tell what was tapped after the fact.
     */
    data class ClickNode(val nodeId: String, val label: String) : AgentAction {
        override val kind get() = ActionKind.CLICK_NODE
    }

    /** Type into a field on the current surface. Writing action, refused in 0.1. */
    data class InputText(val nodeId: String, val text: String) : AgentAction {
        override val kind get() = ActionKind.INPUT_TEXT
    }

    /** A proposal the core could not map onto a known action. */
    data class Unknown(val rawName: String) : AgentAction {
        override val kind get() = ActionKind.UNKNOWN
    }
}

/**
 * Everything the policy gate needs to know about the situation an action would
 * run in. Supplied by the Android layer, never by a model.
 */
data class GateContext(
    val nowMillis: Long,
    val currentPackage: String? = null,
    /** True when the node an INPUT_TEXT would target reports isPassword. */
    val targetIsPasswordField: Boolean = false,
    /** How old an observation may be before a plan built on it is refused. */
    val observationMaxAgeMillis: Long = 10_000L
)

/**
 * A proposed action together with where the proposal came from and why.
 * [rationale] is shown to the user in the approval dialog and written to the
 * journal; it is never fed back to a model as an instruction.
 */
data class Proposal(
    val action: AgentAction,
    val proposedBy: Origin,
    val rationale: String,
    val basedOn: Observation?
)

/** What happened when an approved action ran. */
sealed interface Outcome {
    data class Success(val observation: Observation?) : Outcome
    /** Failed, but trying again may work (network blip, page not loaded yet). */
    data class Retryable(val reason: String) : Outcome
    /** Failed for good. Retrying would fail the same way. */
    data class Permanent(val reason: String) : Outcome
}

/** How a run ended. */
sealed interface RunResult {
    data class Completed(val steps: Int, val answer: String?) : RunResult
    data class StoppedByUser(val steps: Int) : RunResult
    data class BudgetExhausted(val steps: Int, val what: String) : RunResult
    data class Aborted(val steps: Int, val reason: String) : RunResult
}
