package org.moe.agent.core

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Append-only journal on disk.
 *
 * Uses `java.io`, which is JVM standard and present on Android, so the class
 * stays testable without an instrumented run — same rule as the rest of this
 * package.
 *
 * What the journal is for: after the fact, a person must be able to see what
 * the agent proposed, what the gate decided and what actually ran. That is the
 * only honest answer to "what did it do while I wasn't looking".
 *
 * What it must not become: a second copy of everything the agent read. Screen
 * and page content never goes in here — [AgentRun] writes decision codes and
 * summaries, and [MAX_DETAIL_CHARS] caps whatever still slips through. A log
 * that mirrors every screen is a password file with extra steps.
 *
 * Thread model: [AgentRun] is explicitly used from one worker thread plus a UI
 * thread that may cancel at any moment, and cancelling journals. So two
 * threads do reach [append], and rotation plus write is therefore one
 * serialised operation — see [lock].
 */
class FileJournal(
    private val file: File,
    /** Rotate once the file passes this size. */
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    /** Called when writing fails. Logging must never take the agent down. */
    private val onError: (IOException) -> Unit = {},
    /**
     * Test seam. Runs inside the serialised section with [lock] held, so a
     * test can observe whether two threads are ever inside it at once. The
     * default is a no-op and nothing in the app passes it.
     */
    private val insideLock: () -> Unit = {}
) : Journal {

    /**
     * Rotation and append are one operation, not two.
     *
     * Unsynchronised, both threads could pass the size check; one could rename
     * the file away; the other's rename could then fail because the source was
     * briefly absent, and its `delete()` fallback could remove a file the
     * first thread had already written a record into. The lost record is the
     * one that matters most — the cancellation the user triggered.
     *
     * The monitor is reentrant on purpose. The run journals from inside
     * `evaluate()`, and a journal-driven `cancel()` on the same thread
     * journals again; a non-reentrant guard would deadlock that supported
     * path. There is a test for it.
     */
    private val lock = Any()

    override fun append(entry: JournalEntry) {
        val line = format(entry)
        var failure: IOException? = null
        synchronized(lock) {
            insideLock()
            try {
                rotateIfNeeded()
                file.parentFile?.mkdirs()
                file.appendBytes(line.toByteArray(StandardCharsets.UTF_8))
            } catch (e: IOException) {
                // A failed journal write must not abort a run that is otherwise
                // fine. It is reported, not thrown.
                failure = e
            }
        }
        // Reported after the lock is released: [AgentRun] journals while
        // holding its terminal lock, so a handler that calls back into the run
        // must not be able to take these two locks in the opposite order.
        failure?.let(onError)
    }

    /**
     * One record per line, tab separated: time, run, step, event, detail.
     *
     * Chosen over JSON because an audit trail is read by people under time
     * pressure and by `grep`, and because a line-based format survives a
     * truncated write: the last line is lost, the rest stays readable.
     */
    private fun format(entry: JournalEntry): String {
        val detail = escape(entry.detail.take(MAX_DETAIL_CHARS))
        val event = escape(entry.event.take(MAX_EVENT_CHARS))
        val runId = escape(entry.runId.take(MAX_RUN_ID_CHARS))
        return "${entry.atMillis}\t$runId\t${entry.step}\t$event\t$detail\n"
    }

    /** Keeps one record on one line and one field in one column. */
    private fun escape(value: String): String = buildString(value.length) {
        for (c in value) {
            when {
                c == '\t' -> append("\\t")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\\' -> append("\\\\")
                c.isISOControl() -> append(' ')
                else -> append(c)
            }
        }
    }

    /**
     * Rotation keeps exactly one previous generation. An agent journal is for
     * recent history; keeping more would quietly grow a long-lived record of
     * everything the user did on their phone.
     *
     * Only ever called with [lock] held.
     */
    private fun rotateIfNeeded() {
        if (!file.exists() || file.length() < maxBytes) return
        val previous = File(file.parentFile, file.name + ".1")
        if (previous.exists()) previous.delete()
        if (!file.renameTo(previous)) {
            // Rename can fail on some storage. Starting fresh is better than
            // growing without bound.
            file.delete()
        }
    }

    /**
     * Current journal contents, newest last. Empty when nothing was written.
     *
     * Takes the same lock as [append]: read halfway through a rotation, the
     * file is momentarily absent and the log would look empty.
     */
    fun readLines(): List<String> = synchronized(lock) {
        if (file.exists()) file.readLines(StandardCharsets.UTF_8) else emptyList()
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 256L * 1024L
        const val MAX_DETAIL_CHARS = 300
        const val MAX_EVENT_CHARS = 40
        const val MAX_RUN_ID_CHARS = 64

        /** Parses a line back into its fields, for showing the log in the app. */
        fun parse(line: String): JournalEntry? {
            val parts = line.split('\t')
            if (parts.size != 5) return null
            val at = parts[0].toLongOrNull() ?: return null
            val step = parts[2].toIntOrNull() ?: return null
            return JournalEntry(
                runId = parts[1], step = step, atMillis = at,
                event = parts[3], detail = parts[4]
            )
        }
    }
}
