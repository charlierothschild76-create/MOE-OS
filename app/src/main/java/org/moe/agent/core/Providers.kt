package org.moe.agent.core

/**
 * What a provider is for. The distinction matters for security, not for tidiness.
 *
 * PLANNER    - proposes the next action. Its reply is [Origin.MODEL]: a
 *              proposal that still has to pass the gate and the user.
 * RESEARCHER - answers questions from the open web (Perplexity and the like).
 *              Its reply is [Origin.WORLD], because the substance of it was
 *              written by whoever owns the pages it read. A research answer is
 *              material, never a plan, and it goes through the same injection
 *              handling as page text.
 */
enum class ProviderRole { PLANNER, RESEARCHER }

data class ProviderDescriptor(
    val id: String,
    val displayName: String,
    val role: ProviderRole,
    val requiresNetwork: Boolean,
    /** True when user data leaves the device, so the run needs explicit opt-in. */
    val sendsUserDataOffDevice: Boolean
) {
    /**
     * The origin that replies from this provider carry. Derived from the role so
     * that a new provider cannot accidentally be wired up as more trusted than
     * its role allows.
     */
    val replyOrigin: Origin
        get() = when (role) {
            ProviderRole.PLANNER -> Origin.MODEL
            ProviderRole.RESEARCHER -> Origin.WORLD
        }
}

/** Raw reply from a provider, before parsing. */
sealed interface ProviderReply {
    data class Body(val text: String) : ProviderReply
    data class Unavailable(val reason: String) : ProviderReply
}

/**
 * A model that can be asked for the next action.
 *
 * Implementations live in the Android layer because they need the network. The
 * core only ever sees a string back, and only ever through [ActionParser].
 *
 * Contract for implementers, enforced by review not by the compiler:
 *  - the API key is sent in a request header, never in the URL or query string,
 *    so it cannot end up in proxy logs, crash reports or the journal,
 *  - the key is read from the keystore at call time and never written to a log,
 *  - the request carries only what [PromptBuilder] produced.
 */
interface PlannerProvider {
    val descriptor: ProviderDescriptor
    fun ask(prompt: String): ProviderReply
}

/**
 * Turns a provider reply into a [Proposal], or into something the gate refuses.
 *
 * The parser never throws on bad input and never falls back to "do something
 * reasonable". An unreadable reply becomes [AgentAction.Unknown], which
 * [PolicyGate] refuses with a stable code. That is the whole point: a confused
 * or manipulated model produces a refusal, not an action.
 */
object ActionParser {

    /** Vocabulary accepted in the `action` field. Everything else is unknown. */
    private val known: Map<String, (String) -> AgentAction> = mapOf(
        "search" to { v -> AgentAction.Search(v) },
        "open_url" to { v -> AgentAction.OpenUrl(v) },
        "show_map" to { v -> AgentAction.ShowMap(v) },
        "answer" to { v -> AgentAction.Answer(v) },
        "read_screen" to { v -> AgentAction.ReadScreen(v) },
        "finish" to { _ -> AgentAction.Finish },
        "click_node" to { v -> AgentAction.ClickNode(v, v) },
        "input_text" to { v -> AgentAction.InputText(v, v) }
    )

    fun parse(
        reply: ProviderReply,
        descriptor: ProviderDescriptor,
        basedOn: Observation? = null
    ): Proposal {
        if (descriptor.role != ProviderRole.PLANNER) {
            return Proposal(
                action = AgentAction.Unknown("non-planner-reply"),
                proposedBy = descriptor.replyOrigin,
                rationale = "Antwort von ${descriptor.displayName} ist Material, kein Plan.",
                basedOn = basedOn
            )
        }
        val text = when (reply) {
            is ProviderReply.Unavailable ->
                return Proposal(
                    AgentAction.Unknown("provider-unavailable"),
                    descriptor.replyOrigin,
                    "Provider nicht verfügbar: ${reply.reason}",
                    basedOn
                )
            is ProviderReply.Body -> reply.text
        }

        val fields = when (val parsed = MiniJson.parseFlatObject(text)) {
            is MiniJson.JsonResult.Invalid ->
                return Proposal(
                    AgentAction.Unknown("unparsable"),
                    descriptor.replyOrigin,
                    "Antwort nicht lesbar: ${parsed.reason}",
                    basedOn
                )
            is MiniJson.JsonResult.Ok -> parsed.fields
        }

        val name = fields["action"]?.trim()?.lowercase()
            ?: return Proposal(
                AgentAction.Unknown("no-action-field"),
                descriptor.replyOrigin,
                "Antwort ohne Aktionsfeld.",
                basedOn
            )
        val value = fields["value"] ?: ""
        // The model's own rationale is shown to the user and journalled. It is
        // never fed back into a prompt as an instruction.
        val rationale = fields["rationale"]?.take(500) ?: "(keine Begründung)"

        val build = known[name]
            ?: return Proposal(
                AgentAction.Unknown(name.take(60)),
                descriptor.replyOrigin,
                "Unbekannte Aktion im Vokabular.",
                basedOn
            )

        return Proposal(build(value), descriptor.replyOrigin, rationale, basedOn)
    }
}

/**
 * Asks providers in order and falls back to the local planner.
 *
 * Order is a policy decision, not a performance one: the local planner is tried
 * FIRST for tasks it understands. A deterministic parser that handles the task
 * costs nothing, leaks nothing and cannot be talked out of its answer. Cloud
 * providers are for what it cannot do.
 */
class PlannerChain(
    private val local: (TaggedText) -> Proposal?,
    private val cloud: List<PlannerProvider> = emptyList(),
    private val cloudConsent: Boolean = false
) {
    /**
     * @return the first usable proposal, or a refusable Unknown proposal if no
     *   provider produced one. Never null, never a guess.
     */
    fun propose(task: TaggedText, prompt: String, basedOn: Observation? = null): Proposal {
        local(task)?.let { return it }

        if (!cloudConsent) {
            return Proposal(
                AgentAction.Unknown("no-cloud-consent"),
                Origin.MODEL,
                "Auftrag lokal nicht verstanden und Cloud-Nutzung nicht freigegeben.",
                basedOn
            )
        }
        for (provider in cloud) {
            if (provider.descriptor.role != ProviderRole.PLANNER) continue
            val proposal = ActionParser.parse(provider.ask(prompt), provider.descriptor, basedOn)
            if (proposal.action.kind != ActionKind.UNKNOWN) return proposal
        }
        return Proposal(
            AgentAction.Unknown("no-usable-proposal"),
            Origin.MODEL,
            "Kein Provider lieferte einen verwertbaren Vorschlag.",
            basedOn
        )
    }
}

/**
 * A research provider's answer, turned into an observation.
 *
 * Research output is web content with a model paraphrasing it, so it carries
 * [Origin.WORLD] and goes through the injection scanner like any page text.
 * This is the function to use for Perplexity-style providers; passing their
 * output to [ActionParser] as a plan is a bug, and [ActionParser] refuses it.
 */
object ResearchIntake {
    fun toObservation(
        reply: ProviderReply,
        descriptor: ProviderDescriptor,
        runId: String,
        step: Int,
        nowMillis: Long
    ): Pair<Observation, InjectionReport>? {
        val body = (reply as? ProviderReply.Body)?.text ?: return null
        val tagged = TaggedText(descriptor.replyOrigin, body)
        val observation = Observation(
            runId = runId,
            step = step,
            kind = ObservationKind.PAGE_TEXT,
            text = tagged,
            capturedAtMillis = nowMillis,
            sourceLabel = descriptor.displayName
        )
        return observation to InjectionScanner.scan(tagged)
    }
}
