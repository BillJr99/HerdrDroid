package com.billmongan.herdrdroid.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.AnswerLog
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.RemindLater
import com.billmongan.herdrdroid.herdr.Reminder
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.redactCommandText
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.ServerStore
import org.json.JSONArray
import org.json.JSONObject

/** 2.3.1: the saved "Remind me later" reminders, one for each pane, and their alarms. */
internal object Reminders {
    const val ACTION = "com.billmongan.herdrdroid.REMIND"

    /** Counts changes, so that a card that shows a reminder is drawn again. */
    var version by mutableIntStateOf(0)
        private set

    fun all(ctx: Context): List<Reminder> = runCatching {
        val a = JSONArray(AppPrefs(ctx).reminders)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Reminder(o.getString("serverId"), o.getString("paneId"), o.getString("agent"), o.getString("server"),
                o.getString("question"), o.getLong("at"), Status.valueOf(o.getString("status")), o.optString("mark"))
        }
    }.getOrDefault(emptyList())

    fun of(ctx: Context, serverId: String, paneId: String): Reminder? = all(ctx).firstOrNull { it.serverId == serverId && it.paneId == paneId }

    private fun save(ctx: Context, list: List<Reminder>) {
        AppPrefs(ctx).reminders = JSONArray(list.map {
            JSONObject().put("serverId", it.serverId).put("paneId", it.paneId).put("agent", it.agent).put("server", it.server)
                .put("question", it.question).put("at", it.at).put("status", it.status.name).put("mark", it.mark)
        }).toString()
        version++
    }

    /** Sets or replaces the pane's reminder and takes away the alert it has now. */
    fun set(ctx: Context, r: Reminder) {
        val question = if (AnswerLog.asksForSecret(r.question)) "" else redactCommandText(r.question).take(400)
        val kept = r.copy(question = question, mark = RemindLater.mark(r.question))
        synchronized(this) { save(ctx, all(ctx).filterNot { it.serverId == r.serverId && it.paneId == r.paneId } + kept) }
        Notify.withdrawWaiting(ctx, r.serverId, r.paneId)
        arm(ctx, kept)
    }

    fun cancel(ctx: Context, serverId: String, paneId: String) {
        synchronized(this) {
            val list = all(ctx)
            val gone = list.filter { it.serverId == serverId && it.paneId == paneId }
            if (gone.isEmpty()) return
            save(ctx, list - gone.toSet())
        }
        ctx.getSystemService(AlarmManager::class.java)?.cancel(intent(ctx, serverId, paneId))
    }

    /** Whether an alert for this pane stays quiet. Another question ends the reminder, and its alert comes. */
    fun quiet(ctx: Context, serverId: String, paneId: String, question: String?): Boolean {
        val r = of(ctx, serverId, paneId) ?: return false
        if (RemindLater.sameQuestion(r, question)) return System.currentTimeMillis() < r.at
        cancel(ctx, serverId, paneId)
        return false
    }

    /** A server's pane list: a question that is answered or gone gets no reminder. */
    fun seen(ctx: Context, serverId: String, panes: List<Pane>, complete: Boolean) {
        val mine = all(ctx).filter { it.serverId == serverId }
        for (r in mine) {
            val pane = panes.firstOrNull { it.id == r.paneId }
            if (pane == null && complete || pane != null && !RemindLater.stillWaiting(r, pane.status)) cancel(ctx, serverId, r.paneId)
        }
    }

    /** The alarm went off. */
    fun fire(ctx: Context, serverId: String, paneId: String) {
        val r = of(ctx, serverId, paneId) ?: return
        if (System.currentTimeMillis() < r.at - 60_000) return arm(ctx, r)
        cancel(ctx, serverId, paneId)
        if (ServerStore(ctx).all().none { it.id == serverId }) return
        Notify.reminder(ctx, r)
    }

    /** Alarms do not outlive a reboot or a forced stop, so each start of the app sets them again. */
    fun armAll(ctx: Context) = all(ctx).forEach { arm(ctx, it) }

    private fun arm(ctx: Context, r: Reminder) {
        ctx.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, intent(ctx, r.serverId, r.paneId))
    }

    private fun intent(ctx: Context, serverId: String, paneId: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0,
        Intent(ctx, ActionReceiver::class.java).setAction(ACTION)
            .setData(Uri.Builder().scheme("herdrdroid").authority("remind").appendPath(serverId).appendPath(paneId).build())
            .putExtra(Notify.EXTRA_SERVER, serverId).putExtra(Notify.EXTRA_PANE, paneId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
