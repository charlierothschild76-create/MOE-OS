package org.moe.agent

import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    private fun allowed(action: Action, value: String) = PlanResult.Allowed(Plan(action, value))

    @Test fun germanSearch() {
        assertEquals(allowed(Action.SEARCH, "Android"), LocalPlanner.plan("Suche nach Android"))
    }
    @Test fun maps() {
        assertEquals(allowed(Action.MAP, "Offenbach"), LocalPlanner.plan("Karte Offenbach"))
    }
    @Test fun validUrlsAndPrefixes() {
        for (command in listOf("Öffne https://example.com", "ÖFFNE SEITE HTTPS://example.com",
            "https://example.com", "HTTPS://example.com")) {
            assertEquals(allowed(Action.OPEN_URL, "https://example.com"), LocalPlanner.plan(command))
        }
    }
    @Test fun rejectUnsafeUrls() {
        for (url in listOf("http://example.com", "javascript:alert(1)", "file:///etc/passwd",
            "https://example.com@evil.example", "https://example.com:8080", "https:///path")) {
            assertFalse(url, ActionPolicy.isHttps(url))
            assertTrue(ActionPolicy.validate(Plan(Action.OPEN_URL, url)) is PlanResult.Rejected)
        }
    }
    @Test fun rejectBlank() {
        assertTrue(LocalPlanner.plan(" ") is PlanResult.Rejected)
        assertTrue(ActionPolicy.validate(Plan(Action.MAP, " ")) is PlanResult.Rejected)
    }
    @Test fun rejectLargeTask() {
        assertTrue(LocalPlanner.plan("a".repeat(2001)) is PlanResult.Rejected)
        assertTrue(ActionPolicy.validate(Plan(Action.SEARCH, "a".repeat(2001))) is PlanResult.Rejected)
    }
    @Test fun rejectUnknownProviderAction() {
        for (type in listOf("CLICK_NODE", "INPUT_TEXT", "SEND", "UNKNOWN")) {
            assertTrue(ActionPolicy.validateProposal(ActionProposal(type, "target")) is PlanResult.Rejected)
        }
    }
    @Test fun validateAllowedProviderProposal() {
        assertEquals(allowed(Action.SEARCH, "Android"), ActionPolicy.validateProposal(ActionProposal("SEARCH", " Android ")))
        assertTrue(ActionPolicy.validateProposal(ActionProposal("OPEN_URL", "file:///tmp/test")) is PlanResult.Rejected)
    }
    @Test fun unknownDoesNotExecute() {
        assertTrue(LocalPlanner.plan("Sende eine Nachricht") is PlanResult.Rejected)
    }
    @Test fun rejectControlCharacters() {
        assertTrue(ActionPolicy.validate(Plan(Action.SEARCH, "a\u0000b")) is PlanResult.Rejected)
    }
}
