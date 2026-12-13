package com.billmongan.herdrdroid.cogload

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.ExecResult
import org.json.JSONObject

internal const val COGLOAD_INSTALL_DIR = "~/.local/share/herdrdroid/plugins/cogload"
internal const val COGLOAD_INSTALL_SHELL_DIR = "\"\$HOME/.local/share/herdrdroid/plugins/cogload\""
internal val cogloadBundleFiles = listOf("cogload.py", "herdr-plugin.toml", "README.md")

internal sealed interface CogloadInstallResult {
    data class Success(val info: CogloadPluginInfo, val initialized: Boolean) : CogloadInstallResult
    data class Failure(val step: String, val message: String) : CogloadInstallResult
}

internal fun loadBundledCogloadFiles(openAsset: (String) -> ByteArray): Map<String, ByteArray> =
    cogloadBundleFiles.associateWith { name -> openAsset(name) }

internal fun cogloadInstallConfirmation(
    isUpdate: Boolean,
    serverLabel: String,
    user: String,
    installedVersion: String?,
    bundledVersion: String?,
): String {
    val target = if (serverLabel.isNotBlank()) serverLabel else "this server"
    val who = if (user.isNotBlank()) " as $user" else ""
    val action = if (isUpdate) {
        val ver = if (installedVersion != null && bundledVersion != null) {
            " (installed v$installedVersion, bundled v$bundledVersion)"
        } else ""
        "Update the Coordinator plugin on $target$who$ver?"
    } else {
        "Install and enable the Coordinator plugin on $target$who?"
    }
    return "$action\n\n" +
        "This writes only cogload.py, herdr-plugin.toml, and README.md into $COGLOAD_INSTALL_DIR, " +
        "runs `herdr plugin link --enabled` (and `herdr plugin enable` / `herdr plugin action invoke initialize --plugin $COGLOAD_PLUGIN_ID` if needed), " +
        "and verifies with `herdr plugin list --json`.\n\n" +
        "No sudo is used, nothing is deleted, and only its own plugin folder is overwritten."
}

private fun formatStepError(result: ExecResult, fallback: String): String {
    val detail = (result.err + "\n" + result.out).lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .takeLast(4)
        .joinToString(" ")
        .take(300)
    return if (detail.isNotBlank()) "$fallback (exit ${result.exit}): $detail" else "$fallback (exit ${result.exit})."
}

/**
 * Installs or updates the bundled `cogload` plugin into a fixed per-user directory over SSH, links and
 * enables it in Herdr, runs its `initialize` action if declared, and verifies with `herdr plugin list --json`.
 * Uses no sudo and never deletes anything; only overwrites files inside [COGLOAD_INSTALL_DIR].
 */
internal suspend fun installCogloadPlugin(
    herdr: Herdr,
    connection: Any,
    files: Map<String, ByteArray>,
    bundledVersion: String?,
    stillCurrent: () -> Boolean,
    onProgress: (String) -> Unit,
): CogloadInstallResult {
    fun disconnected() = CogloadInstallResult.Failure(
        "Connection",
        "The server connection changed while installing. Reconnect and retry.",
    )
    if (herdr.backend == Backend.CORE) {
        return CogloadInstallResult.Failure(
            "Backend",
            "herdr-core cannot run Herdr plugins. Switch this server to the herdr backend first.",
        )
    }
    for (name in cogloadBundleFiles) {
        val data = files[name]
        if (data == null || data.isEmpty()) {
            return CogloadInstallResult.Failure("Bundle", "Bundled plugin file $name is missing.")
        }
    }

    suspend fun exec(command: String, timeoutSeconds: Long = 20): ExecResult =
        herdr.commands?.immediate(command, timeoutSeconds, connection)
            ?: herdr.transport.execNow(command, timeoutSeconds, connection)

    suspend fun execInput(command: String, bytes: ByteArray, timeoutSeconds: Long = 30): ExecResult =
        herdr.commands?.input(command, bytes, connection)
            ?: herdr.transport.execInputNow(command, bytes, timeoutSeconds, connection)

    if (!stillCurrent()) return disconnected()
    onProgress("Creating plugin folder on server...")
    val mkdir = exec("mkdir -p $COGLOAD_INSTALL_SHELL_DIR")
    if (mkdir.exit != 0) {
        return CogloadInstallResult.Failure("Creating plugin folder", formatStepError(mkdir, "Could not create $COGLOAD_INSTALL_DIR"))
    }

    cogloadBundleFiles.forEachIndexed { index, name ->
        if (!stillCurrent()) return disconnected()
        onProgress("Uploading $name (${index + 1}/${cogloadBundleFiles.size})...")
        val tmp = "$COGLOAD_INSTALL_SHELL_DIR/.$name.tmp"
        val dest = "$COGLOAD_INSTALL_SHELL_DIR/$name"
        val chmod = if (name == "cogload.py") " && chmod 755 $dest" else ""
        val put = execInput("cat > $tmp && mv -f $tmp $dest$chmod", files.getValue(name))
        if (put.exit != 0) {
            return CogloadInstallResult.Failure("Uploading $name", formatStepError(put, "Could not upload $name"))
        }
    }

    if (!stillCurrent()) return disconnected()
    val existing = herdr.cogloadPluginInfo(connection)
    val alreadyAtTarget = existing?.installed == true &&
        existing.root?.trimEnd('/')?.endsWith("/.local/share/herdrdroid/plugins/cogload") == true

    if (!alreadyAtTarget) {
        onProgress("Linking coordinator plugin in Herdr...")
        var link = exec("${herdr.herdr} plugin link --enabled $COGLOAD_INSTALL_SHELL_DIR")
        if (link.exit != 0) {
            val combined = link.err + "\n" + link.out
            if (combined.contains("--enabled", ignoreCase = true) ||
                combined.contains("unexpected argument", ignoreCase = true)
            ) {
                link = exec("${herdr.herdr} plugin link $COGLOAD_INSTALL_SHELL_DIR")
            }
        }
        if (link.exit != 0) {
            val checkAfter = herdr.cogloadPluginInfo(connection)
            val linkedAfter = checkAfter?.installed == true &&
                checkAfter.root?.trimEnd('/')?.endsWith("/.local/share/herdrdroid/plugins/cogload") == true
            if (!linkedAfter) {
                return CogloadInstallResult.Failure("Linking plugin", formatStepError(link, "Could not link $COGLOAD_PLUGIN_ID"))
            }
        }
    }

    if (!stillCurrent()) return disconnected()
    val afterLink = herdr.cogloadPluginInfo(connection)
        ?: return CogloadInstallResult.Failure("Verifying plugin", "Could not read `herdr plugin list --json`.")
    if (!afterLink.installed) {
        return CogloadInstallResult.Failure("Linking plugin", "Herdr did not register $COGLOAD_PLUGIN_ID.")
    }
    if (!afterLink.enabled) {
        onProgress("Enabling coordinator plugin...")
        val en = exec(herdr.cmd("plugin", "enable", COGLOAD_PLUGIN_ID))
        if (en.exit != 0) {
            return CogloadInstallResult.Failure("Enabling plugin", formatStepError(en, "Could not enable $COGLOAD_PLUGIN_ID"))
        }
    }

    var initialized = false
    if (afterLink.hasInitializeAction) {
        if (!stillCurrent()) return disconnected()
        onProgress("Initializing coordinator plugin...")
        val init = exec(herdr.cmd("plugin", "action", "invoke", "initialize", "--plugin", COGLOAD_PLUGIN_ID))
        if (init.exit != 0) {
            return CogloadInstallResult.Failure("Initializing plugin", formatStepError(init, "Could not run initialize action"))
        }
        initialized = true
    }

    if (!stillCurrent()) return disconnected()
    onProgress("Verifying installation...")
    val verified = herdr.cogloadPluginInfo(connection)
    if (verified == null || !verified.installed || !verified.enabled || verified.root == null) {
        return CogloadInstallResult.Failure(
            "Verifying plugin",
            "The coordinator plugin is not listed as enabled in `herdr plugin list --json`.",
        )
    }
    if (bundledVersion != null && verified.version != null && verified.version != bundledVersion) {
        return CogloadInstallResult.Failure(
            "Verifying plugin",
            "Installed plugin version is ${verified.version} (at ${verified.root}), expected v$bundledVersion.",
        )
    }
    val ping = runCatching { herdr.cogloadEndpoint(verified.root, connection).request(CogloadCommand.Info, JSONObject()) }
    if (ping.isFailure) {
        return CogloadInstallResult.Failure(
            "Verifying plugin",
            ping.exceptionOrNull()?.message ?: "The plugin did not answer `info`.",
        )
    }
    return CogloadInstallResult.Success(verified, initialized)
}
