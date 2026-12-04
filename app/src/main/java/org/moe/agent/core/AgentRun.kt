package org.moe.agent.core

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Limits on a single run. Every one of them has to be finite: an agent without
 * a budget turns a confused model into an endless loop that spends money and
 * battery while nobody is watching.
 */
data class RunBudget(
    val maxSteps: Int = 8,
    val maxWallClockMillis: Long = 120_000L,
    /** Retries for one step before it counts as permanently failed. */
    val maxRetriesPerStep: Int = 2,
    /** Failed steps in a row before the whole run is abandoned. */
    val maxConsecutiveFailures: Int = 2
) {
    init {
        require(maxSteps in 1..100) { "maxSteps out of range" }
        require(maxWallClockMillis > 0) { "maxWallClockMillis must be positive" }
        require(maxRetriesPerStep >= 0) { "maxRetriesPerStep must not be negative" }
        require(maxConsecutiveFailures >= 1) { "maxConsecutiveFailures must be at least 1" }
    }
}

/** What the run wants the caller to do next. */
sealed interface StepDecision {
    /** Show this to the user and wait for a button press. */
    data class NeedsApproval(val proposal: Proposal, val note: String) : StepDecision
    /** No outside effect; the caller may run it without asking. */
    data class AutoRun(val proposal: Proposal) : StepDecision
    /** The gate said no. The run goes on; the caller may ask for another plan. */
    data class Refused(val proposal: Proposal, val denial: PolicyDecision.Deny) : StepDecision
    /** The step is done. Plan the next one. */
    data class Continue(val stepsTaken: Int, val note: String) : StepDecision
    /** The same step should be attempted again; the failure looked temporary. */
    data class Retry(val attempt: Int, val reason: String) : StepDecision
    /** The run is over. Nothing further may execute. */
    data class Finished(val result: RunResult) : StepDecision
}

/** One line of the run journal. Append-only by construction. */
data class JournalEntry(
    val runId: String,
    val step: Int,
    val atMillis: Long,
    val event: String,
    val detail: String
)

/** Where journal lines go. The Android layer writes a file; tests keep a list. */
interface Journal {
    fun append(entry: JournalEntry)
}

/** Default journal for tests and for a run with no persistence configured. */
class InMemoryJournal : Journal {
    private val entries = mutableListOf<JournalEntry>()
    override fun append(entry: JournalEntry) { entries.add(entry) }
    fun all(): List<JournalEntry> = entries.toList()
    fun events(): List<String> = entries.map { it.event }
}

/**
 * A bounded, cancellable, multi-step run.
 *
 * The run does not contain a loop. It hands one decision back at a time and
 * waits to be called again, because between two steps the user has to be able
 * to approve, to stop, and to see what happened. A loop inside the core would
 * either block the UI or make the stop button advisory.
 *
 * Cancellation uses an epoch counter as well as a flag: a result that was
 * already in flight when stop was pressed arrives with a stale epoch and is
 * discarded instead of being applied to a run the user has ended.
 */
class AgentRun(
    val runId: String,
    val task: TaggedText,
    val budget: RunBudget = RunBudget(),
    val config: PolicyConfig = PolicyConfig.milestone01(),
    private val journal: Journal = InMemoryJournal(),
    private val clock: () -> Long
) {
    init {
        check(task.origin == Origin.USER) { "A run may only be started from user input." }
    }

    private val startedAt: Long = clock()
    private val cancelled = AtomicBoolean(false)
    private val epoch = AtomicInteger(0)

    /**
     * Guards the terminal transition only. An atomic flag was not enough: the
     * UI calling [cancel] while a worker was inside [evaluate] could have its
     * `StoppedByUser` overwritten by the worker's later `Completed`, so a run
     * the user stopped reported success.
     *
     * Scope note, so nobody reads more into this than it does: only the
     * terminal result is serialised. The step counters are not, and the class
     * is not thread-safe in general. It expects one worker plus a UI thread
     * that may cancel at any moment.
     */
    private val terminalLock = Any()

    private var stepsTaken = 0
    private var retriesOnCurrentStep = 0
    private var consecutiveFailures = 0
    private var finished: RunResult? = null
    private var lastAnswer: String? = null

    private val observations = mutableListOf<Observation>()

    val currentEpoch: Int get() = epoch.get()
    val steps: Int get() = stepsTaken
    val isActive: Boolean get() = finished == null && !cancelled.get()

    /** Stop the run. Idempotent and safe to call from the UI thread at any time. */
    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            synchronized(terminalLock) {
                epoch.incrementAndGet()
                if (finished == null) {
                    finished = RunResult.StoppedByUser(stepsTaken)
                    log("cancelled", "Nutzer hat gestoppt.")
                }
            }
        }
    }

    /**
     * True when a result produced under [resultEpoch] may still be applied.
     * A caller that executed an action asynchronously must check this before
     * touching the run again.
     */
    fun accepts(resultEpoch: Int): Boolean =
        isActive && resultEpoch == epoch.get()

    /** Record what the agent saw. Observations carry their own origin. */
    fun observe(observation: Observation): InjectionReport {
        val report = InjectionScanner.scan(observation.text)
        observations.add(observation)
        log(
            "observation",
            "${observation.kind} von ${observation.sourceLabel}: ${report.summary()}"
        )
        return report
    }

    /** The observations collected so far, newest last. */
    fun observations(): List<Observation> = observations.toList()

    /**
     * Put one proposal through budget, cancellation and the policy gate.
     *
     * Order is deliberate: cancellation first, then budgets, then the gate.
     * A stopped run must not evaluate anything, and an exhausted budget must
     * not be rescued by a permissive gate decision.
     */
    fun evaluate(proposal: Proposal, context: GateContext): StepDecision {
        finished?.let { return StepDecision.Finished(it) }

        if (cancelled.get()) {
            // finish() keeps whatever terminal result was set first, so this
            // cannot replace a result that cancel() already recorded.
            return finish(RunResult.StoppedByUser(stepsTaken), "Lauf war bereits gestoppt.")
        }

        if (stepsTaken >= budget.maxSteps) {
            return finish(RunResult.BudgetExhausted(stepsTaken, "Schrittbudget"), "Schrittbudget erschöpft.")
        }

        if (outOfTime()) {
            return finish(RunResult.BudgetExhausted(stepsTaken, "Zeitbudget"), "Zeitbudget erschöpft.")
        }

        // Finish goes through the gate like everything else. An early return
        // here let a Finish proposal of Origin.WORLD, or one resting on a stale
        // observation, end the run and report success — a page could stop the
        // agent and have it claim the task was done.
        return when (val decision = PolicyGate.evaluate(proposal, config, context)) {
            is PolicyDecision.Deny -> {
                log("denied", "${decision.code}: ${decision.reason}")
                registerFailure()?.let { return it }
                StepDecision.Refused(proposal, decision)
            }
            is PolicyDecision.Allow -> {
                log("allowed", "${proposal.action.kind}: ${decision.note}")
                if (proposal.action is AgentAction.Finish) {
                    return finish(
                        RunResult.Completed(stepsTaken, lastAnswer),
                        "Agent meldet Auftrag erledigt."
                    )
                }
                // An answer is the run's output; remember it so the run can
                // report it when it finishes.
                (proposal.action as? AgentAction.Answer)?.let { lastAnswer = it.text }
                if (decision.requiresApproval) StepDecision.NeedsApproval(proposal, decision.note)
                else StepDecision.AutoRun(proposal)
            }
        }
    }

    /** True once the run has used up its wall-clock budget. */
    private fun outOfTime(): Boolean = clock() - startedAt > budget.maxWallClockMillis

    /** The user declined an action in the approval dialog. */
    fun approvalDeclined(proposal: Proposal): StepDecision {
        log("approval-declined", proposal.action.kind.name)
        registerFailure()?.let { return it }
        return StepDecision.Refused(
            proposal,
            PolicyDecision.Deny("user-declined", "Vom Nutzer abgelehnt.")
        )
    }

    /**
     * Record what happened when an approved action ran, and decide whether the
     * step is done, should be retried, or the run should be abandoned.
     *
     * @param resultEpoch the epoch that was current when the action started.
     *   A result from an older epoch is dropped; this is what makes the stop
     *   button work against actions that were already in flight.
     */
    fun recordOutcome(outcome: Outcome, resultEpoch: Int): StepDecision {
        finished?.let { return StepDecision.Finished(it) }

        if (!accepts(resultEpoch)) {
            log("stale-result", "Ergebnis aus Epoche $resultEpoch verworfen.")
            return finish(RunResult.StoppedByUser(stepsTaken), "Ergebnis aus alter Epoche verworfen.")
        }

        // The deadline is checked here too, not only in evaluate(). The retry
        // path never passes through evaluate(), so a slow failing action could
        // otherwise keep asking for another attempt long after the time budget
        // was gone.
        if (outOfTime()) {
            return finish(
                RunResult.BudgetExhausted(stepsTaken, "Zeitbudget"),
                "Zeitbudget beim Verbuchen des Ergebnisses erschöpft."
            )
        }

        return when (outcome) {
            is Outcome.Success -> {
                stepsTaken++
                retriesOnCurrentStep = 0
                consecutiveFailures = 0
                outcome.observation?.let { observe(it) }
                log("step-ok", "Schritt $stepsTaken erfolgreich.")
                if (stepsTaken >= budget.maxSteps) {
                    finish(
                        RunResult.BudgetExhausted(stepsTaken, "Schrittbudget"),
                        "Schrittbudget nach erfolgreichem Schritt erschöpft."
                    )
                } else {
                    StepDecision.Continue(stepsTaken, "Schritt erledigt, nächster Plan möglich.")
                }
            }

            is Outcome.Retryable -> {
                retriesOnCurrentStep++
                log("retry", "${outcome.reason} (Versuch $retriesOnCurrentStep)")
                if (retriesOnCurrentStep > budget.maxRetriesPerStep) {
                    // Out of attempts: the temporary failure becomes a permanent
                    // one, which counts against the consecutive-failure budget.
                    recordOutcome(
                        Outcome.Permanent("Wiederholungen erschöpft: ${outcome.reason}"),
                        resultEpoch
                    )
                } else {
                    StepDecision.Retry(retriesOnCurrentStep, outcome.reason)
                }
            }

            is Outcome.Permanent -> {
                stepsTaken++
                retriesOnCurrentStep = 0
                log("step-failed", outcome.reason)
                registerFailure()
                    ?: StepDecision.Continue(stepsTaken, "Schritt fehlgeschlagen: ${outcome.reason}")
            }
        }
    }

    /** The answer a run ended with, if any. */
    fun answer(): String? = lastAnswer

    /** Remember a text answer so the run can report it when it finishes. */
    fun noteAnswer(text: String) { lastAnswer = text }

    fun result(): RunResult? = finished

    private fun registerFailure(): StepDecision.Finished? {
        consecutiveFailures++
        return if (consecutiveFailures >= budget.maxConsecutiveFailures) {
            finish(
                RunResult.Aborted(stepsTaken, "Zu viele Fehlschläge in Folge."),
                "Abbruch nach $consecutiveFailures Fehlschlägen."
            )
        } else null
    }

    /**
     * Set the terminal result, exactly once. The first result to arrive is the
     * one that stands; a later one does not replace it. That is what keeps a
     * `Completed` produced by a worker from overwriting the `StoppedByUser` of
     * a user who pressed stop while that worker was running.
     */
    private fun finish(result: RunResult, why: String): StepDecision.Finished =
        synchronized(terminalLock) {
            val existing = finished
            if (existing != null) return@synchronized StepDecision.Finished(existing)
            finished = result
            epoch.incrementAndGet()
            log("finished", why)
            StepDecision.Finished(result)
        }

    private fun log(event: String, detail: String) {
        journal.append(JournalEntry(runId, stepsTaken, clock(), event, detail))
    }
}
