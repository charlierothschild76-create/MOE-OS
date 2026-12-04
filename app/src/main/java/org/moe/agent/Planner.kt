package org.moe.agent

import org.moe.agent.core.AgentAction
import org.moe.agent.core.PolicyGate
import org.moe.agent.core.Proposal
import org.moe.agent.core.TaggedText
import org.moe.agent.core.TaskParser

enum class Action { SEARCH, OPEN_URL, MAP, ANSWER }
data class Plan(val action: Action, val value: String)
sealed interface PlanResult {
    data class Allowed(val plan: Plan) : PlanResult
    data class Rejected(val reason: String) : PlanResult
}
interface Planner { fun plan(task: String): PlanResult }

/** Provider-neutral boundary. Cloud proposals are data, never executable code. */
data class ActionProposal(val type: String, val target: String)

object ActionPolicy {
    /**
     * Delegates to [PolicyGate.isAllowedUrl]. There is one URL check in the
     * project, in the core, and this is the adapter onto it.
     *
     * Before this delegation there were two, and they had drifted — the same
     * way the two prefix tables had. This file carried a label-based host rule;
     * the core carried a regex over octets. They disagreed on
     * `https://0177.0.0.1/`, `https://127.0.0.0001/`, `https://host.internal/`,
     * `https://nas.lan/` and `https://x.test/`, and on every one of them the
     * **core** was the lenient side. That is the wrong way round: this path
     * ends at a confirmation button in the prototype, the core path is what the
     * bounded multi-step loop asks. The stricter rule moved into the core and
     * this became a call.
     *
     * Still a lexical filter, not DNS or network isolation.
     */
    fun isHttps(value: String): Boolean = PolicyGate.isAllowedUrl(value)

    fun validate(plan: Plan): PlanResult {
        val value = plan.value.trim()
        if (value.isBlank() || value.length > 2000 || value.any { it.isISOControl() }) {
            return PlanResult.Rejected("Ungültiger oder zu langer Aktionsinhalt.")
        }
        if (plan.action == Action.OPEN_URL) {
            if (!isHttps(value)) return PlanResult.Rejected("Nur HTTPS-Adressen erlaubt.")
            return PlanResult.Allowed(plan.copy(value = "https:" + value.substringAfter(':')))
        }
        return PlanResult.Allowed(plan.copy(value = value))
    }

    /** Reject unknown actions; the local executor always requires its own confirmation. */
    fun validateProposal(proposal: ActionProposal): PlanResult {
        val action = Action.entries.firstOrNull { it.name == proposal.type }
            ?: return PlanResult.Rejected("Aktion nicht freigegeben.")
        return validate(Plan(action, proposal.target))
    }
}

/**
 * Adapter from the one parser in the project onto the UI's older [PlanResult]
 * type. It owns no prefix table: parsing is [org.moe.agent.core.TaskParser],
 * validation is [ActionPolicy]. Before this was an adapter there were two
 * prefix tables that were meant to agree, and they had already drifted — this
 * file refused a bare `Suche nach` while the core parser turned it into a
 * search for the word `nach`.
 *
 * The UI contract is unchanged: every task yields Allowed or Rejected, never
 * null. A task the local parser does not recognise is still rejected here
 * rather than sent anywhere; asking a cloud planner is a separate decision that
 * belongs to the caller, not to this adapter.
 */
object LocalPlanner : Planner {
    override fun plan(task: String): PlanResult {
        val proposal = TaskParser.parse(TaggedText.fromUser(task))
            ?: return PlanResult.Rejected("Dieser Auftrag wird vom lokalen Prototyp noch nicht unterstützt.")
        return toPlanResult(proposal)
    }

    /**
     * Mapped case by case with no `else`, so that adding an action to
     * [AgentAction] fails to compile here instead of silently reaching the UI
     * through a catch-all. The writing actions and the agent-loop actions have
     * no [Action] to map onto and are refused by name.
     */
    private fun toPlanResult(proposal: Proposal): PlanResult = when (val action = proposal.action) {
        is AgentAction.Search -> ActionPolicy.validate(Plan(Action.SEARCH, action.query))
        is AgentAction.OpenUrl -> ActionPolicy.validate(Plan(Action.OPEN_URL, action.url))
        is AgentAction.ShowMap -> ActionPolicy.validate(Plan(Action.MAP, action.place))
        is AgentAction.Answer -> ActionPolicy.validate(Plan(Action.ANSWER, action.text))
        // The parser refused the task; its rationale is the message for the user.
        is AgentAction.Unknown -> PlanResult.Rejected(proposal.rationale)
        // Not reachable from TaskParser today. Refused rather than mapped, so a
        // future parser change cannot hand the UI something it cannot execute.
        is AgentAction.ReadScreen,
        is AgentAction.ClickNode,
        is AgentAction.InputText,
        AgentAction.Finish -> PlanResult.Rejected("Aktion nicht freigegeben.")
    }
}
