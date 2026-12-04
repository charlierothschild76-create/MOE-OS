package org.moe.agent

import java.net.URI
import java.util.Locale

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
    fun isHttps(value: String): Boolean = try {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    } catch (_: Exception) { false }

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

object LocalPlanner : Planner {
    override fun plan(task: String): PlanResult {
        val t = task.trim()
        if (t.isEmpty() || t.length > 2000 || t.any { it.isISOControl() })
            return PlanResult.Rejected("Auftrag: 1–2000 Zeichen ohne Steuerzeichen.")
        val prefixes = listOf("öffne seite " to Action.OPEN_URL, "öffne " to Action.OPEN_URL,
            "suche nach " to Action.SEARCH, "suche " to Action.SEARCH, "karte " to Action.MAP)
        if (t.startsWith("https://", ignoreCase = true))
            return ActionPolicy.validate(Plan(Action.OPEN_URL, t))
        for ((prefix, action) in prefixes) {
            if (t.startsWith(prefix, ignoreCase = true))
                return ActionPolicy.validate(Plan(action, t.drop(prefix.length)))
        }
        return PlanResult.Rejected("Dieser Auftrag wird vom lokalen Prototyp noch nicht unterstützt.")
    }
}
