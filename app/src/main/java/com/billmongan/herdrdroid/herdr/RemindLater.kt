package com.billmongan.herdrdroid.herdr

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * 2.3.1: "Remind me later" on a waiting question. No Android in it. The alarm, the saved list and the notification are
 * in notify/Reminders.kt. Nothing here or there sends anything to an agent.
 */

/** One pane's reminder. [status] is what the pane showed when it was set: another one means the question is over. */
data class Reminder(
    val serverId: String, val paneId: String, val agent: String, val server: String, val question: String,
    val at: Long, val status: Status,
)

object RemindLater {
    const val HOUR_MS = 60 * 60_000L

    /** 8:00 on the next calendar day, by the phone's own clock. */
    fun tomorrowMorning(now: LocalDateTime): LocalDateTime = now.toLocalDate().plusDays(1).atTime(8, 0)

    fun label(at: LocalDateTime, now: LocalDateTime): String {
        val time = at.format(DateTimeFormatter.ofPattern("H:mm", Locale.US))
        return when (at.toLocalDate()) {
            now.toLocalDate() -> "Reminder at $time"
            now.toLocalDate().plusDays(1) -> "Reminder tomorrow at $time"
            else -> "Reminder ${at.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))} at $time"
        }
    }

    private fun group(s: Status) = when (s) { Status.NEEDS_YOU, Status.WORKING -> s; else -> Status.IDLE }

    /** Whether a pane that now shows [seen] can still be waiting on [r]'s question. */
    fun stillWaiting(r: Reminder, seen: Status): Boolean = seen == Status.UNKNOWN || r.status == Status.UNKNOWN || group(seen) == group(r.status)

    /** Whether an alert's [question] is [r]'s; an alert with no question of its own counts as the same. */
    fun sameQuestion(r: Reminder, question: String?): Boolean {
        fun key(s: String) = s.filterNot(Char::isWhitespace).lowercase()
        val a = key(r.question)
        val b = key(question?.let(::redactCommandText).orEmpty())
        return a.isEmpty() || b.isEmpty() || a.take(400).contains(b.take(400)) || b.contains(a.take(400))
    }

    private val TIMERS = listOf(
        Regex("""auto-resolves in """),
        Regex("""(?m)^\s*╭─+\s*Ask\b.*\(\d+s\)"""),
        Regex("""(?m)(↑/↓ to select|type your answer and press enter)[^\n]*\(\d+s\)\s*[│┃|║]?\s*$"""),
    )

    /** Whether the screen says that this prompt closes by itself. False also means not known. */
    fun closesByItself(screen: String): Boolean = screen.lines().takeLast(60).joinToString("\n").let { s -> TIMERS.any { it.containsMatchIn(s) } }
}
