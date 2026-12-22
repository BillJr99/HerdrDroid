package com.billmongan.herdrdroid.notify

import android.content.Context
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.DayOfWeek
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject

/** 2.2.33: what a notification is about. Only these make a sound; everything else is a line in [QuietSummary]. */
internal enum class AlertKind { NEEDS_YOU, FAILED_SEND, AGENT_ERROR, FOLLOWED }

/**
 * 2.2.33, quiet hours: from [start] to [end] (minutes of the phone's own clock) on nights or days that begin on one
 * of [days]. An end at or before the start is the next day's. With [needsYou], an agent that needs you still sounds.
 */
internal data class QuietHours(
    val on: Boolean = false, val start: Int = 22 * 60, val end: Int = 7 * 60,
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(), val needsYou: Boolean = true,
) {
    fun covers(at: LocalDateTime): Boolean {
        if (!on) return false
        val minute = at.hour * 60 + at.minute
        if (start < end) return at.dayOfWeek in days && minute in start until end
        return at.dayOfWeek in days && minute >= start || at.dayOfWeek.minus(1) in days && minute < end
    }

    fun silences(kind: AlertKind, at: LocalDateTime) = covers(at) && !(needsYou && kind == AlertKind.NEEDS_YOU)

    fun save(): String = JSONObject().put("on", on).put("start", start).put("end", end)
        .put("days", JSONArray(days.sorted().map { it.value })).put("needsYou", needsYou).toString()

    companion object {
        /** The saved hours; anything unreadable is the default, so quiet hours never come on by accident. */
        fun read(saved: String): QuietHours = runCatching {
            val o = JSONObject(saved)
            val days = o.getJSONArray("days")
            QuietHours(
                o.getBoolean("on"), o.getInt("start").also { require(it in 0 until 24 * 60) },
                o.getInt("end").also { require(it in 0 until 24 * 60) },
                (0 until days.length()).map { DayOfWeek.of(days.getInt(it)) }.toSet(), o.getBoolean("needsYou"),
            )
        }.getOrDefault(QuietHours())
    }
}

internal object AlertRules {
    /** The phone's own date and time now, in the zone it is in now: a trip moves quiet hours with it. */
    internal var clock: () -> LocalDateTime = { LocalDateTime.now() }

    /** How long the same error from the same pane stays one notification, without a second sound. */
    const val REPEAT_MS = 30 * 60_000L
    private val said = HashMap<String, Pair<String, Long>>()

    fun silent(ctx: Context, kind: AlertKind): Boolean = QuietHours.read(AppPrefs(ctx).quietHours).silences(kind, clock())

    /** Whether [key] said [text] within [REPEAT_MS]. Counters and times in the text don't make it a new one. */
    @Synchronized
    fun repeated(key: String, text: String, now: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        val same = text.replace(Regex("""\d+"""), "#")
        said.values.removeAll { now - it.second !in 0 until REPEAT_MS }
        val before = said.put(key, same to now)
        return before?.first == same
    }

    /**
     * Whether a note under a chat says that a message or an answer failed. A message that still goes by itself, one
     * the app recovered, and notes about anything but your own messages do not count.
     */
    fun failedSend(text: String): Boolean =
        listOf("Waiting to send ", "Recovered: ", "Sent to ", "HerdrDroid couldn't confirm that", "Cross-server notice ").none(text::startsWith)
}
