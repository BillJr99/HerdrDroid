package com.billmongan.herdrdroid.diag

import com.billmongan.herdrdroid.herdr.INSTALLED_AGENT_NAMES
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A plain parser fixture for the problem report. Never use the raw pane label in the file name. */
internal fun screenFixture(
    agent: String?, visible: String, recent: String, identifiers: List<String>, at: Long,
): PaneScreenExport {
    val kind = INSTALLED_AGENT_NAMES.firstOrNull { it == agent } ?: "agent"
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    val raw = "Visible screen\n$visible\n\nRecent output\n$recent"
    val names = Regex("""(?:/home/|/Users/)([\w.-]+)""").findAll(raw).map { it.groupValues[1] }.toList()
    var text = Redact.text(raw)
        .replace(Regex("""(?i)\b[\w.-]+@[\w.-]+"""), "[login]")
        .replace(Regex("""(?<!\w)(?:~|[A-Za-z]:)?[/\\][^\s]+"""), "[path]")
        .replace(Regex("""(?i)\b(?:[a-z0-9-]+\.)+[a-z]{2,}\b"""), "[host]")
    for (name in (names + identifiers).filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }) {
        text = Regex("""(?<![\w])""" + Regex.escape(name) + """(?![\w])""", RegexOption.IGNORE_CASE).replace(text, "[name]")
    }
    return PaneScreenExport("$kind-" + stamp.format(Date(at)) + ".txt", text)
}
