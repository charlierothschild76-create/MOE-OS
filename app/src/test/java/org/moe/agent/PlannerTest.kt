package org.moe.agent

import org.junit.Assert.*
import org.junit.Test
import org.moe.agent.core.AgentAction
import org.moe.agent.core.TaggedText
import org.moe.agent.core.TaskParser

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
    @Test fun rejectEmptyCommandPrefixes() {
        for (command in listOf("Suche nach", "Suche nach   ", "Suche ", "Karte  ", "Öffne Seite", "Öffne Seite  "))
            assertTrue(command, LocalPlanner.plan(command) is PlanResult.Rejected)
    }
    @Test fun rejectLiteralAndLocalHosts() {
        for (url in listOf("https://127.0.0.1/admin", "https://192.168.0.1/", "https://localhost/x",
            "https://10.0.0.5/", "https://172.16.3.4/", "https://169.254.169.254/",
            "https://drucker.local/", "https://localhost./", "https://[::1]/",
            "https://[0:0:0:0:0:0:0:1]/", "https://[::ffff:127.0.0.1]/", "https://[fd00::1]/",
            "https://2130706433/", "https://127.1/", "https://0x7f.0.0.0x1/",
            "https://intranet/", "https://router.home.arpa/")) {
            assertFalse(url, ActionPolicy.isHttps(url))
            assertTrue(ActionPolicy.validate(Plan(Action.OPEN_URL, url)) is PlanResult.Rejected)
        }
    }
    @Test fun allowPublicNamedHosts() {
        for (url in listOf("https://example.com", "HTTPS://example.com", "https://www.google.com/search?q=1",
            "https://sub.domain.example/pfad")) assertTrue(url, ActionPolicy.isHttps(url))
    }
    @Test fun rejectLowercaseActionTypeByContract() {
        assertTrue(ActionPolicy.validateProposal(ActionProposal("search", "Android")) is PlanResult.Rejected)
    }
    @Test fun rejectControlCharacters() {
        assertTrue(ActionPolicy.validate(Plan(Action.SEARCH, "a\u0000b")) is PlanResult.Rejected)
    }

    // --- Parser consolidation: LocalPlanner is an adapter over core.TaskParser
    //     and owns no prefix table. These tests pin the adapter contract and the
    //     property that made the consolidation worth doing: there is no second
    //     prefix table left that can drift away from the first one.

    @Test fun localPlannerAgreesWithTheCoreParser() {
        val tasks = listOf(
            "Suche nach Android", "Suche   nach   Android", "Suche nach", "Suche nach   ",
            "Suche", "Karte Offenbach", "Karte", "Zeige Karte Offenbach", "Zeige Karte",
            "Öffne Seite", "Öffne https://example.com", "Oeffne https://example.com",
            "https://example.com", "Sende eine Nachricht", "Suchergebnisse anzeigen",
            " ", "a".repeat(2001), "Suche nach a\u0000b"
        )
        for (task in tasks) {
            val fromCore = TaskParser.parse(TaggedText.fromUser(task))
            val fromPlanner = LocalPlanner.plan(task)
            if (fromCore == null || fromCore.action is AgentAction.Unknown) {
                assertTrue(task, fromPlanner is PlanResult.Rejected)
            } else {
                // Understood by the core parser: the adapter either allows it or
                // ActionPolicy refuses the value. It never changes the action.
                val expected = when (val a = fromCore.action) {
                    is AgentAction.Search -> Action.SEARCH
                    is AgentAction.OpenUrl -> Action.OPEN_URL
                    is AgentAction.ShowMap -> Action.MAP
                    else -> fail("unexpected action for '" + task + "': " + a)
                }
                if (fromPlanner is PlanResult.Allowed) assertEquals(task, expected, fromPlanner.plan.action)
            }
        }
    }

    @Test fun exactPrefixDoesNotBecomeAShorterCommand() {
        // Before consolidation core.TaskParser read "Suche nach" as a search for
        // "nach" while this file refused it. Both paths now refuse it.
        for (command in listOf("Suche nach", "Suche nach\t", "Öffne Seite", "Zeige Karte", "Oeffne"))
            assertTrue(command, LocalPlanner.plan(command) is PlanResult.Rejected)
    }

    @Test fun whitespaceRunsBetweenPrefixWordsAreTolerated() {
        assertEquals(allowed(Action.SEARCH, "Android"), LocalPlanner.plan("Suche   nach  Android"))
        assertEquals(allowed(Action.MAP, "Offenbach"), LocalPlanner.plan("Zeige  Karte  Offenbach"))
    }

    @Test fun unsupportedCoreActionsAreNotExecutable() {
        // The adapter has no catch-all: an action with no Action to map onto is
        // refused by name rather than reaching the UI.
        for (type in listOf("READ_SCREEN", "FINISH", "CLICK_NODE", "INPUT_TEXT"))
            assertTrue(type, ActionPolicy.validateProposal(ActionProposal(type, "x")) is PlanResult.Rejected)
    }
}
