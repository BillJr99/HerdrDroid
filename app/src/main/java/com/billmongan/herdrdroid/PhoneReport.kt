package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.diag.Redact

/** The device copy and the source of the words in it. A missing pane on a pane report is unknown. */
internal data class PhoneReport(
    val kind: String, val text: String, val server: String?, val pane: String? = null,
    val fromPane: Boolean = pane != null, val publicAtCapture: Boolean = true,
    val filename: String = "herdrdroid-$kind.txt",
) {
    fun preview(vm: AppViewModel, comment: String): ReviewedFile {
        val source = pane?.let { vm.paneOn(server, it) }
        val limited = fromPane && (!publicAtCapture || server == null ||
            vm.paneIsPrivateForReport(server, source) != false)
        val body = if (limited) "Status: ${source?.status ?: "unknown"}\nTime: $at" else text
        val note = comment.lineSequence().first().trim().take(240)
        return ReviewedFile(kind, maskReport(body + if (note.isEmpty()) "" else "\nComment: $note"),
            if (limited) null else pane, limited)
    }

    private val at = java.time.Instant.now()
}

internal data class ReviewedFile(val kind: String, val text: String, val pane: String?, val limited: Boolean)

internal fun maskReport(text: String) = Redact.text(text)
    .replace(Regex("""\b[\w.+-]+@[\w.-]+(?::\d+)?\b"""), "[server redacted]")
