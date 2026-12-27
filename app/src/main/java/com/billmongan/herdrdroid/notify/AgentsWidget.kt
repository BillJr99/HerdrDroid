package com.billmongan.herdrdroid.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.SizeF
import android.widget.RemoteViews
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Vaults
import java.time.Instant
import java.time.ZoneId

/**
 * The home-screen widget. It never connects by itself: the app writes what it last saw ([WidgetState]) and asks it
 * to redraw. Between two readings only the ages in it change; an alarm that does not wake the phone redraws those.
 */
class AgentsWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TICK) update(context) else super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, manager, ids)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        draw(context, manager, intArrayOf(id))

    override fun onDisabled(context: Context) = context.getSystemService(AlarmManager::class.java).cancel(tick(context))

    companion object {
        internal const val TICK = "herdrdroid.WIDGET_TICK"
        /** From this size on (dp) the widget names the waiting agents: 4x2, and the 3x2 of before 2.2.33. */
        internal const val WIDE_DP = 180
        internal const val WIDE_HIGH_DP = 100
        private const val ROWS = 3

        /** Whether the running app is locked; null while it is not running, when its lock counts as on. */
        @Volatile internal var appLocked: Boolean? = null

        /** Redraws every placed widget from the saved state. */
        fun update(context: Context) {
            val m = AppWidgetManager.getInstance(context)
            val ids = m.getAppWidgetIds(ComponentName(context, AgentsWidget::class.java))
            if (ids.isEmpty()) return
            draw(context, m, ids)
            // Drawn without names when nothing was known of the lock yet: once more when it is.
            if (locked(context)) com.billmongan.herdrdroid.store.KeyWorker.fetch({ Vaults.locked() }) { if (it.getOrNull() == false) draw(context, m, ids) }
        }

        private fun locked(context: Context) = Vaults.deviceSecure(context) && Vaults.locked() || (appLocked ?: (AppPrefs(context).appLock == true))

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val state = WidgetState.read(AppPrefs(context).widgetState)
            val now = System.currentTimeMillis()
            val locked = locked(context)
            fun views(wide: Boolean) = views(context, state, now, locked, wide)
            ids.forEach { id ->
                manager.updateAppWidget(id, if (Build.VERSION.SDK_INT >= 31) {
                    RemoteViews(mapOf(SizeF(110f, 40f) to views(false), SizeF(WIDE_DP.toFloat(), WIDE_HIGH_DP.toFloat()) to views(true)))
                } else {
                    val o = manager.getAppWidgetOptions(id)
                    views(wide(o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)))
                })
            }
            val alarm = context.getSystemService(AlarmManager::class.java)
            state.redrawIn(now)?.let { alarm.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + it, tick(context)) }
                ?: alarm.cancel(tick(context))
        }

        internal fun wide(width: Int, height: Int) = width >= WIDE_DP && height >= WIDE_HIGH_DP

        private fun tick(context: Context) = PendingIntent.getBroadcast(context, 12,
            Intent(context, AgentsWidget::class.java).setAction(TICK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /**
         * When it was all read, always as a time of day: Android may redraw the widget late, and a time stays true where
         * "just now" or a missing warning would not. Several servers go by the oldest of them.
         */
        private fun readAt(context: Context, state: WidgetState, now: Long): String {
            fun at(n: Int, time: Long) = (if (n > 1) "from " else "") + clock(context, time, now)
            val fresh = state.fresh(now)?.let { "As of " + clock(context, it, now) }
            val (n, oldest) = state.stale(now) ?: return fresh.orEmpty()
            return if (fresh != null) "$fresh, " + (if (n == 1) "1 server " else "$n servers ") + at(n, oldest)
                else "Last seen " + at(n, oldest) + ", ${WidgetState.age(now - oldest)} ago"
        }

        /** "6:41 PM", with its day when that is not today. */
        internal fun clock(context: Context, at: Long, now: Long): String {
            fun day(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
            val date = if (day(at) == day(now)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_ALL
            return DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME or date)
        }

        /** One size of the widget. [locked]: only the counts, with no name of an agent or a server. */
        internal fun views(context: Context, state: WidgetState, now: Long, locked: Boolean, wide: Boolean): RemoteViews {
            val v = RemoteViews(context.packageName, if (wide) R.layout.widget_agents else R.layout.widget_small)
            val none = state.servers.isEmpty()
            val waiting = state.waiting
            val counts = "${state.working} working · ${state.held} held"
            val seen = if (none) "Open the app to connect" else readAt(context, state, now)
            val rows = if (locked) emptyList() else state.queue().take(ROWS).map { (a, server) ->
                "${a.name} on $server" + (WidgetState.age(now - a.since)?.let { ", waiting $it" } ?: ", waiting")
            }
            v.setTextViewText(R.id.widget_count, if (none) "–" else "$waiting")
            v.setTextViewText(R.id.widget_title, if (none) "HerdrDroid" else "waiting on you")
            v.setTextViewText(R.id.widget_summary, if (none) "" else counts)
            v.setTextViewText(R.id.widget_when, seen)
            v.setTextColor(R.id.widget_count, context.getColor(if (waiting > 0) R.color.widget_needs else R.color.widget_text))
            if (wide) v.setTextViewText(R.id.widget_list, if (rows.isEmpty() && waiting > 0) "Unlock the app to see which agents" else rows.joinToString("\n"))
            // One sentence for a screen reader, in place of the pieces.
            v.setContentDescription(R.id.widget_root, (if (none) "HerdrDroid. $seen" else
                listOf("HerdrDroid. $waiting waiting on you, ${state.working} working, ${state.held} held", rows.firstOrNull()?.let { "Longest: $it" }, seen)
                    .filterNotNull().joinToString(". ")) + ". Opens the waiting list.")
            v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(
                context, 11, Intent(context, MainActivity::class.java).putExtra(Notify.EXTRA_AGENT_LIST, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            return v
        }
    }
}
