package org.moe.agent

import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    @Test fun germanSearch() {
        assertEquals(Plan(Action.SEARCH, "Android"), LocalPlanner.plan("Suche nach Android"))
    }
    @Test fun maps() {
        assertEquals(Plan(Action.MAP, "Offenbach"), LocalPlanner.plan("Karte Offenbach"))
    }
    @Test fun validUrl() {
        assertEquals(Action.OPEN_URL, LocalPlanner.plan("Öffne https://example.com").action)
        assertTrue(ActionPolicy.isHttps("https://example.com/path?q=1"))
    }
    @Test fun rejectUnsafeUrls() {
        for (url in listOf("http://example.com", "javascript:alert(1)", "file:///etc/passwd",
            "https://example.com@evil.example", "https://example.com:8080", "https:///path")) {
            assertFalse(url, ActionPolicy.isHttps(url))
        }
    }
    @Test(expected = IllegalArgumentException::class) fun rejectBlank() {
        LocalPlanner.plan(" ")
    }
    @Test(expected = IllegalArgumentException::class) fun rejectLargeTask() {
        LocalPlanner.plan("a".repeat(2001))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectUntrustedPlan() {
        ActionPolicy.validate(Plan(Action.OPEN_URL, "file:///tmp/test"))
    }
    @Test fun unknownDoesNotExecute() {
        assertEquals(Action.ANSWER, LocalPlanner.plan("Sende eine Nachricht").action)
    }
}
