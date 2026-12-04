package org.moe.agent

import java.net.URI
import java.util.Locale

enum class Action { SEARCH, OPEN_URL, MAP, ANSWER }
data class Plan(val action: Action, val value: String)
interface Planner { fun plan(task: String): Plan }

object ActionPolicy {
    fun isHttps(value: String): Boolean = try {
        val uri = URI(value)
        uri.scheme == "https" && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    } catch (_: Exception) { false }

    fun validate(plan: Plan): Plan {
        require(plan.value.isNotBlank() && plan.value.length <= 4000) { "Ungültige Aktion." }
        if (plan.action == Action.OPEN_URL) require(isHttps(plan.value)) { "Nur HTTPS-Adressen erlaubt." }
        return plan
    }
}

object LocalPlanner : Planner {
    override fun plan(task: String): Plan {
        val t = task.trim()
        require(t.isNotEmpty() && t.length <= 2000) { "Auftrag: 1–2000 Zeichen." }
        val l = t.lowercase(Locale.ROOT)
        return ActionPolicy.validate(when {
            l.startsWith("https://") -> Plan(Action.OPEN_URL, t)
            l.startsWith("öffne https://") -> Plan(Action.OPEN_URL, t.substringAfter(' '))
            l.startsWith("karte ") -> Plan(Action.MAP, t.substringAfter(' '))
            l.startsWith("suche nach ") -> Plan(Action.SEARCH, t.substring(11))
            l.startsWith("suche ") -> Plan(Action.SEARCH, t.substring(6))
            else -> Plan(Action.ANSWER, "Dieser Auftrag wird vom lokalen Prototyp noch nicht unterstützt.")
        })
    }
}
