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
        val body = when {
            limited -> "Status: ${source?.status ?: "unknown"}\nTime: $at"
            // Only link records have a fixed schema free of terminal text. Keep other events' timestamps.
            kind == "diagnostics" -> text.lineSequence().joinToString("\n") { line ->
                if (line.drop(12).startsWith(" [link] ")) line else
                    line.take(12).takeIf { it.matches(Regex("""\d\d:\d\d:\d\d\.\d\d\d""")) }?.plus(" event") ?: "[omitted]"
            }
            else -> text
        }
        val note = comment.lineSequence().first().trim().take(240)
        return ReviewedFile(kind, maskReport(body + if (note.isEmpty()) "" else "\nComment: $note"),
            if (limited) null else pane, limited, server)
    }

    private val at = java.time.Instant.now()
}

internal data class ReviewedFile(val kind: String, val text: String, val pane: String?, val limited: Boolean, val server: String?)

internal fun maskReport(text: String) = Redact.text(text)
    .replace(Regex("""\b[\w.+-]+@[\w.-]+(?::\d+)?\b"""), "[server redacted]")
