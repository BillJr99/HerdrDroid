package com.billmongan.herdrdroid.board

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal const val BOARD_PLUGIN_ID = "herdrdroid.board"
internal const val BOARD_SETUP_FOLDER = "~/.local/share/herdrdroid/plugins/board"
internal val boardSetupFiles = listOf("board.py", "herdr-plugin.toml", "README.md")

internal data class BoardInventory(val installed: Boolean, val root: String?)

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
            if (before.installed && (!allowDisabledRetry || before.root != null)) {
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
            check(installedRoot.startsWith("/") && installedRoot.endsWith(BOARD_SETUP_FOLDER.removePrefix("~")))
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
            BoardSetupStatus(summary(if (verified == true) "Verified the board. Open Board to use it."
                else "The board did not become ready. Check the plugin on the server."))
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            BoardSetupStatus(summary(if (current()) "$step did not complete. Check the server before trying again."
                else "$step stopped because the connection changed. Check the server for any files already created."))
        }
    }
}
