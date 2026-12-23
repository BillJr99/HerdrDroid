package com.billmongan.herdrdroid.cogload

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginInstallResult
import com.billmongan.herdrdroid.plugins.installPlugin

internal const val COGLOAD_INSTALL_DIR = "~/.local/share/herdrdroid/plugins/cogload"
internal val cogloadBundleFiles = AppPlugin.COGLOAD.files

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
        "runs `herdr plugin link` (and `herdr plugin enable` / `herdr plugin action invoke initialize --plugin $COGLOAD_PLUGIN_ID` if needed), " +
        "and verifies with `herdr plugin list --json`.\n\n" +
        "No sudo is used, nothing is deleted, and only its own plugin folder is overwritten."
}

/** The bundled coordinator plugin through the installer that every plugin of the app uses. */
internal suspend fun installCogloadPlugin(
    herdr: Herdr,
    connection: Any,
    files: Map<String, ByteArray>,
    bundledVersion: String?,
    stillCurrent: () -> Boolean,
    onProgress: (String) -> Unit,
): PluginInstallResult = installPlugin(AppPlugin.COGLOAD, herdr, connection, files, bundledVersion, stillCurrent, onProgress)
