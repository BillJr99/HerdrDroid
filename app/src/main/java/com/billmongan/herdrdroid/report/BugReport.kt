package com.billmongan.herdrdroid.report

import com.billmongan.herdrdroid.diag.Redact
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 2.2.17: one tap's bug report. Takes the pane's debug bundle (the parser's decision on the last
 * screen, the diagnostic log and the screen itself, already redacted by [Redact]) and scrubs the
 * rest a report must not carry: e-mail addresses, host names, IP addresses and home folders, then
 * [Redact] again for tokens, keys and web addresses. The report is handed to the Board's own
 * create path as a card; nothing is uploaded anywhere else.
 */
internal object BugReport {
    /** The Board's longest text field is 32768 characters; stay under it with room to spare. */
    private const val MAX_BODY = 30_000

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val HOST = Regex(
        """(?i)\b(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+(?:com|org|net|io|dev|app|local|internal|lan|home)\b""",
    )
    private val IP = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val HOME = Regex("""/home/[A-Za-z0-9._-]+""")

    /** The report text with the shapes a bug report must not leak taken out. */
    fun scrub(text: String): String {
        var out = text
        // The e-mail rule runs first, so its domain is not also matched as a host name.
        out = EMAIL.replace(out, "[e-mail redacted]")
        out = HOST.replace(out, "[host redacted]")
        out = IP.replace(out, "[address redacted]")
        out = HOME.replace(out, "/home/[redacted]")
        return Redact.text(out)
    }

    fun build(appVersion: String, serverLabel: String, paneId: String, content: String, at: Long): Report {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(at))
        val body = buildString {
            appendLine("HerdrDroid bug report")
            appendLine("app version: $appVersion")
            appendLine("time: $iso")
            appendLine("server: $serverLabel")
            appendLine("pane: $paneId")
            appendLine()
            append(scrub(content).take(MAX_BODY))
        }
        return Report("Bug report: $paneId", body)
    }

    data class Report(val title: String, val body: String) {
        /** The Board create fields: the title and the report body in the card's notes field. */
        fun fields(): JSONObject = JSONObject().put("title", title).put("resume_notes", body)
    }
}
