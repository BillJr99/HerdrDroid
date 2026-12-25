package com.billmongan.herdrdroid.notify

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Vaults
import java.util.Date
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.2.33: the one silent notification for everything that is not worth a sound: finished agents, usage limits, a
 * server that is not being watched. Its lines are saved, so it goes on after Android has ended the app, and they go
 * when you open the app or swipe it away.
 */
internal object QuietSummary {
    const val CHANNEL = "summary"
    const val TAG = "herdrdroid.quiet"
    const val ID = 92
    const val SWIPED = "herdrdroid.QUIET_SWIPED"
    private const val KEEP = 20
    private const val SHOWN = 6
    private const val KEEP_MS = 24 * 60 * 60_000L

    data class Line(val key: String, val text: String, val at: Long)

    fun read(saved: String): List<Line> = runCatching {
        val a = JSONArray(saved)
        (0 until a.length()).map { i -> a.getJSONObject(i).let { Line(it.getString("k"), it.getString("t"), it.getLong("at")) } }
    }.getOrDefault(emptyList())

    /** [lines] with [new] first. The same thing again ([Line.key]) replaces its earlier line. */
    fun with(lines: List<Line>, new: Line): List<Line> =
        (listOf(new) + lines.filter { it.key != new.key && new.at - it.at < KEEP_MS }).take(KEEP)

    fun title(count: Int) = if (count == 1) "1 quiet update" else "$count quiet updates"

    fun add(ctx: Context, key: String, text: String, at: Long = System.currentTimeMillis()) = Vaults.whenKnown { addNow(ctx, key, text, at) }

    private fun addNow(ctx: Context, key: String, text: String, at: Long) {
        val prefs = AppPrefs(ctx)
        val lines = with(read(prefs.quietLines), Line(key, text, at))
        prefs.quietLines = JSONArray(lines.map { JSONObject().put("k", it.key).put("t", it.text).put("at", it.at) }).toString()
        if (!Notify.allowed(ctx)) return
        val locked = Vaults.locked()
        val time = DateFormat.getTimeFormat(ctx)
        fun row(l: Line) = "${time.format(Date(l.at))} ${l.text}"
        fun base() = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_notify).setContentTitle(title(lines.size))
        val open = PendingIntent.getActivity(ctx, ID, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val swiped = PendingIntent.getBroadcast(ctx, ID, Intent(ctx, ActionReceiver::class.java).setAction(SWIPED),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = base()
            .setContentText(if (locked) Notify.LOCKED_TEXT else row(lines.first()))
            .setStyle(if (locked) null else NotificationCompat.InboxStyle().also { style ->
                lines.take(SHOWN).forEach { style.addLine(row(it)) }
                if (lines.size > SHOWN) style.setSummaryText("${lines.size - SHOWN} more")
            })
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(base().build())
            .setContentIntent(open).setDeleteIntent(swiped)
            .setAutoCancel(true).setOnlyAlertOnce(true).setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { Notify.post(ctx, ID, n, TAG) }
    }

    fun clear(ctx: Context) {
        AppPrefs(ctx).quietLines = "[]"
        runCatching { NotificationManagerCompat.from(ctx).cancel(TAG, ID) }
    }
}
