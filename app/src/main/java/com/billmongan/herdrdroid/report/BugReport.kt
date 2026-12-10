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
    // A dotted name of two or more labels whose last label is letters: a host name. A version
    // number ("2.2.17") or an address ("192.0.2.19") ends in digits, so it does not match.
    private val HOST = Regex(
        """\b[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\.[A-Za-z]{2,}\b""",
    )
    private val IP = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    // The full and the compressed forms of an IPv6 address. The lookarounds keep a clock time
    // ("12:34:56", three groups) from reading as an address.
    private val IPV6 = Regex(
        """(?<![0-9a-f:])""" +
            """(?:(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}""" +
            """|(?:[0-9a-f]{1,4}:){1,7}:""" +
            """|(?:[0-9a-f]{1,4}:){1,6}:[0-9a-f]{1,4}""" +
            """|(?:[0-9a-f]{1,4}:){1,5}(?::[0-9a-f]{1,4}){1,2}""" +
            """|(?:[0-9a-f]{1,4}:){1,4}(?::[0-9a-f]{1,4}){1,3}""" +
            """|(?:[0-9a-f]{1,4}:){1,3}(?::[0-9a-f]{1,4}){1,4}""" +
            """|(?:[0-9a-f]{1,4}:){1,2}(?::[0-9a-f]{1,4}){1,5}""" +
            """|[0-9a-f]{1,4}:(?::[0-9a-f]{1,4}){1,6}""" +
            """|:(?::[0-9a-f]{1,4}){1,7}""" +
            """|::)""" +
            """(?![0-9a-f:])""",
        RegexOption.IGNORE_CASE,
    )
    private val HOME = Regex("""(?:/home|/Users)/[A-Za-z0-9._-]+(?:/[^\s"'`:;<>\[\](){}]+)*""")
    // The app's own identifiers, which are public and would otherwise read as a host name.
    private val APP_NAMES = setOf("com.billmongan.herdrdroid", "com.billmongan.herdrdroid.debug")

    /** The report text with the shapes a bug report must not leak taken out. */
    fun scrub(text: String): String {
        var out = text
        // The e-mail rule runs first, so its domain is not also matched as a host name. The home
        // path runs before the host name so a file name inside it is not read as a host.
        out = EMAIL.replace(out, "[e-mail redacted]")
        out = HOME.replace(out, "[home redacted]")
        out = HOST.replace(out) { m -> if (m.value.lowercase() in APP_NAMES) m.value else "[host redacted]" }
        out = IPV6.replace(out, "[address redacted]")
        out = IP.replace(out, "[address redacted]")
        return Redact.text(out)
    }

    fun build(appVersion: String, serverLabel: String, paneId: String, content: String, at: Long): Report {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(at))
        // The header carries the server label and the pane id, so the whole body is scrubbed, not
        // just the bundle.
        val body = scrub(
            buildString {
                appendLine("HerdrDroid bug report")
                appendLine("app version: $appVersion")
                appendLine("time: $iso")
                appendLine("server: $serverLabel")
                appendLine("pane: $paneId")
                appendLine()
                append(content)
            },
        ).take(MAX_BODY)
        return Report("Bug report: $paneId", body)
    }

    data class Report(val title: String, val body: String) {
        /** The Board create fields: the title and the report body in the card's notes field. */
        fun fields(): JSONObject = JSONObject().put("title", title).put("resume_notes", body)
    }
}
