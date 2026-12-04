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
 */
class FileJournal(
    private val file: File,
    /** Rotate once the file passes this size. */
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called when writing fails. Logging must never take the agent down. */
    private val onError: (IOException) -> Unit = {}
) : Journal {

    override fun append(entry: JournalEntry) {
        val line = format(entry)
        try {
            rotateIfNeeded()
            file.parentFile?.mkdirs()
            file.appendBytes(line.toByteArray(StandardCharsets.UTF_8))
        } catch (e: IOException) {
            // A failed journal write must not abort a run that is otherwise
            // fine. It is reported, not thrown.
            onError(e)
        }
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

    /** Current journal contents, newest last. Empty when nothing was written. */
    fun readLines(): List<String> =
        if (file.exists()) file.readLines(StandardCharsets.UTF_8) else emptyList()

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
