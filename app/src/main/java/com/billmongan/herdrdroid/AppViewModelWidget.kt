package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.notify.AgentsWidget
import com.billmongan.herdrdroid.notify.WidgetState
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.Instant

/** 2.2.33: one server's list as the app shows it, for the home-screen widget. Only a list just read ([complete]) moves its time. */
internal fun AppViewModel.widgetSeen(serverId: String, list: List<Pane>, complete: Boolean, now: Long = System.currentTimeMillis()) {
    val label = servers.firstOrNull { it.id == serverId }?.label ?: return
    val app = getApplication<Application>()
    val prefs = AppPrefs(app)
    val before = WidgetState.read(prefs.widgetState)
    val was = before.servers[serverId]
    if (!complete && (was == null || list.isEmpty())) return
    val next = before.seen(serverId, label, list, now, read = if (complete) now else was!!.at, asks = { prose.of(serverId, it.copy(status = shownStatus(it, serverId))) != null }) { holdFor(serverId, it)?.active(Instant.now()) == true }
        .let { s -> s.copy(servers = s.servers.filterKeys { id -> servers.any { it.id == id } }) }
    val same = next.servers.keys == before.servers.keys && next.servers.getValue(serverId).same(was)
    // The same again: only the time it shows moves on, at most once a minute.
    if (same && next.servers.getValue(serverId).at - was!!.at < 60_000L) return
    prefs.widgetState = next.save()
    redrawWidget()
}

/** A server was removed: its agents leave the widget at once, also when it was the last one. */
internal fun AppViewModel.widgetForget(serverId: String) {
    val prefs = AppPrefs(getApplication())
    prefs.widgetState = WidgetState.read(prefs.widgetState).let { it.copy(servers = it.servers - serverId) }.save()
    redrawWidget()
}

internal fun AppViewModel.redrawWidget() {
    AgentsWidget.appLocked = locked
    runCatching { AgentsWidget.update(getApplication()) }
}
