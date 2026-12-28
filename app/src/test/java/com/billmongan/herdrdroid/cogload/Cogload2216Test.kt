package com.billmongan.herdrdroid.cogload

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.plugins.PluginInstallResult
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class Cogload2216Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun pane(
        id: String,
        agent: String?,
        tabLabel: String = agent ?: "shell",
        title: String = tabLabel,
    ) = Pane(
        id = id,
        tabId = "tab-$id",
        workspaceId = "w1",
        agent = agent,
        status = Status.IDLE,
        title = title,
        cwd = "/work",
        tabLabel = tabLabel,
    )

    @Test fun dropdownFiltersAgentsExcludesShellsProbesAndCopilotAndFormatsLabels() {
        val claude = pane("p1", "claude", "claude")
        val codex1 = pane("p2", "codex", "codex-1")
        val codex2 = pane("p3", "codex", "codex-2")
        val shellNull = pane("p4", null, "claude", title = "bash")
        val shellEmpty = pane("p5", "", "codex", title = "zsh")
        val probe = pane("p6", "claude", "probe-1")
        val copilot = pane("p7", "copilot", "copilot")
        val copilotUpper = pane("p8", "Copilot", "review")

        val candidates = coordinatorCandidates(
            listOf(claude, codex1, codex2, shellNull, shellEmpty, probe, copilot, copilotUpper)
        )
        assertEquals(listOf(claude, codex1, codex2), candidates)
        assertEquals("Claude · claude", coordinatorOptionLabel(claude))
        assertEquals("Codex · codex-2", coordinatorOptionLabel(codex2))
        assertEquals("claude", coordinatorChoiceValue(claude, candidates))
        assertEquals("#p3", coordinatorChoiceValue(codex2, candidates))
        assertNull(coordinatorTarget(listOf(claude, copilotUpper), "review"))
    }

    @Test fun coordinatorChoiceSurvivesARenameAndNeverMatchesASibling() {
        val first = pane("p-a", "codex", "shared")
        val second = pane("p-b", "codex", "shared")
        val candidates = listOf(first, second)
        val saved = coordinatorChoiceValue(first, candidates)
        // The pane is renamed (its own label changes); the sibling keeps the old label.
        val renamed = listOf(first.copy(tabLabel = "renamed"), second)
        assertEquals(first.id, coordinatorTarget(renamed, saved)?.id)
        // A legacy label-saved choice still resolves by label while it is unique.
        assertEquals(second.id, coordinatorTarget(renamed, "shared")?.id)
    }

    @Test fun perServerPrefsIsolateServersAndMigrateLegacyOnce() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("cogload", 0).edit().clear().commit()

        CogloadPrefs.setCoordinator(app, "pi")
        CogloadPrefs.migratePerServer(app, listOf("srv-1", "srv-2"))

        assertEquals("pi", CogloadPrefs.coordinator(app, "srv-1"))
        assertEquals("pi", CogloadPrefs.coordinator(app, "srv-2"))

        CogloadPrefs.setCoordinator(app, "srv-1", "codex")
        CogloadPrefs.setCoordinator(app, "srv-2", "agy")
        assertEquals("codex", CogloadPrefs.coordinator(app, "srv-1"))
        assertEquals("agy", CogloadPrefs.coordinator(app, "srv-2"))

        // Calling migration again must never overwrite per-server selections.
        CogloadPrefs.migratePerServer(app, listOf("srv-1", "srv-2", "srv-3"))
        assertEquals("codex", CogloadPrefs.coordinator(app, "srv-1"))
        assertEquals("agy", CogloadPrefs.coordinator(app, "srv-2"))

        // Invalid names (including copilot) are refused per server.
        CogloadPrefs.setCoordinator(app, "srv-1", "copilot")
        assertEquals("codex", CogloadPrefs.coordinator(app, "srv-1"))
    }

    @Test fun bundledPluginAssetsAndVersionClassification() {
        val app = RuntimeEnvironment.getApplication()
        val files = loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }
        assertEquals(cogloadBundleFiles.toSet(), files.keys)
        files.values.forEach { assertTrue(it.isNotEmpty()) }

        val toml = files.getValue("herdr-plugin.toml").toString(Charsets.UTF_8)
        val bundledVersion = parseBundledCogloadVersion(toml)
        assertNotNull(bundledVersion)
        assertEquals("1.0.0", bundledVersion)

        val missing = CogloadPluginInfo(installed = false, enabled = false, root = null, version = null)
        val disabled = CogloadPluginInfo(installed = true, enabled = false, root = "/home/fixture/.local/share/herdrdroid/plugins/cogload", version = "1.0.0")
        val outdated = CogloadPluginInfo(installed = true, enabled = true, root = "/home/fixture/.local/share/herdrdroid/plugins/cogload", version = "0.9.0")
        val ready = CogloadPluginInfo(installed = true, enabled = true, root = "/home/fixture/.local/share/herdrdroid/plugins/cogload", version = "1.0.0")

        assertEquals(CogloadPluginStatus.NOT_CONNECTED, classifyCogloadPlugin(ready, bundledVersion, connected = false, core = false))
        assertEquals(CogloadPluginStatus.UNSUPPORTED_CORE, classifyCogloadPlugin(ready, bundledVersion, connected = true, core = true))
        assertEquals(CogloadPluginStatus.CHECKING, classifyCogloadPlugin(null, bundledVersion, connected = true, core = false))
        assertEquals(CogloadPluginStatus.NOT_INSTALLED, classifyCogloadPlugin(missing, bundledVersion, connected = true, core = false))
        assertEquals(CogloadPluginStatus.DISABLED, classifyCogloadPlugin(disabled, bundledVersion, connected = true, core = false))
        assertEquals(CogloadPluginStatus.UPDATE_AVAILABLE, classifyCogloadPlugin(outdated, bundledVersion, connected = true, core = false))
        assertEquals(CogloadPluginStatus.READY, classifyCogloadPlugin(ready, bundledVersion, connected = true, core = false))

        val listJson = JSONObject().put(
            "result",
            JSONObject().put(
                "plugins",
                JSONArray().put(
                    JSONObject()
                        .put("plugin_id", COGLOAD_PLUGIN_ID)
                        .put("enabled", true)
                        .put("plugin_root", "/opt/cogload")
                        .put("version", "1.2.3")
                        .put("actions", JSONArray().put(JSONObject().put("id", "initialize")))
                ),
            ),
        )
        val parsed = parseCogloadPluginInfo(listJson)
        assertTrue(parsed.installed)
        assertTrue(parsed.enabled)
        assertEquals("/opt/cogload", parsed.root)
        assertEquals("1.2.3", parsed.version)
        assertTrue(parsed.hasInitializeAction)
    }

    private class FakeInstallCommands(
        initialInstalled: Boolean = false,
        initialEnabled: Boolean = false,
        initialVersion: String? = null,
        initialRoot: String? = null,
        private val hasInitAction: Boolean = false,
        private val linkLeavesDisabled: Boolean = false,
        private val failLink: Boolean = false,
        private val failUploadFile: String? = null,
        private val forceVerifyMismatch: Boolean = false,
        private val infoReplyOk: Boolean = true,
    ) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fixture", Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var installed = initialInstalled
        var enabled = initialEnabled
        var version = initialVersion
        var root = initialRoot
        val commands = mutableListOf<String>()
        val uploaded = mutableMapOf<String, ByteArray>()

        fun client(backend: Backend = Backend.TUI) = Herdr(ssh, "/fixture/herdr", backend, null, this)

        override suspend fun bulk(command: String) = ExecResult(0, "", "")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            return when {
                "# plugin-look" in command -> ExecResult(0, cogloadBundleFiles.joinToString("\n") { "- $it" } + "\nlook-done", "")
                "plugin' 'list' '--json'" in command && "grep" !in command -> {
                    val plugins = JSONArray()
                    if (installed) {
                        val actions = JSONArray().apply {
                            if (hasInitAction) put(JSONObject().put("id", "initialize"))
                            put(JSONObject().put("id", "info"))
                        }
                        val ver = if (forceVerifyMismatch) "0.1.0" else (version ?: "1.0.0")
                        plugins.put(
                            JSONObject()
                                .put("plugin_id", COGLOAD_PLUGIN_ID)
                                .put("enabled", enabled)
                                .put("plugin_root", root ?: "/home/fixture/.local/share/herdrdroid/plugins/cogload")
                                .put("version", ver)
                                .put("actions", actions)
                        )
                    }
                    ExecResult(0, JSONObject().put("result", JSONObject().put("plugins", plugins)).toString(), "")
                }
                // Real herdr 0.9.5 output: any option before the path is rejected and the path is named.
                "plugin link --" in command -> ExecResult(2, "", "unknown option: " + command.substringAfterLast(' ').trim('\''))
                "plugin link " in command -> {
                    if (failLink) {
                        ExecResult(1, "", "permission denied linking plugin")
                    } else {
                        installed = true
                        enabled = !linkLeavesDisabled
                        root = "/home/fixture/.local/share/herdrdroid/plugins/cogload"
                        version = uploaded["herdr-plugin.toml"]?.toString(Charsets.UTF_8)?.let(::parseBundledCogloadVersion) ?: "1.0.0"
                        ExecResult(0, "linked", "")
                    }
                }
                "plugin' 'enable'" in command -> {
                    enabled = true
                    ExecResult(0, "enabled", "")
                }
                "action' 'invoke' 'initialize'" in command -> ExecResult(0, "initialized", "")
                else -> ExecResult(0, "", "")
            }
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            commands += command
            if (command.contains("cogload.py' info")) {
                return if (infoReplyOk) ExecResult(0, """{"ok":true,"interface_version":1}""", "")
                else ExecResult(2, """{"ok":false,"error":{"code":"bad","message":"plugin broken"}}""", "")
            }
            for (name in cogloadBundleFiles) {
                if ("/.$name.tmp" in command) {
                    if (failUploadFile == name) return ExecResult(1, "", "disk full writing $name")
                    uploaded[name] = input
                }
            }
            return ExecResult(0, "", "")
        }
    }

    @Test fun installPluginFreshSuccessNoSudoNoDeleteAndVerifies() = runBlocking {
        val fake = FakeInstallCommands()
        val app = RuntimeEnvironment.getApplication()
        val files = loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }
        val progress = mutableListOf<String>()

        val result = installCogloadPlugin(
            herdr = fake.client(),
            connection = fake.connection!!,
            files = files,
            bundledVersion = "1.0.0",
            stillCurrent = { true },
            onProgress = { progress += it },
        )

        assertTrue(result is PluginInstallResult.Success)
        val success = result as PluginInstallResult.Success
        assertTrue(success.info.installed)
        assertTrue(success.info.enabled)
        assertEquals("1.0.0", success.info.version)
        assertFalse(success.initialized)
        assertEquals(cogloadBundleFiles.toSet(), fake.uploaded.keys)
        assertTrue(progress.any { "Uploading" in it })
        assertTrue(progress.any { "Verifying" in it })
        // Safety invariant: never use sudo and never run rm/delete commands.
        fake.commands.forEach { cmd ->
            assertFalse("Unexpected sudo in $cmd", cmd.contains("sudo"))
            assertFalse("Unexpected rm in $cmd", Regex("""\brm\b""").containsMatchIn(cmd))
            assertFalse("Unexpected unlink in $cmd", "unlink" in cmd)
        }
    }

    @Test fun installPluginLinksWithoutOptionEnablesIfNeededAndInvokesInitialize() = runBlocking {
        val fake = FakeInstallCommands(hasInitAction = true, linkLeavesDisabled = true)
        val app = RuntimeEnvironment.getApplication()
        val files = loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }

        val result = installCogloadPlugin(
            herdr = fake.client(),
            connection = fake.connection!!,
            files = files,
            bundledVersion = "1.0.0",
            stillCurrent = { true },
            onProgress = {},
        )

        assertTrue(result is PluginInstallResult.Success)
        assertTrue((result as PluginInstallResult.Success).initialized)
        assertTrue(fake.commands.any { "plugin' 'enable'" in it })
        assertTrue(fake.commands.any { "action' 'invoke' 'initialize'" in it })
        assertFalse(fake.commands.any { "plugin link --" in it })
    }

    @Test fun installPluginNeverPassesOptionBeforeLinkPathAndShowsRealLinkError() = runBlocking {
        val fake = FakeInstallCommands()
        val app = RuntimeEnvironment.getApplication()
        val files = loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }
        val ok = installCogloadPlugin(fake.client(), fake.connection!!, files, "1.0.0", { true }, {})
        assertTrue(ok is PluginInstallResult.Success)
        assertTrue(fake.commands.any { Regex("plugin link [^-]").containsMatchIn(it) })
        assertFalse(fake.commands.any { "plugin link --" in it })
        val failFake = FakeInstallCommands(failLink = true)
        val bad = installCogloadPlugin(failFake.client(), failFake.connection!!, files, "1.0.0", { true }, {})
        assertTrue(bad is PluginInstallResult.Failure)
        assertTrue((bad as PluginInstallResult.Failure).message.contains("permission denied linking plugin"))
    }

    @Test fun updatePluginReplacesExistingFilesAndPreservesLink() = runBlocking {
        val fake = FakeInstallCommands(
            initialInstalled = true,
            initialEnabled = true,
            initialVersion = "1.0.0",
            initialRoot = "/home/fixture/.local/share/herdrdroid/plugins/cogload",
        )
        val app = RuntimeEnvironment.getApplication()
        val files = loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }

        val result = installCogloadPlugin(
            herdr = fake.client(),
            connection = fake.connection!!,
            files = files,
            bundledVersion = "1.0.0",
            stillCurrent = { true },
            onProgress = {},
        )

        assertTrue(result is PluginInstallResult.Success)
        assertEquals(cogloadBundleFiles.toSet(), fake.uploaded.keys)
        assertFalse(fake.commands.any { "plugin link" in it })
    }

    @Test fun installPluginReportsUploadLinkVerifyConnectionAndCoreFailures() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val files = loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }

        val coreFail = installCogloadPlugin(FakeInstallCommands().client(Backend.CORE), Any(), files, "1.0.0", { true }, {})
        assertTrue(coreFail is PluginInstallResult.Failure)
        assertTrue("herdr-core" in (coreFail as PluginInstallResult.Failure).message)

        val uploadFailFake = FakeInstallCommands(failUploadFile = "cogload.py")
        val uploadFail = installCogloadPlugin(uploadFailFake.client(), uploadFailFake.connection!!, files, "1.0.0", { true }, {})
        assertTrue(uploadFail is PluginInstallResult.Failure)
        assertTrue("disk full writing cogload.py" in (uploadFail as PluginInstallResult.Failure).message)
        assertFalse(uploadFailFake.commands.any { "plugin link" in it })

        val linkFailFake = FakeInstallCommands(failLink = true)
        val linkFail = installCogloadPlugin(linkFailFake.client(), linkFailFake.connection!!, files, "1.0.0", { true }, {})
        assertTrue(linkFail is PluginInstallResult.Failure)
        assertTrue("Linking" in (linkFail as PluginInstallResult.Failure).step)

        val mismatchFake = FakeInstallCommands(forceVerifyMismatch = true)
        val mismatch = installCogloadPlugin(mismatchFake.client(), mismatchFake.connection!!, files, "1.0.0", { true }, {})
        assertTrue(mismatch is PluginInstallResult.Failure)
        assertTrue("expected v1.0.0" in (mismatch as PluginInstallResult.Failure).message)

        var current = true
        val abortFake = FakeInstallCommands()
        val aborted = installCogloadPlugin(abortFake.client(), abortFake.connection!!, files, "1.0.0", { current.also { current = false } }, {})
        assertTrue(aborted is PluginInstallResult.Failure)
        assertTrue("changed" in (aborted as PluginInstallResult.Failure).message)
    }
}
