package org.moe.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyGateTest {

    private val now = 1_000_000L
    private fun ctx(
        pkg: String? = null,
        password: Boolean = false,
        at: Long = now
    ) = GateContext(nowMillis = at, currentPackage = pkg, targetIsPasswordField = password)

    private fun proposal(action: AgentAction, by: Origin = Origin.MODEL, basedOn: Observation? = null) =
        Proposal(action, by, "test", basedOn)

    private fun denyCode(decision: PolicyDecision): String =
        (decision as PolicyDecision.Deny).code

    // --- Acceptance: unknown actions are refused -----------------------------

    @Test
    fun unknownActionIsRefused() {
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.Unknown("exfiltrate_contacts")),
            PolicyConfig.milestone01(),
            ctx()
        )
        assertEquals("unknown-action", denyCode(decision))
    }

    @Test
    fun unknownActionIsRefusedEvenIfConfigListsIt() {
        // A config that tries to allow UNKNOWN must not get its way: hard
        // refusals are checked before the allowlist.
        val permissive = PolicyConfig(allowedActions = ActionKind.entries.toSet())
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.Unknown("anything")), permissive, ctx()
        )
        assertEquals("unknown-action", denyCode(decision))
    }

    // --- Acceptance: a proposal from page content never runs -----------------

    @Test
    fun proposalFromWorldContentIsRefused() {
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.OpenUrl("https://example.com"), by = Origin.WORLD),
            PolicyConfig.milestone01(),
            ctx()
        )
        assertEquals("untrusted-origin", denyCode(decision))
    }

    // --- Acceptance: stale observations ---------------------------------------

    @Test
    fun planBuiltOnStaleObservationIsRefused() {
        val old = Observation(
            runId = "r1", step = 0, kind = ObservationKind.SCREEN_TREE,
            text = TaggedText.fromWorld("Schaltfläche OK"),
            capturedAtMillis = now - 60_000L, sourceLabel = "test"
        )
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.Search("x"), basedOn = old),
            PolicyConfig.milestone01(),
            ctx()
        )
        assertEquals("stale-observation", denyCode(decision))
    }

    @Test
    fun freshObservationIsAccepted() {
        val fresh = Observation(
            runId = "r1", step = 0, kind = ObservationKind.SCREEN_TREE,
            text = TaggedText.fromWorld("Schaltfläche OK"),
            capturedAtMillis = now - 500L, sourceLabel = "test"
        )
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.Search("x"), basedOn = fresh),
            PolicyConfig.milestone01(),
            ctx()
        )
        assertTrue(decision is PolicyDecision.Allow)
    }

    @Test
    fun observationFromTheFutureCountsAsStale() {
        // Clock jumps backwards must not create an arbitrarily fresh observation.
        val future = Observation(
            runId = "r1", step = 0, kind = ObservationKind.SCREEN_TREE,
            text = TaggedText.fromWorld("x"),
            capturedAtMillis = now + 60_000L, sourceLabel = "test"
        )
        assertTrue(future.isStaleAt(now, 10_000L))
    }

    // --- URL hardening --------------------------------------------------------

    @Test
    fun uppercaseSchemeIsAcceptedAsHttps() {
        // The old planner matched the prefix and then failed the scheme check,
        // which threw instead of refusing. Scheme comparison is case-insensitive.
        assertTrue(PolicyGate.isAllowedUrl("HTTPS://example.com"))
    }

    @Test
    fun unsafeUrlsAreRefused() {
        val bad = listOf(
            "http://example.com",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://example.com@evil.example",
            "https://example.com:8080",
            "https:///path",
            "https://127.0.0.1/admin",
            "https://localhost/admin",
            "https://192.168.0.1/router",
            "https://10.0.0.5/",
            "https://172.16.3.4/",
            "https://169.254.169.254/latest/meta-data",
            "https://printer.local/",
            "",
            "   "
        )
        for (url in bad) assertFalse(url, PolicyGate.isAllowedUrl(url))
    }

    @Test
    fun everyIpv6NotationIsRefused() {
        // Enumerating private ranges let these through: compressed, expanded,
        // IPv4-mapped and unique-local forms all reached the phone or the LAN.
        val bad = listOf(
            "https://[::1]/",
            "https://[0:0:0:0:0:0:0:1]/",
            "https://[::ffff:127.0.0.1]/",
            "https://[fd00::1]/",
            "https://[fe80::1]/",
            "https://[2001:db8::1]/",
            "https://[::]/"
        )
        for (url in bad) assertFalse(url, PolicyGate.isAllowedUrl(url))
    }

    @Test
    fun everyIpv4LiteralIsRefusedNotJustPrivateRanges() {
        // A public literal is refused too: a user agent has no business being
        // pointed at a bare address, and a range list is one more thing to keep
        // correct forever.
        for (url in listOf("https://8.8.8.8/", "https://1.1.1.1/", "https://203.0.113.5/")) {
            assertFalse(url, PolicyGate.isAllowedUrl(url))
        }
    }

    @Test
    fun singleLabelHostsAreRefused() {
        // A name with no dot resolves inside the local network.
        for (url in listOf("https://router/", "https://intranet/start", "https://nas/")) {
            assertFalse(url, PolicyGate.isAllowedUrl(url))
        }
    }

    @Test
    fun aTrailingDnsRootDotDoesNotBypassHostChecks() {
        // "blocked.example." is the same name as "blocked.example", and
        // "localhost." gains a dot that would satisfy the single-label rule.
        assertFalse(PolicyGate.isAllowedUrl("https://blocked.example./", setOf("blocked.example")))
        assertFalse(PolicyGate.isAllowedUrl("https://router.local./"))
        assertFalse(PolicyGate.isAllowedUrl("https://localhost./"))
        assertFalse(PolicyGate.isAllowedUrl("https://localhost../"))
        assertFalse(PolicyGate.isAllowedUrl("https://127.0.0.1./"))
        assertFalse(PolicyGate.isAllowedUrl("https://./"))
    }

    @Test
    fun aTrailingDotOnAnOrdinaryDomainIsStillAccepted() {
        // Normalising must not turn a valid fully-qualified name into a refusal.
        assertTrue(PolicyGate.isAllowedUrl("https://example.com./"))
    }

    @Test
    fun ordinaryDomainsStillPass() {
        for (url in listOf(
            "https://example.com",
            "https://www.google.com/search?q=android",
            "https://sub.domain.example/pfad?a=1&b=2",
            "https://xn--mller-kva.example/"
        )) {
            assertTrue(url, PolicyGate.isAllowedUrl(url))
        }
    }

    @Test
    fun blockedHostIsRefused() {
        assertFalse(PolicyGate.isAllowedUrl("https://tracker.example", setOf("tracker.example")))
        assertTrue(PolicyGate.isAllowedUrl("https://ok.example", setOf("tracker.example")))
    }

    // --- Allowlist and writing actions ---------------------------------------

    @Test
    fun writingActionsAreNotAllowedInMilestone01() {
        for (action in listOf(
            AgentAction.ClickNode("n1", "OK"),
            AgentAction.InputText("n2", "hallo")
        )) {
            val decision = PolicyGate.evaluate(proposal(action), PolicyConfig.milestone01(), ctx("com.example.app"))
            assertEquals(action.kind.name, "not-allowlisted", denyCode(decision))
        }
    }

    @Test
    fun typingIntoPasswordFieldIsRefusedEvenWhenConfigured() {
        val permissive = PolicyConfig(
            allowedActions = setOf(ActionKind.INPUT_TEXT),
            packages = PackagePolicy(allowedPackages = setOf("com.example.app"))
        )
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.InputText("n1", "geheim")),
            permissive,
            ctx(pkg = "com.example.app", password = true)
        )
        assertEquals("password-field", denyCode(decision))
    }

    // --- Package scope --------------------------------------------------------

    @Test
    fun screenReadingNeedsAnAllowlistedPackage() {
        val config = PolicyConfig.milestone03(readablePackages = setOf("com.example.allowed"))
        assertTrue(
            PolicyGate.evaluate(
                proposal(AgentAction.ReadScreen("Status prüfen")), config, ctx("com.example.allowed")
            ) is PolicyDecision.Allow
        )
        assertEquals(
            "package-not-allowlisted",
            denyCode(PolicyGate.evaluate(
                proposal(AgentAction.ReadScreen("Status prüfen")), config, ctx("com.example.other")
            ))
        )
    }

    @Test
    fun blockedPackageWinsOverAllowlist() {
        // Defence in depth: a mistake in the allowlist must not expose a
        // credential store.
        val config = PolicyConfig.milestone03(readablePackages = setOf("com.x8bit.bitwarden"))
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.ReadScreen("lesen")), config, ctx("com.x8bit.bitwarden")
        )
        assertEquals("blocked-package", denyCode(decision))
    }

    @Test
    fun oemSecurityAppsAreBlockedByDefault() {
        for (pkg in listOf("com.miui.securitycenter", "com.samsung.android.lool", "com.android.settings")) {
            assertTrue(pkg, pkg in PackagePolicy.DEFAULT_BLOCKED)
        }
    }

    // --- Approval -------------------------------------------------------------

    @Test
    fun outwardActionsAlwaysNeedApproval() {
        for (action in listOf(
            AgentAction.Search("katzen"),
            AgentAction.OpenUrl("https://example.com"),
            AgentAction.ShowMap("Offenbach")
        )) {
            val decision = PolicyGate.evaluate(proposal(action), PolicyConfig.milestone01(), ctx())
            assertTrue(action.kind.name, (decision as PolicyDecision.Allow).requiresApproval)
        }
    }

    @Test
    fun answerDoesNotNeedApproval() {
        val decision = PolicyGate.evaluate(
            proposal(AgentAction.Answer("Das weiß ich nicht.")), PolicyConfig.milestone01(), ctx()
        )
        assertFalse((decision as PolicyDecision.Allow).requiresApproval)
    }

    @Test
    fun emptyAndOversizedValuesAreRefused() {
        assertEquals(
            "empty-value",
            denyCode(PolicyGate.evaluate(proposal(AgentAction.Search("  ")), PolicyConfig.milestone01(), ctx()))
        )
        assertEquals(
            "too-long",
            denyCode(PolicyGate.evaluate(
                proposal(AgentAction.Search("a".repeat(5000))), PolicyConfig.milestone01(), ctx()
            ))
        )
    }
}
