package com.billmongan.herdrdroid.plugins

import android.app.Application
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.discoverBoard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val allChecks = java.util.WeakHashMap<AppViewModel, PluginChecks>()

internal val AppViewModel.pluginChecks: PluginChecks
    get() = synchronized(allChecks) { allChecks.getOrPut(this) { PluginChecks(this) } }

/** What a change of a plugin is doing, or how it ended. */
internal data class PluginWork(val text: String, val running: Boolean = false, val failed: Boolean = false)

/** 2.2.33: which of the app's plugins each server has, from a look at that server, and the changes a person confirmed. */
internal class PluginChecks(private val vm: AppViewModel) {
    /** By server, so that an answer from one server is never shown for another. */
    private val states = mutableStateMapOf<String, Map<AppPlugin, PluginState>>()
    private val work = mutableStateMapOf<Pair<String, AppPlugin>, PluginWork>()
    /** Counts the looks at each server: only the newest one's answer counts. */
    private val looks = HashMap<String, Int>()
    private var versions: Map<AppPlugin, String?>? = null

    fun state(server: String, plugin: AppPlugin): PluginState = states[server]?.get(plugin) ?: PluginState.Checking
    fun work(server: String, plugin: AppPlugin): PluginWork? = work[server to plugin]
    /** The version of the copy in this app, once it has been read. */
    fun bundled(plugin: AppPlugin): String? = versions?.get(plugin)

    private fun asset(plugin: AppPlugin, name: String): ByteArray =
        vm.getApplication<Application>().assets.open("${plugin.asset}/$name").use { it.readBytes() }

    private suspend fun versions(): Map<AppPlugin, String?> = versions ?: withContext(Dispatchers.IO) {
        AppPlugin.entries.associateWith { p -> runCatching { manifestVersion(asset(p, p.manifest).toString(Charsets.UTF_8)) }.getOrNull() }
    }.also { versions = it }

    /** Looks at [server] now. */
    fun check(server: String): Deferred<Map<AppPlugin, PluginState>> {
        val look = (looks[server] ?: 0) + 1
        looks[server] = look
        fun show(all: Map<AppPlugin, PluginState>) = all.also { if (looks[server] == look) states[server] = it }
        fun unknown(why: String) = AppPlugin.entries.associateWith { PluginState.Unknown(why) }
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        show(if (connection == null) unknown(OFFLINE) else emptyMap())
        return vm.viewModelScope.async {
            if (client == null || connection == null) return@async unknown(OFFLINE)
            val got = try { client.readPlugins(connection, versions()) } catch (e: CancellationException) { throw e }
                catch (e: Exception) { unknown(e.message ?: "The check did not go through.") }
            show(if (vm.clientFor(server) === client && client.connectionIdentity === connection) got else unknown("The connection changed during the check."))
        }
    }

    /** Does [act] once, after its confirmation, and looks at the server again before it says that it worked. */
    fun run(server: String, plugin: AppPlugin, act: PluginAct) {
        val key = server to plugin
        if (work[key]?.running == true || vm.locked) return
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        if (client == null || connection == null) { work[key] = PluginWork(OFFLINE, failed = true); return }
        work[key] = PluginWork("Starting...", running = true)
        vm.viewModelScope.launch {
            val error = try {
                if (act == PluginAct.INSTALL || act == PluginAct.UPDATE) {
                    val files = withContext(Dispatchers.IO) { plugin.files.associateWith { asset(plugin, it) } }
                    val r = installPlugin(plugin, client, connection, files, versions()[plugin],
                        stillCurrent = { vm.clientFor(server) === client && client.connectionIdentity === connection },
                        onProgress = { work[key] = PluginWork(it, running = true) })
                    (r as? PluginInstallResult.Failure)?.let { "${it.step}: ${it.message}" }
                } else switchPlugin(plugin, act, client, connection)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "The server did not answer." }
            val now = check(server).await()[plugin]
            if (plugin == AppPlugin.COGLOAD) vm.cogloadSession.forgetRoot()
            if (plugin == AppPlugin.APPROVALS) vm.waiting.batch.lookAgain(server)
            if (plugin == AppPlugin.BOARD) vm.discoverBoard(server, manual = true)
            val there = now is PluginState.Installed && now.enabled
            val gone = now is PluginState.Absent || now is PluginState.Installed && plugin.host == PluginHost.HERMES && !now.enabled
            work[key] = when {
                error != null -> PluginWork(error, failed = true)
                if (act == PluginAct.REMOVE) !gone else !there -> PluginWork("The server took the command, but the check after it doesn't show the change.", failed = true)
                else -> PluginWork(when (act) {
                    PluginAct.INSTALL -> "Installed and checked."
                    PluginAct.UPDATE -> "Updated and checked."
                    PluginAct.ENABLE -> "Turned on."
                    PluginAct.REMOVE -> "Removed."
                } + if (plugin.host == PluginHost.HERMES) " Hermes loads this at its next restart." else "")
            }
        }
    }

    /** The folder of the working Approvals plugin on [server], read now. */
    suspend fun approvalsRoot(client: com.billmongan.herdrdroid.herdr.Herdr, connection: Any): String? =
        try { client.pluginInfo(AppPlugin.APPROVALS.id, connection)?.takeIf { it.installed && it.enabled }?.root }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    companion object { const val OFFLINE = "This server isn't connected." }
}
