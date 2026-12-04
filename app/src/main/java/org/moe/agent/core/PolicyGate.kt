package org.moe.agent.core

import java.net.URI

/** The gate's verdict on one proposal. */
sealed interface PolicyDecision {
    /**
     * The action may run. [requiresApproval] false is only ever returned for
     * actions that touch nothing outside this app; see
     * [PolicyGate.NEVER_AUTO_APPROVABLE].
     */
    data class Allow(val requiresApproval: Boolean, val note: String) : PolicyDecision

    /** The action must not run. [code] is stable and testable, [reason] is for people. */
    data class Deny(val code: String, val reason: String) : PolicyDecision
}

/**
 * Which packages the agent may observe.
 *
 * This is an allowlist first and a blocklist second, on purpose. A blocklist of
 * sensitive apps is unbounded: every banking app not on the list is readable,
 * and the list can never be complete. An allowlist is bounded by what the user
 * actually asked for. The blocklist stays as a second barrier, so that a
 * mistake in the allowlist does not immediately expose a password manager.
 */
data class PackagePolicy(
    val allowedPackages: Set<String> = emptySet(),
    val blockedPackages: Set<String> = DEFAULT_BLOCKED
) {
    companion object {
        /**
         * Packages that are refused even if they appear in the allowlist.
         * Credential stores, authenticators, the settings app and the installer:
         * anything that can grant rights or hand out secrets.
         *
         * Deliberately NOT an attempt to enumerate banking apps. That is what
         * [allowedPackages] is for.
         */
        val DEFAULT_BLOCKED: Set<String> = setOf(
            "com.android.settings",
            "com.android.keychain",
            "com.android.certinstaller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.vending",
            "com.google.android.gms",
            "com.google.android.apps.authenticator2",
            "com.azure.authenticator",
            "com.x8bit.bitwarden",
            "com.lastpass.lpandroid",
            // OEM security and device-management surfaces.
            "com.miui.securitycenter",
            "com.samsung.android.lool",
            "com.samsung.android.sm",
            "com.coloros.safecenter",
            "com.huawei.systemmanager"
        )
    }
}

/**
 * Configuration of what is currently permitted. Meant to be read from a file so
 * that narrowing the agent's scope does not need a rebuild.
 *
 * What this config can do: widen or narrow the set of allowed actions and
 * packages. What it cannot do: unlock anything in [PolicyGate.HARD_REFUSALS] or
 * make a writing action auto-approvable. Those checks run before the config is
 * consulted.
 */
data class PolicyConfig(
    val allowedActions: Set<ActionKind>,
    val packages: PackagePolicy = PackagePolicy(),
    val maxValueLength: Int = 4000,
    /** Hosts the agent must not open, in addition to the structural checks. */
    val blockedHosts: Set<String> = emptySet()
) {
    companion object {
        /**
         * Milestone 0.1: navigation and answering only, no writing actions and
         * no screen reading. Matches what the shipped prototype can do.
         */
        fun milestone01() = PolicyConfig(
            allowedActions = setOf(
                ActionKind.SEARCH, ActionKind.OPEN_URL, ActionKind.SHOW_MAP,
                ActionKind.ANSWER, ActionKind.FINISH
            )
        )

        /**
         * Milestone 0.3: adds read-only screen observation for an explicit list
         * of packages. Still no writing actions.
         */
        fun milestone03(readablePackages: Set<String>) = PolicyConfig(
            allowedActions = setOf(
                ActionKind.SEARCH, ActionKind.OPEN_URL, ActionKind.SHOW_MAP,
                ActionKind.ANSWER, ActionKind.READ_SCREEN, ActionKind.FINISH
            ),
            packages = PackagePolicy(allowedPackages = readablePackages)
        )
    }
}

/**
 * The local decision point. Pure Kotlin, no Android, no model, no network.
 *
 * The gate is the one component that must never ask a model anything. The
 * moment a decision in here consults a model, it stops being a gate and becomes
 * another proposal.
 */
object PolicyGate {

    /**
     * Refused regardless of configuration. These are the cases where a wrong
     * decision cannot be taken back by the user afterwards.
     */
    val HARD_REFUSALS: Set<ActionKind> = setOf(ActionKind.UNKNOWN)

    /**
     * Actions that always need a human to press a button, whatever the config
     * says. Everything that leaves the app or changes something outside it.
     */
    val NEVER_AUTO_APPROVABLE: Set<ActionKind> = setOf(
        ActionKind.OPEN_URL, ActionKind.SEARCH, ActionKind.SHOW_MAP,
        ActionKind.CLICK_NODE, ActionKind.INPUT_TEXT
    )

    /**
     * One label of a domain name: letters, digits and inner hyphens, nothing
     * else. Underscores and percent escapes are excluded by construction.
     */
    private val LABEL = Regex("""[a-z0-9](?:[a-z0-9-]*[a-z0-9])?""")

    /**
     * Suffixes that resolve inside the local network or are reserved for
     * non-public use: mDNS, the names home routers and corporate DNS hand out,
     * and the reserved names of RFC 2606 and RFC 6761.
     */
    private val LOCAL_SUFFIXES = listOf(
        ".local", ".localhost", ".internal", ".lan", ".home", ".home.arpa",
        ".test", ".invalid"
    )

    /**
     * Structural URL check. Stricter than a scheme comparison:
     *
     *  - the scheme is compared case-insensitively, so `HTTPS://x` is accepted
     *    as https rather than silently falling through to a refusal path,
     *  - user info is refused, which kills `https://real.example@evil.example`,
     *  - a non-default port is refused,
     *  - **every** IP literal is refused, v4 and v6, rather than a list of
     *    private ranges. Enumerating ranges missed `[0:0:0:0:0:0:0:1]`,
     *    `[::ffff:127.0.0.1]` and `[fd00::1]`, which all reached the phone or
     *    the local network. Refusing literals outright has no false negatives
     *    to maintain, and a user agent has no business being pointed at a bare
     *    address at this stage,
     *  - single-label hosts (`https://router/`, `https://localhost/`) are
     *    refused: a name with no dot resolves inside the local network,
     *  - local and reserved suffixes are refused; see [LOCAL_SUFFIXES].
     *
     * The numeric refusal is carried by the **shape of a name**, not by a
     * pattern over octets. A regex of `\d{1,3}` per octet looked equivalent and
     * was not: it has to know how wide an octet may be written, and a
     * zero-padded one is wider. `0177.0.0.1` and `127.0.0.0001` passed that
     * regex, and `java.net.URI` hands both back as a host. The rule used
     * instead is that the last label of a domain name begins with a letter. No
     * spelling of an IPv4 address does, in any base or padding, so one rule
     * covers every notation and there is no width left to get wrong.
     *
     * **This is a lexical check, not network isolation.** A perfectly ordinary
     * domain name can resolve to 127.0.0.1 or to a private address, and nothing
     * here would notice. Treating this function as a guarantee that the agent
     * cannot reach the local network would be wrong. Real isolation needs DNS
     * resolution and address classification at connect time, which belongs in
     * the Android networking layer, not in the core.
     */
    fun isAllowedUrl(value: String, blockedHosts: Set<String> = emptySet()): Boolean {
        val uri = try { URI(value) } catch (_: Exception) { return false }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https") return false
        if (uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false

        // A trailing DNS root dot makes two spellings of the same name compare
        // differently: "blocked.example." slipped past a blocklist entry for
        // "blocked.example", "router.local." past the .local rule, and
        // "localhost." past the single-label rule by gaining a dot. URI.host
        // keeps the dot, so it has to come off before any name comparison.
        val host = uri.host?.lowercase()?.trimEnd('.')
        if (host.isNullOrBlank()) return false

        // URI.getHost() returns an IPv6 literal wrapped in square brackets, in
        // whatever form it was written. Refusing the bracket form covers every
        // notation at once: compressed, expanded and IPv4-mapped.
        if (host.startsWith("[") || host.contains(':')) return false
        if (host.length > 253) return false

        val labels = host.split('.')
        // No dot means the name is resolved inside the local network.
        if (labels.size < 2) return false
        if (labels.any { it.length !in 1..63 || !LABEL.matches(it) }) return false
        // The one rule that refuses every numeric spelling; see the doc above.
        if (labels.last()[0] !in 'a'..'z') return false
        if (LOCAL_SUFFIXES.any { host.endsWith(it) }) return false

        // An entry covers the name and everything under it. An entry for
        // "tracker.example" that still allowed "www.tracker.example" would miss
        // the form most sites actually serve. The leading dot is what keeps
        // "evil.example" from also blocking "notevil.example".
        //
        // Entries are normalised exactly like the host, because the host was
        // normalised and they were not: written "Tracker.Example.",
        // ".tracker.example" or with a stray space, an entry matched nothing at
        // all. A blocklist line that silently covers nothing is worse than no
        // line, because it reads as protection. A blank entry is dropped rather
        // than matched, so a stray comma cannot block every host.
        if (blockedHosts.any { entry ->
                val e = entry.trim().lowercase().trim('.')
                e.isNotEmpty() && (host == e || host.endsWith(".$e"))
            }) return false
        return true
    }

    /**
     * Decide whether [proposal] may run.
     *
     * Order matters and is part of the contract: hard refusals, then origin,
     * then freshness, then the configured allowlist, then per-action checks.
     * Config is consulted last so that no configuration can unlock an earlier
     * refusal.
     */
    fun evaluate(
        proposal: Proposal,
        config: PolicyConfig,
        context: GateContext
    ): PolicyDecision {
        val action = proposal.action

        // 1. Hard refusals. Not configurable.
        if (action.kind in HARD_REFUSALS) {
            val name = (action as? AgentAction.Unknown)?.rawName ?: action.kind.name
            return PolicyDecision.Deny("unknown-action", "Unbekannte Aktion '$name' abgelehnt.")
        }

        // 2. A proposal may not originate from world content. A model may
        //    propose; a web page may not, however the text is worded.
        if (proposal.proposedBy == Origin.WORLD) {
            return PolicyDecision.Deny(
                "untrusted-origin",
                "Vorschlag stammt aus Seiteninhalt und wird nicht ausgeführt."
            )
        }

        // 3. Freshness. A plan built on a screen that has since changed would
        //    act on whatever moved into that position.
        val basis = proposal.basedOn
        if (basis != null && basis.isStaleAt(context.nowMillis, context.observationMaxAgeMillis)) {
            return PolicyDecision.Deny(
                "stale-observation",
                "Beobachtung ist veraltet, Plan wird verworfen."
            )
        }

        // 4. The configured allowlist.
        if (action.kind !in config.allowedActions) {
            return PolicyDecision.Deny(
                "not-allowlisted",
                "Aktion ${action.kind} ist in dieser Ausbaustufe nicht freigegeben."
            )
        }

        // 5. Package scope, for anything that touches another app's surface.
        if (action.kind in setOf(ActionKind.READ_SCREEN, ActionKind.CLICK_NODE, ActionKind.INPUT_TEXT)) {
            val pkg = context.currentPackage
                ?: return PolicyDecision.Deny("no-package", "Aktuelles Paket unbekannt.")
            if (pkg in config.packages.blockedPackages) {
                return PolicyDecision.Deny("blocked-package", "Paket $pkg ist gesperrt.")
            }
            if (pkg !in config.packages.allowedPackages) {
                return PolicyDecision.Deny("package-not-allowlisted", "Paket $pkg ist nicht freigegeben.")
            }
        }

        // 6. Per-action checks.
        val lengthProblem = tooLong(action, config.maxValueLength)
        if (lengthProblem != null) return lengthProblem

        when (action) {
            is AgentAction.OpenUrl ->
                if (!isAllowedUrl(action.url, config.blockedHosts)) {
                    return PolicyDecision.Deny("bad-url", "Nur direkte HTTPS-Adressen ohne Sonderfälle erlaubt.")
                }
            is AgentAction.InputText ->
                // No configuration unlocks typing into a password field.
                if (context.targetIsPasswordField) {
                    return PolicyDecision.Deny("password-field", "Eingabe in Passwortfelder ist ausgeschlossen.")
                }
            else -> Unit
        }

        val needsApproval = action.kind in NEVER_AUTO_APPROVABLE
        return PolicyDecision.Allow(
            requiresApproval = needsApproval,
            note = if (needsApproval) "Freigabe durch Nutzer erforderlich." else "Ohne Aussenwirkung."
        )
    }

    private fun tooLong(action: AgentAction, max: Int): PolicyDecision.Deny? {
        val value = when (action) {
            is AgentAction.Search -> action.query
            is AgentAction.OpenUrl -> action.url
            is AgentAction.ShowMap -> action.place
            is AgentAction.Answer -> action.text
            is AgentAction.InputText -> action.text
            is AgentAction.ReadScreen -> action.reason
            is AgentAction.ClickNode -> action.label
            is AgentAction.Unknown -> action.rawName
            AgentAction.Finish -> ""
        }
        if (action.kind != ActionKind.FINISH && value.isBlank()) {
            return PolicyDecision.Deny("empty-value", "Aktion ohne Inhalt abgelehnt.")
        }
        if (value.length > max) {
            return PolicyDecision.Deny("too-long", "Wert überschreitet $max Zeichen.")
        }
        return null
    }
}
