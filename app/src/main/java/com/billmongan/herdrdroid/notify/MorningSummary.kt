package com.billmongan.herdrdroid.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.away.SummaryCounts
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date

/**
 * 2.3.2: one quiet notification a day with the three counts of the Summary page, and no text of any chat. An inexact
 * alarm, so it needs no new permission. A restart of the phone loses the alarm until the app's process next starts.
 */
internal object MorningSummary {
    const val ACTION = "herdrdroid.MORNING"
    const val TAG = "herdrdroid.morning"
    const val ID = 93
    /** An alarm this late is still delivered today; setting it again must not push it to tomorrow. */
    private const val LATE_MS = 6 * 60 * 60_000L
    /** Counts older than this say when they were true. */
    private const val OLD_MS = 5 * 60_000L

    /** The next time the clock of [now]'s zone shows [minute] of the day. */
    fun nextAt(now: ZonedDateTime, minute: Int): ZonedDateTime {
        val today = now.toLocalDate().atTime(minute / 60, minute % 60).atZone(now.zone)
        return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(minute / 60, minute % 60).atZone(now.zone)
    }

    fun text(c: SummaryCounts?, now: Long, clock: (Long) -> String): String = if (c == null) "Open HerdrDroid to connect. There are no counts yet."
        else "Waiting on you: ${c.waiting}. Stuck: ${c.stuck}. Finished: ${c.finished}." +
            if (now - c.at > OLD_MS) " From the last connection, ${clock(c.at)}." else ""

    /** Sets the alarm, or takes it away when the setting is off. [fresh] forgets a time set before, after a change of it or of the clock. */
    fun arm(ctx: Context, fresh: Boolean = false, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()) {
        val prefs = AppPrefs(ctx)
        val alarms = ctx.getSystemService(AlarmManager::class.java) ?: return
        if (!prefs.morningOn) {
            prefs.morningDue = 0
            alarms.cancel(intent(ctx))
            return
        }
        val old = prefs.morningDue
        val due = if (!fresh && old > 0 && old <= now && now - old < LATE_MS) old
            else nextAt(ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone), prefs.morningAt).toInstant().toEpochMilli()
        prefs.morningDue = due
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, intent(ctx))
    }

    /** The alarm went off: at most one notification a day, then the next alarm. */
    fun fire(ctx: Context, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()) {
        val prefs = AppPrefs(ctx)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()
        if (prefs.morningOn && prefs.morningSent != today) {
            prefs.morningSent = today
            post(ctx, now)
        }
        arm(ctx, fresh = true, now = now, zone = zone)
    }

    private fun post(ctx: Context, now: Long) {
        if (!Notify.allowed(ctx)) return
        Notify.channels(ctx)
        val time = DateFormat.getTimeFormat(ctx)
        val text = text(SummaryCounts.read(AppPrefs(ctx).morningCounts), now) { time.format(Date(it)) }
        fun base() = NotificationCompat.Builder(ctx, QuietSummary.CHANNEL).setSmallIcon(R.drawable.ic_notify).setContentTitle("Morning summary")
        val open = PendingIntent.getActivity(ctx, ID,
            Intent(ctx, MainActivity::class.java).putExtra(Notify.EXTRA_SUMMARY, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = base().setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(base().build())
            .setContentIntent(open).setAutoCancel(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { Notify.post(ctx, ID, n, TAG) }
    }

    private fun intent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(ctx, ID,
        Intent(ctx, MorningReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

/** The alarm, or a change of the phone's time or time zone. */
class MorningReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            MorningSummary.ACTION -> MorningSummary.fire(context)
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> MorningSummary.arm(context, fresh = true)
        }
    }
}
