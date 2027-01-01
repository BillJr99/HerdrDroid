package com.billmongan.herdrdroid.plugins

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.updateNoticeLoop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** How often a long install says how long it has run. */
private const val CLOCK_MS = 30_000L

/** How long a server's answer is reused before a revisit looks at it again. */
private const val REUSE_MS = 30_000L

private val allChecks = java.util.WeakHashMap<AppViewModel, PluginChecks>()

internal val AppViewModel.pluginChecks: PluginChecks
    get() = synchronized(allChecks) { allChecks.getOrPut(this) { PluginChecks(this) } }

/** What a change of a plugin is doing, or how it ended. */
internal data class PluginWork(val text: String, val running: Boolean = false, val failed: Boolean = false,
    /** What an install found in its way, until you choose. */
    val asks: List<PluginClash> = emptyList(),
    /** What was asked for when [asks] came up. The answer goes on with it: an update stays an update. */
    val act: PluginAct = PluginAct.INSTALL, val retrySetup: Boolean = false)

/** 2.2.33: which of the app's plugins each server has, from a look at that server, and the changes a person confirmed. */
internal class PluginChecks(private val vm: AppViewModel, private val reuseMs: Long = REUSE_MS) {
    val recommendations = ServerAdvice(vm)
    /** By server, so that an answer from one server is never shown for another. */
    private val states = mutableStateMapOf<String, Map<AppPlugin, PluginState>>()
    private val work = mutableStateMapOf<Pair<String, AppPlugin>, PluginWork>()
    /** Counts the looks at each server: only the newest one's answer counts. */
    private val looks = HashMap<String, Int>()
    /** When each server last answered, by server id. A revisit inside [reuseMs] reuses it. */
    private val answeredAt = HashMap<String, Long>()
    /** Servers the user changed: their next visit looks again instead of reusing the last answer. */
    private val stale = HashSet<String>()
    private var copies: Map<AppPlugin, PluginCopy>? = null

    val updates = PluginUpdates(vm, this)

    /** 2.3.5: the dialogs of the Plugins screen, in the order they came. Only the first one shows ([com.billmongan.herdrdroid.ui.InTurn]). */
    val turns = androidx.compose.runtime.mutableStateListOf<Any>()

    /** 2.3.5: what the user unfolded or folded on the Plugins screen, by plugin key, while the app runs. */
    var unfolded by mutableStateOf(emptySet<String>())
    private var folded by mutableStateOf(emptySet<String>())
    fun fold(plugin: AppPlugin, open: Boolean) {
        if (open) { unfolded = unfolded + plugin.key; folded = folded - plugin.key } else { unfolded = unfolded - plugin.key; folded = folded + plugin.key }
    }
    /** Unfolded by the user, or because something there needs them. */
    fun unfoldedNow(plugin: AppPlugin): Boolean = plugin.key in unfolded || plugin.key !in folded && vm.servers.any { needsYou(it.id, plugin) }

    /** Something on [server] waits for the user: an update, a question, or a change that failed or runs. */
    fun needsYou(server: String, plugin: AppPlugin): Boolean {
        val s = state(server, plugin)
        val w = work(server, plugin)
        return w != null && (w.running || w.failed || w.asks.isNotEmpty()) || vm.serverLive(server) && s is PluginState.Installed && (outdated(s) || s.changed && s.newer != null)
    }

    private val prefs get() = vm.getApplication<Application>().getSharedPreferences("plugins", Context.MODE_PRIVATE)
    /** Whether a server had a plugin when it last answered, by "server|plugin". Kept on the phone: an offline server's settings stay. */
    private var seen by mutableStateOf(runCatching {
        JSONObject(prefs.getString("seen", null) ?: "{}").let { o -> o.keys().asSequence().associateWith { o.getBoolean(it) } }
    }.getOrDefault(emptyMap()))

    /**
     * The partial warning a dismissal hides, by plugin: the sorted ids of the servers that had
     * it when it was dismissed. Kept on the phone; the warning shows again when that set changes.
     */
    private var dismissedPartials by mutableStateOf<MutableMap<String, List<String>>>(runCatching {
        JSONObject(prefs.getString("partial_dismissed", null) ?: "{}").let { o ->
            o.keys().asSequence().associateWith { k ->
                o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } }
            }.toMutableMap()
        }
    }.getOrDefault(mutableMapOf()))

    /** A plugin on some live servers but not on others: the warning, unless dismissed for this same set. */
    internal data class PartialWarning(val on: List<String>, val missing: List<String>)

    /** The partial warning for [plugin], or null when every checked server agrees or it was dismissed. */
    /** The servers whose last answer had [plugin], live or not. The text never calls an offline server missing. */
    fun installedIds(plugin: AppPlugin): List<String> =
        vm.servers.filter { states[it.id]?.get(plugin) is PluginState.Installed }.map { it.id }.sorted()

    fun partialWarning(plugin: AppPlugin): PartialWarning? {
        val live = vm.servers.filter { vm.serverLive(it.id) }
        val on = live.filter { states[it.id]?.get(plugin) is PluginState.Installed }.map { it.label }.sorted()
        val missing = live.filter { states[it.id]?.get(plugin) is PluginState.Absent }.map { it.label }.sorted()
        if (on.isEmpty() || missing.isEmpty()) return null
        // An offline server keeps its last answer in the dismissed set, so losing it while away still shows.
        if (dismissedPartials[plugin.key] == installedIds(plugin)) return null
        return PartialWarning(on, missing)
    }

    /** Hides the partial warning for [plugin] until another server gains or loses it. */
    fun dismissPartial(plugin: AppPlugin) {
        // Reassigned, not mutated in place, so the screen recomposes.
        dismissedPartials = (dismissedPartials + (plugin.key to installedIds(plugin))).toMutableMap()
        prefs.edit().putString("partial_dismissed", JSONObject(dismissedPartials as Map<*, *>).toString()).apply()
    }

    /** Whether [server] had [plugin] when it last answered; null: it never did. */
    fun known(server: String, plugin: AppPlugin): Boolean? = seen["$server|${plugin.key}"]
    /** Installed on [server], and turned off there. */
    fun off(server: String, plugin: AppPlugin) = (state(server, plugin) as? PluginState.Installed)?.enabled == false

    /** Whether it is there and on; before the first answer, only switches turned on by installation count. A pause can always be ended. */
    fun has(server: String, plugin: AppPlugin): Boolean =
        !off(server, plugin) && (plugin.settings.any { !it.perServer && on(server, it) } || known(server, plugin) ?: plugin.switches.any { on(server, it) })

    private fun keep(server: String, got: Map<AppPlugin, PluginState>) {
        val now = got.mapNotNull { (p, s) -> when (s) { is PluginState.Installed -> true; is PluginState.Absent -> false; else -> null }?.let { "$server|${p.key}" to it } }
        val all = (seen + now).filterKeys { k -> vm.servers.any { k.startsWith(it.id + "|") } }
        if (all == seen) return
        seen = all
        prefs.edit().putString("seen", JSONObject(all).toString()).apply()
        vm.updateNoticeLoop()
    }

    fun state(server: String, plugin: AppPlugin): PluginState = states[server]?.get(plugin) ?: PluginState.Checking
    fun work(server: String, plugin: AppPlugin): PluginWork? = work[server to plugin]
    /** The version of the copy in this app, once it has been read. */
    fun bundled(plugin: AppPlugin): String? = copies?.get(plugin)?.version

    private fun asset(plugin: AppPlugin, name: String): ByteArray =
        vm.getApplication<Application>().assets.open("${plugin.asset}/$name").use { it.readBytes() }

    private suspend fun copies(): Map<AppPlugin, PluginCopy> = copies ?: withContext(Dispatchers.IO) {
        val shipped = runCatching { vm.getApplication<Application>().assets.open("shipped.sha256").use { it.readBytes() }.toString(Charsets.UTF_8).lines() }.getOrDefault(emptyList())
        AppPlugin.entries.associateWith { p -> runCatching {
            PluginCopy(manifestVersion(asset(p, p.manifest).toString(Charsets.UTF_8)), p.program.associateWith { sha256(asset(p, it)) },
                shipped.filter { "${p.key}/" in it }.map { it.replace("${p.key}/", "") }.toSet())
        }.getOrElse { PluginCopy(null) } }
    }.also { copies = it }

    /** Whether [setting] is on for [server]. */
    fun on(server: String, setting: PluginSetting): Boolean = when (setting) {
        PluginSetting.APPROVAL_NOTICE -> server in vm.approvalNoticeServers
        PluginSetting.COORDINATOR_ADVICE -> vm.coordinatorAdviceEnabled(server)
        PluginSetting.AUTO_ANSWER_QUESTIONS -> server in recommendations.autoAnswerQuestions
        PluginSetting.AUTO_ANSWER_APPROVALS -> server in recommendations.autoAnswerApprovals
        PluginSetting.MESSAGE_PAUSE -> CogloadPrefs.quiet(vm.getApplication())
    }

    /** Turns the settings of [plugin] on or off for [server], and gives the names of those that this changed. */
    fun turn(server: String, plugin: AppPlugin, on: Boolean): List<String> = plugin.switches.filter { on(server, it) != on }.onEach {
        when (it) {
            PluginSetting.APPROVAL_NOTICE -> vm.changeApprovalNotice(server, on)
            PluginSetting.AUTO_ANSWER_QUESTIONS, PluginSetting.AUTO_ANSWER_APPROVALS,
            PluginSetting.COORDINATOR_ADVICE, PluginSetting.MESSAGE_PAUSE -> Unit
        }
    }.map { it.label }.also { if (it.isNotEmpty()) stale.add(server) }

    private val connections = HashMap<String, java.lang.ref.WeakReference<Any>>()
    private val pending = HashMap<String, Deferred<Map<AppPlugin, PluginState>>>()
    private val labels = mutableStateMapOf<String, Map<AppPlugin, PluginState>>()

    /** Only for the label. Actions still see Checking until the server replies. */
    fun previous(server: String, plugin: AppPlugin) = labels[server]?.get(plugin)

    fun onOpen(server: String): Deferred<Map<AppPlugin, PluginState>> {
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        if (connection != null && connections[server]?.get() === connection) {
            pending[server]?.takeIf { it.isActive }?.let { return it }
            // A revisit keeps the last answer on screen. Inside the reuse window it is enough; after it,
            // look again behind it, so the page opens at once instead of showing the wait.
            if (server !in stale && !states[server].isNullOrEmpty() &&
                System.currentTimeMillis() - (answeredAt[server] ?: 0L) < reuseMs) {
                return CompletableDeferred(states[server].orEmpty())
            }
            return check(server, background = true, retryVisit = true)
        }
        // No answer yet, or the server's identity changed: look now, in front.
        return check(server, retryVisit = true)
    }

    /** An explicit check always supersedes a visit, including after an install or removal. [background] keeps the last answer on screen while it runs. */
    fun check(
        server: String,
        retainLabels: Boolean = false,
        background: Boolean = false,
        retryVisit: Boolean = false,
    ): Deferred<Map<AppPlugin, PluginState>> {
        val look = (looks[server] ?: 0) + 1
        looks[server] = look
        fun show(all: Map<AppPlugin, PluginState>) = all.also { if (looks[server] == look) states[server] = it }
        fun unknown(why: String) = AppPlugin.entries.associateWith { PluginState.Unknown(why) }
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        pending.remove(server)
        if (connection == null) connections.remove(server) else connections[server] = java.lang.ref.WeakReference(connection)
        if (retainLabels) labels[server] = states[server].orEmpty() else labels.remove(server)
        // A background look keeps the last answer on screen; a visit or an action shows the wait.
        if (!background || connection == null) show(if (connection == null) unknown(OFFLINE) else emptyMap())
        val job = vm.viewModelScope.async {
            if (client == null || connection == null) return@async unknown(OFFLINE)
            val got = try { client.readPlugins(connection, copies()) } catch (e: CancellationException) { throw e }
                catch (e: Exception) { unknown(e.message ?: "The check did not go through.") }
            val still = vm.clientFor(server) === client && client.connectionIdentity === connection
            if (looks[server] == look) {
                pending.remove(server)
                labels.remove(server)
                // A replacement connection can stay live throughout, so the screen's live flag never changes.
                // Repeat only the inventory read, once. Never replay an action or revive a superseded visit.
                if (!still && retryVisit && vm.serverLive(server) && vm.clientFor(server)?.connectionIdentity != null) {
                    return@async check(server).await()
                }
                if (still) {
                    keep(server, got)
                    answeredAt[server] = System.currentTimeMillis()
                    stale.remove(server)
                    if (got[AppPlugin.ADVICE] is PluginState.Installed && work(server, AppPlugin.ADVICE)?.running != true)
                        recommendations.refresh(server, true)
                }
            }
            show(if (still) got else unknown("The connection changed during the check."))
        }
        if (job.isActive) pending[server] = job
        return job
    }

    /** Keep mine: nothing of the user's is written to. An edited README is no reason to leave the plugin out. */
    fun keepMine(server: String, plugin: AppPlugin) {
        val key = server to plugin
        val asked = work[key] ?: return
        val asks = asked.asks.ifEmpty { return }
        if (asks.all { it.file == "README.md" }) { run(server, plugin, asked.act, keepReadme = true); return }
        val root = asks.firstNotNullOfOrNull { it.root }
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        val script = plugin.answersInfo
        if (root == null || script == null || client == null || connection == null) {
            work[key] = PluginWork("Your files stay as they are, and nothing was installed. The app runs only its own files for this plugin, so it doesn't work here until you choose Replace.")
            return
        }
        work[key] = PluginWork("Checking your copy...", running = true)
        vm.viewModelScope.launch {
            val error = try { client.callPlugin(root, script, "info", JSONObject(), connection, plugin.label).let { r -> if (r.opt("ok") == true) null else r.optJSONObject("error")?.optString("message").orEmpty() } }
                catch (e: CancellationException) { throw e } catch (e: Exception) { e.message.orEmpty() }
            check(server).await()
            work[key] = if (error == null) PluginWork("Your copy stays, and the app uses it.") else PluginWork("Your copy stays as it is, but it doesn't work with the app. $error", failed = true)
        }
    }

    // ---- 2.3.4: what a plugin needs from the server's package manager ----

    private val needs = mutableStateMapOf<Pair<String, AppPlugin>, NeedsStep>()
    /** Servers where the app installs system software now: one at a time on each. */
    private val busy = HashSet<String>()
    /** What the dialog about [plugin]'s missing software shows; null: there is none. */
    fun needsStep(server: String, plugin: AppPlugin): NeedsStep? = needs[server to plugin].takeIf { !vm.locked }
    fun closeNeeds(server: String, plugin: AppPlugin) { needs.remove(server to plugin) }

    /** Every server that was looked at has what [plugin] needs, so there is nothing to say about it. */
    fun needsMet(plugin: AppPlugin): Boolean = vm.servers.map { previous(it.id, plugin) ?: state(it.id, plugin) }
        .filter { it is PluginState.Installed || it is PluginState.Absent }.let { all -> all.isNotEmpty() && all.none { it is PluginState.Absent && it.missing != null } }

    /** Looks again at [server], and then asks about what is missing there. It changes nothing on the server. */
    fun askNeeds(server: String, plugin: AppPlugin): Job? {
        val key = server to plugin
        val s = vm.servers.firstOrNull { it.id == server } ?: return null
        if (work[key]?.running == true || vm.locked) return null
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        if (client == null || connection == null) { work[key] = PluginWork(OFFLINE, failed = true); return null }
        needs.remove(key)
        work[key] = PluginWork("Looking at what is missing...", running = true)
        return vm.viewModelScope.launch {
            val now = check(server).await()[plugin]
            val lacks = (now as? PluginState.Absent)?.lacks.orEmpty()
            val step = if (lacks.isEmpty()) null else try { client.lookForNeeds(lacks, s.label, connection) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            // Without Python the server could not say whether it has a board already.
            if (plugin == AppPlugin.BOARD && now is PluginState.Absent && now.missing == null) vm.discoverBoard(server, manual = true)?.join()
            work.remove(key)
            when {
                now is PluginState.Absent && now.missing == null -> needs[key] = NeedsStep.Ready
                now is PluginState.Installed || now is PluginState.Absent && lacks.isEmpty() -> Unit
                step == null -> work[key] = PluginWork("The server did not say how to install what is missing. Tap ${if (now is PluginState.Unknown) "Retry" else "Install"} to look again.", failed = true)
                else -> needs[key] = if (step is NeedsStep.Ask && plugin == AppPlugin.BOARD) step.copy(board = vm.boardSetupRow(s).kind) else step
            }
        }
    }

    /** Installs what the open question names, looks at the server, and goes on with the plugin. It never runs a second time by itself. */
    fun installNeeds(server: String, plugin: AppPlugin): Job? {
        val key = server to plugin
        val ask = needsStep(server, plugin) as? NeedsStep.Ask ?: return null
        val s = vm.servers.firstOrNull { it.id == server } ?: return null
        if (work[key]?.running == true) return null
        needs.remove(key)
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        if (client == null || connection == null) { work[key] = PluginWork(OFFLINE, failed = true); return null }
        if (!busy.add(server)) { work[key] = PluginWork("The app is installing other software on ${s.label}. Wait for that, then tap Install again.", failed = true); return null }
        val names = ask.plan.packages.joinToString(" and ")
        work[key] = PluginWork("Installing $names on ${s.label}. This can take some minutes.", running = true)
        return vm.viewModelScope.launch {
            val result = try {
                val clock = launch {
                    var passed = 0
                    while (true) { delay(CLOCK_MS); passed += 30; work[key] = PluginWork("Installing $names on ${s.label}. ${if (passed < 120) "$passed seconds" else "${passed / 60} minutes"} so far.", running = true) }
                }
                try { client.installNeeds(ask.plan, s.label, connection) } finally { clock.cancel() }
            } finally { busy.remove(server) }
            if (result is NeedsResult.Refused) { work.remove(key); needs[key] = result.step; return@launch }
            val now = if (result is NeedsResult.Unknown) null else { work[key] = PluginWork("Checking the server...", running = true); check(server).await()[plugin] }
            val end = result as? NeedsResult.Ended
            val lacks = (now as? PluginState.Absent)?.lacks.orEmpty()
            when {
                now is PluginState.Installed -> work.remove(key)
                now is PluginState.Absent && now.missing == null -> goOn(s, plugin, ask.board)
                now !is PluginState.Absent -> {
                    work[key] = PluginWork("It is not known whether $names was installed on ${s.label}: the server did not answer.", failed = true)
                    needs[key] = NeedsStep.ByHand("The connection to ${s.label} broke, or the time was up. It is not known whether $names was installed, and it may still be running. The app does not run it again by itself. Tap Check again when the server is connected.")
                }
                else -> work[key] = PluginWork(end?.error ?: if (PluginNeed.PYTHON_USR in lacks && end?.python != null && end.python != "/usr/bin/python3")
                    "The package put Python at ${end.python}, and this plugin needs it at /usr/bin/python3. The plugin was not installed."
                    else "The package manager finished, but the server still lacks something. ${now.missing}", failed = true)
            }
        }
    }

    /** The plugin's own install, which the same question named. The Board's setup goes on only when it still offers what was shown. */
    private suspend fun goOn(server: Server, plugin: AppPlugin, board: BoardSetupKind?) {
        val key = server.id to plugin
        work.remove(key)
        if (plugin != AppPlugin.BOARD) { start(server.id, plugin, PluginAct.INSTALL); return }
        vm.discoverBoard(server.id, manual = true)?.join()
        val row = vm.boardSetupRow(server)
        if (row.actionable && row.kind == board) vm.confirmBoardSetup(row) else if (row.actionable) needs[key] = NeedsStep.Ready
        // Behind the app's lock, or in the background, the Board is not set up.
        else work[key] = PluginWork("What the Board needs is there now. Tap Install to go on.")
    }

    /** Does [act] once, after its confirmation, and looks at the server again before it says that it worked. [agreed]: what you let it replace. Null: it did not start. */
    fun run(server: String, plugin: AppPlugin, act: PluginAct, agreed: Set<String> = emptySet(), keepReadme: Boolean = false): Job? =
        if (vm.locked) null else start(server, plugin, act, agreed, keepReadme)

    /** [run], also behind the app's lock: the phone may lock itself during an install that you said yes to. */
    private fun start(server: String, plugin: AppPlugin, act: PluginAct, agreed: Set<String> = emptySet(), keepReadme: Boolean = false): Job? {
        val key = server to plugin
        if (work[key]?.running == true) return null
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        if (client == null || connection == null) { work[key] = PluginWork(OFFLINE, failed = true); return null }
        val current = if (plugin == AppPlugin.LOOP) vm.loopGuard(server, client, connection)
            else ({ vm.clientFor(server) === client && client.connectionIdentity === connection })
        val had = state(server, plugin) as? PluginState.Installed
        work[key] = PluginWork("Starting...", running = true)
        return vm.viewModelScope.launch {
            var kept: String? = null
            var note: String? = null
            var retrySetup = false
            val error = try {
                if (act == PluginAct.INSTALL || act == PluginAct.UPDATE) {
                    val files = withContext(Dispatchers.IO) { plugin.files.associateWith { asset(plugin, it) } }
                    val r = installPlugin(plugin, client, connection, files, copies()[plugin]?.version,
                        stillCurrent = current,
                        onProgress = { work[key] = PluginWork(it, running = true) }, had = had,
                        agreed = agreed, keepReadme = keepReadme, update = act == PluginAct.UPDATE)
                    if (r is PluginInstallResult.Asks) {
                        work[key] = PluginWork("Nothing was changed yet. Something of your own is in the way. Choose on the Plugins screen what stays.", asks = r.clashes, act = act)
                        return@launch
                    }
                    retrySetup = r is PluginInstallResult.Failure && r.step == "Initializing plugin"
                    kept = (r as? PluginInstallResult.Success)?.kept
                    note = (r as? PluginInstallResult.Success)?.note
                    (r as? PluginInstallResult.Failure)?.let { "${it.step}: ${it.message}" }
                } else switchPlugin(plugin, act, client, connection, if (plugin == AppPlugin.LOOP) current else ({ true }))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "The server did not answer." }
            val now = check(server).await()[plugin]
            if (plugin == AppPlugin.COGLOAD) vm.cogloadSession.forgetRoot()
            if (plugin == AppPlugin.APPROVALS) vm.waiting.batch.lookAgain(server)
            if (plugin == AppPlugin.BOARD) vm.discoverBoard(server, manual = true)
            if (plugin == AppPlugin.APPROVAL_CODE) vm.waiting.code.refresh(server)
            // A server without a queue is asked once on each connection, so it is asked anew.
            if (plugin == AppPlugin.APPROVAL_QUEUE) vm.waiting.forget(server)
            val there = now is PluginState.Installed && now.enabled && !now.theirs && now.own == null
            if (plugin == AppPlugin.LOOP && there && error == null) vm.loopClient.refresh(server, force = true)
            if (plugin == AppPlugin.ADVICE) recommendations.refresh(server, true, if (there && error == null && act != PluginAct.REMOVE) "start" else "info")
            val gone = now is PluginState.Absent || now is PluginState.Installed && now.theirs || now is PluginState.Installed && plugin.host == PluginHost.HERMES && !now.enabled
            val verified = when (act) {
                PluginAct.REMOVE -> gone
                PluginAct.DISABLE -> now is PluginState.Installed && !now.enabled
                PluginAct.UPDATE -> now is PluginState.Installed && !now.theirs && now.own == null
                else -> there
            }
            work[key] = when {
                error != null -> PluginWork(error, failed = true, retrySetup = retrySetup)
                !verified -> PluginWork("The server took the command, but the check after it doesn't show the change.", failed = true)
                // A remove hides the settings but keeps their values, so installing again restores them.
                else -> PluginWork(when (act) {
                    PluginAct.INSTALL -> listOfNotNull("Installed and checked.", note).joinToString(" ")
                    PluginAct.UPDATE -> listOfNotNull("Updated and checked.", note).joinToString(" ")
                    PluginAct.ENABLE -> "Turned on."
                    PluginAct.DISABLE -> "Turned off."
                    PluginAct.REMOVE -> "Removed." + if (plugin.keeps.isEmpty()) "" else " ${plugin.keeps} is still on the server."
                } + kept?.let { " Your old files are in $it." }.orEmpty() + (when (act) {
                    PluginAct.INSTALL -> turn(server, plugin, true).joinToString("") { " Turned on: $it." }
                    else -> ""
                }) + if (plugin.host == PluginHost.HERMES) " Hermes loads this at its next restart." else "")
            }
            // Only your own Install opens the setup, and only on a server that has no code yet.
            if (plugin == AppPlugin.APPROVAL_CODE && (act == PluginAct.INSTALL || had?.theirs == true) && error == null && there)
                vm.servers.firstOrNull { it.id == server }?.let { vm.waiting.code.offer(it) }
        }
    }

    fun recover(server: String, plugin: AppPlugin, token: String) {
        val key = server to plugin
        if (vm.locked || work[key]?.running == true || (state(server, plugin) as? PluginState.Unknown)?.recoveryToken != token) return
        val client = vm.clientFor(server) ?: return
        val connection = client.connectionIdentity ?: return
        work[key] = PluginWork("Restoring the previous installation...", running = true)
        vm.viewModelScope.launch {
            try {
                val result = client.now(PluginSwitch.recoverCommand(client, plugin, token), connection, 60)
                val now = check(server).await()[plugin]
                work[key] = if (result.exit == 0 && now !is PluginState.Unknown && now != null)
                    PluginWork("Restored the previous installation.")
                else PluginWork("Could not restore the previous installation. Check the files listed here.", failed = true)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { work[key] = PluginWork(OFFLINE, failed = true) }
        }
    }

    /** Removes the manifest's leftover paths on [server] after an uninstall, and says what is left. */
    fun leftovers(server: String, plugin: AppPlugin) {
        val key = server to plugin
        if (work[key]?.running == true || vm.locked) return
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity?.takeIf { vm.serverLive(server) }
        if (client == null || connection == null) { work[key] = PluginWork(OFFLINE, failed = true); return }
        val current = if (plugin == AppPlugin.LOOP) vm.loopGuard(server, client, connection)
            else ({ vm.clientFor(server) === client && client.connectionIdentity === connection })
        work[key] = PluginWork("Checking the server first...", running = true)
        vm.viewModelScope.launch {
            // The last look can be old: look now, and stop if the plugin is back or the read fails.
            val fresh = try { check(server).await()[plugin] }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { work[key] = PluginWork("The leftovers could not be removed: the server did not answer.", failed = true); return@launch }
            if (fresh is PluginState.Installed) {
                work[key] = PluginWork("Still installed there: remove the plugin first.", failed = true); return@launch
            }
            if (fresh !is PluginState.Absent) {
                work[key] = PluginWork("The leftovers could not be removed: the server did not answer.", failed = true); return@launch
            }
            work[key] = PluginWork("Removing leftovers...", running = true)
            val result = try {
                removeLeftovers(plugin, client, connection,
                    stillCurrent = current,
                    onProgress = { work[key] = PluginWork(it, running = true) })
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            check(server)
            work[key] = when {
                result == null -> PluginWork("The leftovers could not be removed: the server did not answer.", failed = true)
                result.failure != null -> PluginWork(result.failure, failed = true)
                result.kept.isNotEmpty() && result.removed.isEmpty() ->
                    PluginWork("Nothing removed. Still there: ${result.kept.joinToString(", ")}.", failed = true)
                result.kept.isNotEmpty() ->
                    PluginWork("Removed leftovers: ${result.removed.joinToString(", ")}. Still there: ${result.kept.joinToString(", ")}." +
                        if (result.leftAlone.isEmpty()) "" else " Left alone: ${result.leftAlone.joinToString(", ")}.")
                result.removed.isEmpty() && result.leftAlone.isEmpty() ->
                    PluginWork("Nothing to remove: the manifest lists no leftover paths.")
                result.removed.isEmpty() ->
                    PluginWork("Left alone: ${result.leftAlone.joinToString(", ")} (a link, left alone).")
                result.leftAlone.isEmpty() -> PluginWork("Removed leftovers: ${result.removed.joinToString(", ")}.")
                else -> PluginWork("Removed leftovers: ${result.removed.joinToString(", ")}. Left alone: ${result.leftAlone.joinToString(", ")}.")
            }
        }
    }

    /** The folder of the working Approvals plugin on [server], read now. */
    suspend fun approvalsRoot(client: com.billmongan.herdrdroid.herdr.Herdr, connection: Any): String? =
        try { client.pluginInfo(AppPlugin.APPROVALS.id, connection)?.takeIf { it.installed && it.enabled }?.root }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    companion object { const val OFFLINE = "This server isn't connected." }
}
