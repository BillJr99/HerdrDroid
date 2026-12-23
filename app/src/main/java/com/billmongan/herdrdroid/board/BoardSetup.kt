package com.billmongan.herdrdroid.board

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal const val BOARD_PLUGIN_ID = "herdrdroid.board"
internal const val BOARD_SETUP_FOLDER = "~/.local/share/herdrdroid/plugins/board"
/** What a board setup writes: the board plugin's own file list, from its manifest. */
internal val boardSetupFiles: List<String> get() = com.billmongan.herdrdroid.plugins.AppPlugin.BOARD.files

internal data class BoardInventory(val installed: Boolean, val root: String?)

/** 2.2.13: what board_setup.py runs. CREATE sends no argument, as 2.2.12 did. */
internal enum class BoardSetupMode(val wire: String?) { CREATE(null), ADOPT("adopt"), INITIALIZE("initialize") }

/** 2.2.13: the state of a server that has no ready board, as the Board page shows it, and its action. */
internal enum class BoardSetupKind(val label: String, val action: String?, val mode: BoardSetupMode?) {
    NO_PLUGIN("No Board plugin", "Install plugin and create board", BoardSetupMode.CREATE),
    RETRY("Board setup did not finish", "Retry Board setup", BoardSetupMode.CREATE),
    DISABLED_WITH_BOARD("Board plugin disabled", "Enable existing board", BoardSetupMode.INITIALIZE),
    PLUGIN_NO_BOARD("Plugin installed, no board", "Create board", BoardSetupMode.INITIALIZE),
    EXISTING_STORE("Existing board found", "Use existing board", BoardSetupMode.ADOPT),
    UNVERIFIED("Board data was found but could not be verified. Review it on the server.", null, null),
    CORE("This connection uses the herdr-core backend, which cannot run Herdr plugins. " +
        "Switch the server to the herdr backend in its settings to set up a board.", null, null),
    OFFLINE("Not connected. Connect to this server to check for a board.", null, null),
    CHECKING("Checking for a board…", null, null),
}

internal data class BoardProbe(
    val plugin: String, val store: String, val cards: Int?, val retry: Boolean, val setupFolder: Boolean,
)

/** The read-only reply of `board_setup.py probe`. */
internal fun parseBoardProbe(reply: JSONObject): BoardProbe {
    check(reply.opt("ok") == true) { "The server's Board state could not be read." }
    val plugin = reply.getString("plugin")
    val store = reply.getString("store")
    check(plugin in setOf("none", "disabled", "enabled")) { "Invalid Board probe." }
    check(store in setOf("none", "empty", "valid", "invalid")) { "Invalid Board probe." }
    val cards = (reply.opt("cards") as? Int)?.also { check(it >= 0) { "Invalid Board probe." } }
    return BoardProbe(plugin, store, cards, reply.opt("retry") == true, reply.opt("setup_folder") == true)
}

/** Which row and action the Board page offers for [probe]. [ownRetry]: this app's own setup left a
 *  disabled registration that a confirmed retry may re-enable. */
internal fun boardSetupKind(probe: BoardProbe, ownRetry: Boolean = false): BoardSetupKind = when {
    probe.plugin == "disabled" && (ownRetry || probe.retry && probe.setupFolder) -> BoardSetupKind.RETRY
    probe.plugin == "disabled" && probe.store == "valid" -> BoardSetupKind.DISABLED_WITH_BOARD
    probe.plugin != "none" -> BoardSetupKind.PLUGIN_NO_BOARD
    probe.retry -> BoardSetupKind.RETRY
    probe.store == "valid" -> BoardSetupKind.EXISTING_STORE
    probe.store == "invalid" -> BoardSetupKind.UNVERIFIED
    else -> BoardSetupKind.NO_PLUGIN
}

/** 2.2.13: a confirmation may run only the offer the person saw. It is current when the server still offers the
 *  same kind of setup (so the same mode and wording) over the same connection. */
internal fun boardSetupStillOffered(
    offered: BoardSetupKind, offeredConnection: Any?, current: BoardSetupKind?, currentConnection: Any?,
): Boolean = offered.mode != null && current == offered && offeredConnection != null && currentConnection === offeredConnection

/** The confirmation text for [kind] on [label] as [user]. */
internal fun boardSetupConfirmation(kind: BoardSetupKind, label: String, user: String): String = when (kind.mode) {
    BoardSetupMode.ADOPT ->
        "Install and enable the Board plugin bundled with this app for $label as $user, and use the board " +
            "already stored on that server. The plugin files go to $BOARD_SETUP_FOLDER. The existing board's " +
            "cards and history are kept as they are; nothing is overwritten or reinitialized."
    BoardSetupMode.INITIALIZE -> if (kind == BoardSetupKind.DISABLED_WITH_BOARD)
        "Enable the installed Board plugin on $label as $user and open the existing board. Cards and history are preserved."
    else
        "Enable the Board plugin already installed on $label (if it is disabled) and ask Herdr to create its " +
            "board, as $user. Existing files and boards are preserved."
    else ->
        "Install and enable the Board plugin bundled with this app for $label as $user. The plugin files go to " +
            "$BOARD_SETUP_FOLDER. Herdr creates a new board in its plugin state folder. Existing files and boards are preserved."
}

internal fun parseBoardInventory(response: JSONObject): BoardInventory {
    check(!response.has("error")) { "Invalid Board plugin inventory." }
    val plugins = response.getJSONObject("result").getJSONArray("plugins")
    var installed = false
    var enabled = false
    for (index in 0 until plugins.length()) {
        val plugin = plugins.getJSONObject(index)
        val id = plugin.get("plugin_id")
        val active = plugin.get("enabled")
        check(id is String && active is Boolean) { "Invalid Board plugin inventory." }
        if (id == BOARD_PLUGIN_ID) {
            check(!installed) { "Duplicate Board plugin inventory entries." }
            installed = true
            enabled = active
        }
    }
    val root = boardPluginRoot(response)
    check(!enabled || root != null) { "Invalid Board plugin location." }
    return BoardInventory(installed, root)
}

internal fun boardSetupBundle(asset: (String) -> ByteArray): ByteArray = JSONObject().apply {
    for (name in boardSetupFiles) {
        val data = asset(name)
        val checksum = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        put(name, JSONObject()
            .put("bytes", Base64.getEncoder().encodeToString(data))
            .put("sha256", checksum))
    }
}.toString().toByteArray(Charsets.UTF_8)

internal data class BoardSetupStatus(
    val message: String,
    val running: Boolean = false,
    val retryDisabled: Boolean = false,
)

internal class BoardSetup(
    private val current: () -> Boolean,
    private val inventory: suspend () -> BoardInventory,
    private val install: suspend () -> JSONObject,
    private val verify: suspend (String) -> Unit,
    private val pause: suspend () -> Unit = { delay(500) },
    private val allowDisabledRetry: Boolean = false,
    private val mode: BoardSetupMode = BoardSetupMode.CREATE,
) {
    suspend fun run(progress: (BoardSetupStatus) -> Unit): BoardSetupStatus {
        var step = "Checking Herdr and its plugin inventory"
        var completed = emptyList<String>()
        fun summary(result: String) = (completed + result).joinToString("\n")
        fun report() = progress(BoardSetupStatus(summary(step), running = true))
        fun checkConnection() {
            check(current()) { "The connection changed." }
        }
        return try {
            report()
            checkConnection()
            val before = inventory()
            checkConnection()
            if (mode == BoardSetupMode.INITIALIZE) {
                if (!before.installed) return BoardSetupStatus("The Board plugin is no longer registered on this server.")
            } else if (before.installed && (!allowDisabledRetry || before.root != null)) {
                return BoardSetupStatus("The Board plugin is already registered on this server.")
            }
            step = "Checking storage and installing the bundled plugin"
            report()
            val reply = install()
            checkConnection()
            val steps = linkedMapOf(
                "checking" to "Checked requirements, inventory and storage",
                "uploading" to "Copied and verified bundled plugin files",
                "linking" to "Linked and enabled the plugin",
                "initializing" to "Requested board initialization",
                "verifying" to "Verified readiness on the server",
            )
            val stopped = reply.optString("step")
            if (reply.opt("ok") != true) {
                completed = if (stopped in steps) steps.entries.takeWhile { it.key != stopped }.map { it.value }
                    else emptyList()
                val failure = when (stopped) {
                    "uploading" -> "Upload stopped"
                    "linking" -> "Link stopped"
                    "initializing" -> "Initialization stopped"
                    "verifying" -> "Readiness check stopped"
                    else -> "Requirements check stopped"
                }
                val reason = reply.string("reason")?.takeIf { it.length in 1..160 && it.none(Char::isISOControl) }
                    ?: "Setup stopped on the server."
                val rollback = reply.string("rollback")?.takeIf { it.length in 1..350 && it.none(Char::isISOControl) }
                return BoardSetupStatus(
                    summary(listOfNotNull("$failure: $reason", rollback).joinToString("\n")),
                    retryDisabled = reply.opt("retry_disabled") == true,
                )
            }
            completed = steps.values.toList()
            val installedRoot = reply.getString("root")
            check(installedRoot.startsWith("/") && (mode == BoardSetupMode.INITIALIZE ||
                installedRoot.endsWith(BOARD_SETUP_FOLDER.removePrefix("~"))))
            step = "Verifying the initialized board"
            report()
            val verified = withTimeoutOrNull(15_000) {
                repeat(12) {
                    if (it > 0) pause()
                    checkConnection()
                    try {
                        inventory().root?.takeIf { it == installedRoot }?.let { root ->
                            checkConnection()
                            verify(root)
                            checkConnection()
                            return@withTimeoutOrNull true
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        checkConnection()
                    }
                }
                false
            }
            val adopted = (reply.opt("cards") as? Int)?.takeIf { mode == BoardSetupMode.ADOPT }
            BoardSetupStatus(summary(if (verified == true) adopted?.let { "Verified the existing board ($it cards). Open Board to use it." }
                ?: "Verified the board. Open Board to use it."
                else "The board did not become ready. Check the plugin on the server."))
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            BoardSetupStatus(summary(if (current()) "$step did not complete. Check the server before trying again."
                else "$step stopped because the connection changed. Check the server for any files already created."))
        }
    }
}
