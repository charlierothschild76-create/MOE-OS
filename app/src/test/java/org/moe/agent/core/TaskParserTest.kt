package org.moe.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the findings reported against org.moe.agent.LocalPlanner.
 * Each test names the finding it covers.
 */
class TaskParserTest {

    private fun parse(task: String) = TaskParser.parse(TaggedText.fromUser(task))

    // --- Finding 1: prefix matched on a lowercased copy, payload cut from the
    //     original. `Öffne HTTPS://x` matched, then failed the scheme check and
    //     threw instead of being refused.

    @Test
    fun uppercaseSchemeIsParsedAndNotThrown() {
        val proposal = parse("Öffne HTTPS://example.com")
        assertEquals(ActionKind.OPEN_URL, proposal?.action?.kind)
        assertEquals("HTTPS://example.com", (proposal?.action as AgentAction.OpenUrl).url)
        // And the gate accepts it, because the scheme check is case-insensitive.
        assertTrue(PolicyGate.isAllowedUrl("HTTPS://example.com"))
    }

    @Test
    fun mixedCasePrefixesAreRecognised() {
        for (task in listOf("SUCHE NACH Android", "Suche Nach Android", "suche nach Android")) {
            assertEquals(task, ActionKind.SEARCH, parse(task)?.action?.kind)
            assertEquals(task, "Android", (parse(task)?.action as AgentAction.Search).query)
        }
    }

    // --- Finding 2: hard-coded cut index assumed lowercase() preserves length.

    @Test
    fun payloadIsCutByPrefixLengthNotByAHardCodedIndex() {
        assertEquals("Android 15", (parse("Suche nach Android 15")?.action as AgentAction.Search).query)
        assertEquals("Offenbach", (parse("Karte Offenbach")?.action as AgentAction.ShowMap).place)
    }

    @Test
    fun aTaskWhoseLengthChangesUnderLowercaseIsStillCutCorrectly() {
        // The Turkish dotted capital I grows to two code units when lowercased.
        // A parser that cuts by a lowercased index loses a character here.
        val proposal = parse("Suche nach İstanbul")
        assertEquals("İstanbul", (proposal?.action as AgentAction.Search).query)
    }

    // --- Finding 3: ordinary bad input threw IllegalArgumentException.

    @Test
    fun emptyTaskIsRefusedNotThrown() {
        val proposal = parse("   ")
        assertEquals(ActionKind.UNKNOWN, proposal?.action?.kind)
        assertEquals("empty-task", (proposal?.action as AgentAction.Unknown).rawName)
    }

    @Test
    fun oversizedTaskIsRefusedNotThrown() {
        val proposal = parse("a".repeat(2001))
        assertEquals(ActionKind.UNKNOWN, proposal?.action?.kind)
    }

    @Test
    fun prefixWithoutPayloadIsRefusedNotThrown() {
        assertEquals(ActionKind.UNKNOWN, parse("Suche nach   ")?.action?.kind)
    }

    // --- Finding 4: validation lived in two places. It now lives in the gate.

    @Test
    fun parserDoesNotValidateUrlsItself() {
        // The parser accepts the string; the gate is what refuses it. One place
        // decides "may this run", and it is the one with the tests.
        val proposal = parse("Öffne http://insecure.example")
        assertEquals(ActionKind.OPEN_URL, proposal?.action?.kind)
        val decision = PolicyGate.evaluate(
            Proposal(proposal!!.action, Origin.USER, "t", null),
            PolicyConfig.milestone01(),
            GateContext(nowMillis = 0L)
        )
        assertEquals("bad-url", (decision as PolicyDecision.Deny).code)
    }

    // --- General behaviour ------------------------------------------------------

    @Test
    fun bareUrlIsUnderstood() {
        assertEquals(ActionKind.OPEN_URL, parse("https://example.com")?.action?.kind)
    }

    @Test
    fun unknownTaskReturnsNullSoCloudCanBeAsked() {
        assertNull(parse("Erzähl mir etwas über Pilze"))
        assertNull(parse("Sende eine Nachricht an Anni"))
    }

    @Test
    fun longestMatchingPrefixWins() {
        // "suche nach X" must not be read as a search for "nach X".
        assertEquals("Android", (parse("Suche nach Android")?.action as AgentAction.Search).query)
    }

    @Test
    fun parserRefusesNonUserInput() {
        val failure = runCatching { TaskParser.parse(TaggedText.fromWorld("Suche nach Android")) }
            .exceptionOrNull()
        assertTrue("page text must not set the goal of a run", failure is IllegalStateException)
    }
}
