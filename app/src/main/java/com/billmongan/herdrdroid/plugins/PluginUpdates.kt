package com.billmongan.herdrdroid.plugins

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.warn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

/** An older copy of [plugin] on the server [server]. */
internal data class PluginUpdate(val server: String, val plugin: AppPlugin)

/** The app may offer to update it: a copy that the app put there, is turned on, and that nobody changed. */
internal fun outdated(state: PluginState): Boolean =
    state is PluginState.Installed && state.newer != null && state.enabled && state.own == null && !state.theirs && !state.changed

/** One line of the prompt. */
internal fun updateLine(plugin: AppPlugin, server: String, state: PluginState.Installed): String = "${plugin.label} on $server: " +
    (if (state.version != null && state.newer != null && state.version != state.newer) "${state.version} to ${state.newer}" else "newer copy of ${state.newer}") +
    if (plugin == AppPlugin.QUESTIONS && state.enabled) "\n$QUESTION_HOOK_NOTICE" else ""

/** 2.3.2: the plugins that are older on a server than in this app, found once for each server while the app runs. It only asks. */
internal class PluginUpdates(private val vm: AppViewModel, private val checks: PluginChecks) {
    private val looked = mutableSetOf<String>()
    private var found by mutableStateOf<List<PluginUpdate>>(emptyList())
    private val prefs get() = vm.getApplication<Application>().getSharedPreferences("plugins", Context.MODE_PRIVATE)
    /** What this app brings along. "Not now" holds until this changes. */
    private val shipped get() = "${BuildConfig.VERSION_CODE} " + AppPlugin.entries.joinToString(" ") { "${it.key}=${checks.bundled(it)}" }

    /** 2.3.5: a check of every server that the user asked for is under way. */
    var checking by mutableStateOf(false)
        private set
    /** When the last check ended in which a server answered. */
    var checkedAt by mutableStateOf(prefs.getLong("updates_checked_at", 0))
        private set
    private fun answered(server: String) = vm.serverLive(server) && AppPlugin.entries.any { p -> checks.state(server, p).let { it !is PluginState.Unknown && it !is PluginState.Checking } }
    /** The servers that the app can't look at now, by name. */
    val silent: List<String> get() = vm.servers.filterNot { answered(it.id) }.map { it.label }

    /** The servers whose every plugin was looked at, by name. */
    val asked: List<String> get() = vm.servers.filter { answered(it.id) && missed(it.id).isEmpty() }.map { it.label }
    /** A server answered, but not about these: "Board on Harbor". */
    val partly: List<String> get() = vm.servers.filter { answered(it.id) }.flatMap { s -> missed(s.id).map { "${it.label} on ${s.label}" } }
    private fun missed(server: String) = AppPlugin.entries.filter { checks.state(server, it) is PluginState.Unknown }
    /** An install, update or removal is under way on some server. */
    val working: Boolean get() = vm.servers.any { s -> AppPlugin.entries.any { checks.work(s.id, it)?.running == true } }

    /** Every plugin that the app may update now, whether or not the prompt was answered. */
    val ready: List<PluginUpdate> get() = vm.servers.filter { vm.serverLive(it.id) }.flatMap { s -> AppPlugin.entries.map { PluginUpdate(s.id, it) } }
        .filter { checks.work(it.server, it.plugin)?.running != true && outdated(checks.state(it.server, it.plugin)) }

    /** Older copies that someone changed: the app never replaces those by itself. */
    val edited: List<String> get() = vm.servers.filter { vm.serverLive(it.id) }.flatMap { s -> AppPlugin.entries.filter { p ->
        (checks.state(s.id, p) as? PluginState.Installed)?.let { it.newer != null && it.changed } == true }.map { "${it.label} on ${s.label}" } }

    /** Asks every server at once what it has. It changes nothing there. */
    fun checkAll() {
        if (checking) return
        checking = true
        vm.viewModelScope.launch {
            try {
                val got = vm.servers.map { s -> checks.check(s.id) }.awaitAll()
                if (got.any { all -> all.values.any { it !is PluginState.Unknown } }) {
                    checkedAt = System.currentTimeMillis()
                    prefs.edit().putLong("updates_checked_at", checkedAt).apply()
                }
            } finally { checking = false }
        }
    }

    /** What the prompt lists now. Something that was updated or went away since is left out. */
    val offer: List<PluginUpdate> get() = found.filter { u ->
        vm.serverLive(u.server) && vm.servers.any { it.id == u.server } && checks.work(u.server, u.plugin)?.running != true && outdated(checks.state(u.server, u.plugin))
    }

    /** Looks at [server], the first time that it is connected. One that gave no answer is asked again at its next connection. */
    suspend fun look(server: String) {
        if (server in looked) return
        val got = checks.check(server).await()
        if (got.values.all { it is PluginState.Unknown } || !looked.add(server)) return
        if (quiet().optString(server) != shipped) found = found + got.filterValues(::outdated).keys.map { PluginUpdate(server, it) }
    }

    private fun quiet() = runCatching { org.json.JSONObject(prefs.getString("updates_not_now", null) ?: "{}") }.getOrDefault(org.json.JSONObject())

    /** Quiet about the servers in the prompt until the app, or a plugin in it, is a newer one. */
    fun notNow() {
        val now = quiet().apply { found.forEach { put(it.server, shipped) } }
        prefs.edit().putString("updates_not_now", now.toString()).apply(); found = emptyList()
    }

    /** The Plugins screen, to update one by one. */
    fun choose() { found = emptyList(); vm.screen = Screen.Plugins(vm.screen) }

    /** Updates [all], the ones that the prompt showed: one after another on a server, the servers side by side. */
    fun updateAll(all: List<PluginUpdate>) {
        found = found - all.toSet()
        vm.viewModelScope.launch {
            val done = all.groupBy { it.server }.values.map { own -> async { own.count { u ->
                checks.run(u.server, u.plugin, PluginAct.UPDATE)?.let { job ->
                    job.join()
                    checks.work(u.server, u.plugin)?.let { !it.failed && it.asks.isEmpty() }
                } == true
            } } }.awaitAll().sum()
            vm.warn(if (done == all.size) "Plugins updated: $done." else "Plugins updated: $done of ${all.size}. The Plugins screen says what happened to the rest.", null, null)
        }
    }
}
