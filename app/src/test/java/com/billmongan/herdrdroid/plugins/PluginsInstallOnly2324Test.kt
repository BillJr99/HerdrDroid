package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ui.PluginButton
import com.billmongan.herdrdroid.ui.pluginButton
import com.billmongan.herdrdroid.ui.pluginStateText
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * hd-plugins-install-only-0101:
 * - Install replaces external copies in one journaled Python call.
 * - Server-owned approval tools are never moved/replaced and remain usable in the app.
 * - Real-Python tests in temp HOME with a fake herdr that demands a real manifest on disk:
 *   fail at each step, kill/recover at each step, occupied destination, concurrent lock,
 *   same-second unique backups, symlink parent, git through symlink, ambiguous registration, parseLook.
 */
@RunWith(RobolectricTestRunner::class)
class PluginsInstallOnly2324Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) = AskRig().run {
        a.plugins.listWorks = true
        b.plugins.listWorks = true
        try { test() } finally { close() }
    }

    private fun AskRig.until(what: String, done: () -> Boolean) {
        repeat(500) { idle(); if (done()) return; Thread.sleep(10) }
        throw AssertionError("never: $what")
    }

    private fun AskRig.check(p: AppPlugin, side: AskSide = a): PluginState {
        val job = vm.pluginChecks.check(side.server.id)
        until("checked") { job.isCompleted }
        return vm.pluginChecks.state(side.server.id, p)
    }

    private fun AskRig.runAct(p: AppPlugin, act: PluginAct, side: AskSide = a): PluginWork {
        vm.pluginChecks.run(side.server.id, p, act)
        until("done") { vm.pluginChecks.work(side.server.id, p)?.running == false }
        repeat(20) { idle(); Thread.sleep(5) }
        return checkNotNull(vm.pluginChecks.work(side.server.id, p))
    }

    // ---- UI state, confirmation, and parseLook unit tests ----

    @Test fun noManageButtonOrWordingForExternalCopiesOrDisabledOutsidePlugin() {
        val own = PluginState.Installed("1.0.0", enabled = true, own = "/home/dev/custom/approvals")
        val disabledOwn = own.copy(enabled = false)
        val theirs = PluginState.Installed(null, enabled = true, theirs = true)
        val bridgeLink = PluginState.Installed("1.0.0", enabled = true, own = AppPlugin.HERDR_BRIDGE.folder)

        for ((p, s) in listOf(
            AppPlugin.APPROVALS to own,
            AppPlugin.APPROVALS to disabledOwn,
            AppPlugin.APPROVAL_CODE to theirs,
            AppPlugin.APPROVAL_QUEUE to theirs,
            AppPlugin.HERDR_BRIDGE to bridgeLink,
        )) {
            val btn = pluginButton(p, s, null)
            assertEquals("${p.key} $s must offer Install, never Manage", PluginButton("Install", true, PluginAct.INSTALL), btn)
            val text = pluginStateText(p, s)
            assertFalse("${p.key} state text must not mention Manage: $text", "Manage" in text)
            assertFalse("${p.key} state text must not say Turn it on before: $text", "Turn it on" in text)
        }
    }

    @Test fun confirmationNamesReplacedDestinationPreservedDataAndLoopWarning() {
        val own = PluginState.Installed("1.0.0", enabled = true, own = "/home/dev/custom/approvals")
        val msg = pluginConfirmation(AppPlugin.APPROVALS, PluginAct.INSTALL, own, "Desk", "dev", "1.2.0")
        assertTrue("names replaced destination: $msg", "~/.local/share/herdrdroid/replaced/" in msg)
        assertTrue("reassures data stays: $msg", "settings" in msg.lowercase() && "requests" in msg.lowercase())
        assertFalse("no Manage mention: $msg", "Manage" in msg)

        val loopOwn = PluginState.Installed("1.0.0", enabled = true, own = "/home/dev/custom/loop")
        val loopMsg = pluginConfirmation(AppPlugin.LOOP, PluginAct.INSTALL, loopOwn, "Desk", "dev", "1.2.0")
        assertTrue("Loop install warns about ending loops: $loopMsg", "ends every loop" in loopMsg)
    }

    @Test fun parseLookAcceptsOnlyKnownStatusTokensOrSha256() {
        val p = AppPlugin.APPROVALS
        val good = p.files.joinToString("\n") { "- $it" } + "\nlook-done"
        assertNotNull(parseLook(p, good))
        val badToken = p.files.mapIndexed { i, f -> if (i == 0) "\$(id) $f" else "- $f" }.joinToString("\n") + "\nlook-done"
        assertNull("arbitrary shell token must be rejected", parseLook(p, badToken))
        val shortHex = p.files.mapIndexed { i, f -> if (i == 0) "deadbeef $f" else "- $f" }.joinToString("\n") + "\nlook-done"
        assertNull("non-64-hex token must be rejected", parseLook(p, shortHex))
    }

    // ---- Fake-server tests (app view model + AskRig) ----

    @Test fun disabledOutsidePluginInstallsDirectlyAndGitOrSharedLeftInPlace() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = false, root = "/home/dev/custom/approvals")
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, check(p), null))
        val done = runAct(p, PluginAct.INSTALL)
        assertFalse(done.text, done.failed)
        assertTrue("names replaced destination: ${done.text}", "~/.local/share/herdrdroid/replaced/approvals-" in done.text)
        val after = check(p) as PluginState.Installed
        assertTrue(after.enabled && after.own == null && !after.theirs)

        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/repo/plugins/approvals")
        a.plugins.moveFolderOutcome = "kept-git"
        check(p)
        val gitDone = runAct(p, PluginAct.INSTALL)
        assertFalse(gitDone.text, gitDone.failed)
        assertTrue(gitDone.text, "git checkout" in gitDone.text)

        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/shared-dir")
        a.plugins.moveFolderOutcome = "kept-shared"
        check(p)
        val sharedDone = runAct(p, PluginAct.INSTALL)
        assertFalse(sharedDone.text, sharedDone.failed)
        assertTrue(sharedDone.text, "holds other files" in sharedDone.text)
    }

    @Test fun serverOwnQueueProtectsBothQueueAndCodeToolAndAppStillListsAndAnswers() = rig {
        a.plugins.theirs += "user-ask-queue"
        a.plugins.serverOwn += "user-ask-queue"
        a.plugins.theirs += "user-totp"
        a.ask("Q-1")

        val qState = check(AppPlugin.APPROVAL_QUEUE) as PluginState.Installed
        val cState = check(AppPlugin.APPROVAL_CODE) as PluginState.Installed
        assertTrue(qState.serverOwn && cState.serverOwn)
        assertEquals(PluginButton("Installed", false), pluginButton(AppPlugin.APPROVAL_QUEUE, qState, null))
        assertEquals(PluginButton("Installed", false), pluginButton(AppPlugin.APPROVAL_CODE, cState, null))
        assertEquals("This server uses its own approval tool.", pluginStateText(AppPlugin.APPROVAL_QUEUE, qState))
        assertEquals("Used by this server's own approval tool.", pluginStateText(AppPlugin.APPROVAL_CODE, cState))

        // Direct Install calls on either refuse without moving anything.
        assertTrue(runAct(AppPlugin.APPROVAL_QUEUE, PluginAct.INSTALL).failed)
        assertTrue(runAct(AppPlugin.APPROVAL_CODE, PluginAct.INSTALL).failed)
        assertTrue(a.plugins.movedLinks.isEmpty())
        assertTrue("user-ask-queue" in a.plugins.theirs && "user-totp" in a.plugins.theirs)

        // Retained server tool still lists requests in the app!
        val rows = read()
        assertTrue("listed from retained server tool", rows.any { it.item.id == "Q-1" })
    }

    @Test fun secondTapTwoServersAndConnectionLostThenRetry() = rig {
        val p = AppPlugin.APPROVALS
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val first = vm.pluginChecks.run(a.server.id, p, PluginAct.INSTALL)
        assertNull("second tap ignored while running", vm.pluginChecks.run(a.server.id, p, PluginAct.INSTALL))
        gate.complete(Unit)
        until("first completes") { first?.isCompleted == true }
        assertFalse(vm.pluginChecks.work(a.server.id, p)!!.failed)

        // Two servers stay independent
        b.plugins.theirs += "user-totp"
        check(AppPlugin.APPROVAL_CODE, b)
        assertFalse(runAct(AppPlugin.APPROVAL_CODE, PluginAct.INSTALL, a).failed)
        assertTrue("server A linked", "user-totp" in a.plugins.links)
        assertTrue("server B untouched", "user-totp" in b.plugins.theirs && b.plugins.links.isEmpty())

        // Disconnect mid-install fails cleanly, then retry succeeds
        val dropGate = CompletableDeferred<Unit>()
        b.plugins.gate = dropGate
        val dropped = vm.pluginChecks.run(b.server.id, p, PluginAct.INSTALL)
        b.connection = Any()
        dropGate.complete(Unit)
        until("failed on disconnect") { dropped?.isCompleted == true }
        assertTrue(vm.pluginChecks.work(b.server.id, p)!!.failed)
        assertFalse(runAct(p, PluginAct.INSTALL, b).failed)
    }

    // ---- Real Python program tests in temp HOME with fake herdr that demands a real manifest ----

    private class RealHarness(linkedParent: Boolean = false) : AutoCloseable {
        private val temp = Files.createTempDirectory("switch-real-home").toFile()
        private val alias = File(temp, "homes")
        val home: File = if (!linkedParent) temp else {
            val real = File(temp, "real").apply { mkdirs() }
            Files.createSymbolicLink(alias.toPath(), real.toPath())
            File(alias, "user").apply { mkdirs() }
        }
        val herdrBin: File = File(home, "fake herdr")
        val stateFile: File = File(home, ".fake-herdr-state.json")
        val herdr: Herdr = Herdr(AskSide("real").ssh, herdrBin.path, Backend.TUI, null, AskSide("real"))

        init {
            herdrBin.writeText(
                """#!/usr/bin/env python3
import json, os, re, sys, time
STATE = os.path.join(os.environ["HOME"], ".fake-herdr-state.json")
def load():
    if os.path.isfile(STATE):
        with open(STATE, "r", encoding="utf-8") as f:
            return json.load(f)
    return {}
def save(d):
    with open(STATE, "w", encoding="utf-8") as f:
        json.dump(d, f)
args = sys.argv[1:]
fail_on = os.environ.get("FAKE_HERDR_FAIL_ON", "")
if args == ["plugin", "list", "--json"]:
    st = load()
    arr = [{"plugin_id": k, "plugin_root": v["root"], "enabled": v["enabled"], "version": v.get("version", "1.0.0"), "actions": [{"id": "initialize"}]} for k, v in st.items()]
    print(json.dumps({"result": {"plugins": arr}}))
    sys.exit(0)
if len(args) == 3 and args[0] == "plugin" and args[1] == "link":
    if fail_on == "link":
        sys.stderr.write("injected link failure\n"); sys.exit(1)
    if os.environ.get("FAKE_HERDR_SLOW_LINK"):
        time.sleep(float(os.environ["FAKE_HERDR_SLOW_LINK"]))
    root = args[2]
    manifest = os.path.join(root, "herdr-plugin.toml")
    if not os.path.isfile(manifest):
        sys.stderr.write(f"manifest missing at {manifest}\n"); sys.exit(1)
    text = open(manifest, "r", encoding="utf-8").read()
    m_id = re.search(r'^id\s*=\s*"([^"]+)"', text, re.M)
    m_ver = re.search(r'^version\s*=\s*"([^"]+)"', text, re.M)
    if not m_id:
        sys.stderr.write("invalid manifest\n"); sys.exit(1)
    st = load()
    st[m_id.group(1)] = {"root": root, "enabled": True, "version": m_ver.group(1) if m_ver else "1.0.0"}
    save(st)
    print("{}")
    sys.exit(0)
if len(args) == 3 and args[0] == "plugin" and args[1] in ("enable", "disable", "unlink"):
    act, pid = args[1], args[2]
    if fail_on == act:
        sys.stderr.write(f"injected {act} failure\n"); sys.exit(1)
    st = load()
    if act == "unlink":
        st.pop(pid, None)
    elif pid in st:
        st[pid]["enabled"] = (act == "enable")
    save(st)
    print("{}")
    sys.exit(0)
if len(args) == 6 and args[:5] == ["plugin", "action", "invoke", "initialize", "--plugin"]:
    if fail_on == "initialize":
        sys.stderr.write("injected init failure\n"); sys.exit(1)
    print("{}")
    sys.exit(0)
sys.stderr.write(f"unexpected args: {args}\n")
sys.exit(2)
""",
            )
            herdrBin.setExecutable(true)
        }

        fun setRegistry(entries: Map<String, Triple<String, Boolean, String>>) {
            val obj = JSONObject()
            for ((id, triple) in entries) {
                obj.put(id, JSONObject().put("root", triple.first).put("enabled", triple.second).put("version", triple.third))
            }
            stateFile.writeText(obj.toString())
        }

        fun registry(): JSONObject = if (stateFile.isFile) JSONObject(stateFile.readText()) else JSONObject()

        fun stage(plugin: AppPlugin, files: Map<String, String>): Pair<String, Map<String, String>> {
            val sid = UUID.randomUUID().toString()
            val (pe, po) = sh(PluginSwitch.prepareStageCommand(plugin, sid))
            assertEquals(po, 0, pe)
            val stageDir = File(home, ".local/share/herdrdroid/replaced/.stage-${plugin.key}-$sid")
            val hashes = LinkedHashMap<String, String>()
            for ((name, content) in files) {
                val bytes = content.toByteArray(Charsets.UTF_8)
                File(stageDir, name).writeBytes(bytes)
                hashes[name] = sha256(bytes)
            }
            return sid to hashes
        }

        fun sh(command: String, extraEnv: Map<String, String> = emptyMap()): Pair<Int, String> {
            val pb = ProcessBuilder("sh", "-c", command).redirectErrorStream(true)
            pb.environment()["HOME"] = home.path
            pb.environment().putAll(extraEnv)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            return proc.waitFor() to out.trim()
        }

        override fun close() {
            if (Files.isSymbolicLink(alias.toPath())) alias.delete()
            temp.deleteRecursively()
        }
    }

    @Test fun allShippedCopiesUpdateInPlaceAndThenHaveNothingToReplace() {
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val fixtures = File(repo, "app/src/test")
        val archive = java.util.zip.GZIPInputStream(File(fixtures, "plugin-history.json.gz").inputStream())
            .bufferedReader().use { JSONObject(it.readText()) }
        val blobs = archive.getJSONObject("files")
        val lines = archive.getJSONArray("lines")
        val isolation = File(fixtures, "plugin-home.py").readText()
        val program = shq(PluginSwitch.PYTHON_PROGRAM)
        val isolated = shq(isolation + "\n" + PluginSwitch.PYTHON_PROGRAM)
        for (p in AppPlugin.entries) {
            val copies = archive.getJSONObject("plugins").getJSONArray(p.key)
            val current = p.files.associateWith { File(repo, "${p.source}/$it").readText() }
            val version = manifestVersion(current.getValue(p.manifest))!!
            for (i in 0 until copies.length()) {
                val copy = copies.getJSONArray(i)
                val label = "${p.key} at ${copy.getString(0)}"
                val hashes = copy.getJSONObject(1)
                val old = hashes.keys().asSequence().associateWith { name ->
                    check(File(name).name == name && name != "..")
                    val hash = hashes.getString(name)
                    val refs = blobs.getJSONArray(hash)
                    val text = (0 until refs.length()).joinToString("\n") { lines.getString(refs.getInt(it)) }
                    assertEquals(label, hash, sha256(text.toByteArray()))
                    assertTrue("$label $name", ShippedPlugins.has(p, name, hash))
                    text
                }
                if (p.files.all { old[it] == current[it] }) continue
                RealHarness().use { h ->
                    val root = File(h.home, p.home).apply { mkdirs() }
                    for ((name, text) in old) File(root, name).apply { writeText(text); setExecutable(true) }
                    val bin = File(h.home, ".local/bin").apply { mkdirs() }
                    val requests = File(h.home, ".local/state/user-ask-queue").apply { mkdirs() }
                    File(requests, "requests.json").writeText("""{"requests":{"sample":{"status":"open"}}}""")
                    fun snapshot() = requests.listFiles()!!.associate { it.name to sha256(it.readBytes()) }
                    val before = snapshot()
                    for (link in p.links) {
                        val target = File(root, link.file)
                        if (target.isFile) Files.createSymbolicLink(File(bin, link.name).toPath(), target.toPath())
                    }
                    h.setRegistry(mapOf(p.id to Triple(root.path, true, old[p.manifest]?.let(::manifestVersion).orEmpty())))
                    if (p.host == PluginHost.HERMES) {
                        File(bin, "hermes").apply {
                            writeText("""#!/bin/sh
echo '[{"name":"herdr-bridge","version":"$version","status":"enabled"}]'
""")
                            setExecutable(true)
                        }
                    }
                    val env = mapOf(
                        "PATH" to "${bin.path}:/usr/local/bin:/usr/bin:/bin",
                        "HERDR_PLUGIN_STATE_DIR" to File(h.home, "state").path,
                        "HERDR_PLUGIN_CONFIG_DIR" to File(h.home, "config").path,
                    )
                    repeat(2) { pass ->
                        val (id, sums) = h.stage(p, current)
                        val cmd = PluginSwitch.switchCommand(h.herdr, p, id, sums, true, false, version, false)
                        check(program in cmd)
                        val (exit, out) = h.sh(cmd.replace(program, isolated), env)
                        assertEquals("$label $out", 0, exit)
                        val result = checkNotNull(PluginSwitch.parseResult(out)) { "$label $out" }
                        assertTrue(label, result.getBoolean("ok"))
                        if (pass == 1) assertEquals(label, "", result.getString("kept"))
                        assertEquals(label, before, snapshot())
                        for ((name, text) in current) assertEquals("$label $name", text, File(root, name).readText())
                        for (link in p.links) {
                            val slot = File(bin, link.name)
                            assertEquals(label, File(root, link.file).toPath(), Files.readSymbolicLink(slot.toPath()))
                            assertTrue(label, slot.canExecute())
                        }
                    }
                }
            }
        }
    }

    private fun approvalsFiles(version: String = "1.2.0", infoOk: Boolean = true): Map<String, String> = mapOf(
        "herdr-plugin.toml" to "id = \"herdrdroid.approvals\"\nversion = \"$version\"\n",
        "approvals.py" to "#!/usr/bin/env python3\nimport json, sys\nprint(json.dumps({\"ok\": ${if (infoOk) "True" else "False"}}))\n",
        "README.md" to "# Approvals\n",
    )

    @Test fun realSwitchMovesStandaloneFolderAndRollsBackBeforeRelinkingOnEveryFailure() = RealHarness().use { h ->
        val p = AppPlugin.APPROVALS
        val oldDir = File(h.home, "my-approvals").apply { mkdirs() }
        for ((k, v) in approvalsFiles("1.0.0")) File(oldDir, k).writeText(v)
        h.setRegistry(mapOf(p.id to Triple(oldDir.path, false, "1.0.0")))

        // 1. Fail on link -> folder restored BEFORE relink (proven because fake herdr demands herdr-plugin.toml!), old enabled=false restored!
        val (sid1, hashes1) = h.stage(p, approvalsFiles("1.2.0"))
        val (e1, o1) = h.sh(PluginSwitch.switchCommand(h.herdr, p, sid1, hashes1, update = false, keepReadme = false, bundledVersion = "1.2.0", initialize = false), mapOf("FAKE_HERDR_FAIL_ON" to "link"))
        assertEquals(1, e1)
        val r1 = checkNotNull(PluginSwitch.parseResult(o1)) { o1 }
        assertTrue("restored cleanly: $o1", r1.optBoolean("restored"))
        assertTrue("old manifest back on disk", File(oldDir, "herdr-plugin.toml").isFile)
        assertEquals(oldDir.path, h.registry().getJSONObject(p.id).getString("root"))
        assertFalse("old enabled=false preserved on rollback", h.registry().getJSONObject(p.id).getBoolean("enabled"))

        // Fail on info verification -> rolled back cleanly!
        val (sid3, hashes3) = h.stage(p, approvalsFiles("1.2.0", infoOk = false))
        val (e3, o3) = h.sh(PluginSwitch.switchCommand(h.herdr, p, sid3, hashes3, update = false, keepReadme = false, bundledVersion = "1.2.0", initialize = false))
        assertEquals(1, e3)
        assertTrue("restored after info failure: $o3", PluginSwitch.parseResult(o3)!!.optBoolean("restored"))
        assertTrue(File(oldDir, "herdr-plugin.toml").isFile)

        // Success -> old folder moved to unique replaced/ dir with where.txt & journal.json (phase=done), new copy registered!
        val (sid4, hashes4) = h.stage(p, approvalsFiles("1.2.0"))
        val (e4, o4) = h.sh(PluginSwitch.switchCommand(h.herdr, p, sid4, hashes4, update = false, keepReadme = false, bundledVersion = "1.2.0", initialize = false))
        assertEquals(o4, 0, e4)
        val r4 = checkNotNull(PluginSwitch.parseResult(o4)) { o4 }
        assertTrue(r4.optBoolean("ok"))
        assertFalse("old folder moved", oldDir.exists())
        val backupDir = File(h.home, r4.getString("kept").removePrefix("~/"))
        assertTrue(File(backupDir, "original/herdr-plugin.toml").isFile)
        assertEquals("Moved from ${oldDir.path}", File(backupDir, "where.txt").readText().trim())
        assertEquals("done", JSONObject(File(backupDir, "journal.json").readText()).getString("phase"))
    }

    @Test fun realSwitchRecoverAfterKillAndOccupiedDestinationKeepsJournal() = RealHarness().use { h ->
        val p = AppPlugin.APPROVALS
        val oldDir = File(h.home, "my-approvals").apply { mkdirs() }
        for ((k, v) in approvalsFiles("1.0.0")) File(oldDir, k).writeText(v)
        h.setRegistry(mapOf(p.id to Triple(oldDir.path, true, "1.0.0")))

        val (sid, hashes) = h.stage(p, approvalsFiles())
        val cmd = PluginSwitch.switchCommand(h.herdr, p, sid, hashes, false, false, "1.2.0", false)
        val interrupted = cmd.replace("        # ---- Phase 5:", "        os._exit(77)\n        # ---- Phase 5:")
        assertEquals(77, h.sh(interrupted).first)
        val journalFile = File(h.home, ".local/share/herdrdroid/replaced").walkTopDown().single { it.name == "journal.json" }

        // 1. If destination is occupied, recovery refuses to claim restored and keeps journal!
        oldDir.mkdirs()
        val (eOcc, oOcc) = h.sh(PluginSwitch.recoverCommand(h.herdr, p))
        assertEquals(1, eOcc)
        assertTrue("names occupied destination: $oOcc", "destination occupied" in oOcc)
        assertTrue(File(h.home, p.home + "/herdr-plugin.toml").isFile)
        assertEquals(File(h.home, p.home).path, h.registry().getJSONObject(p.id).getString("root"))
        assertEquals("rollback_incomplete", JSONObject(journalFile.readText()).getString("phase"))

        // 2. Once obstacle is cleared, recovery restores original folder BEFORE relinking and marks journal restored!
        oldDir.delete()
        val recovery = PluginSwitch.recoverCommand(h.herdr, p)
        val race = recovery.replace("            move_exclusive(dst, src)", "            os.mkdir(src)\n            move_exclusive(dst, src)")
        assertEquals(1, h.sh(race).first)
        assertTrue(oldDir.isDirectory && oldDir.list()!!.isEmpty())
        assertTrue(File(journalFile.parentFile, "original/herdr-plugin.toml").isFile)
        val pending = h.sh(recovery).second
        val token = PluginSwitch.parseResult(pending)!!.getJSONArray("failed").getJSONObject(0).getString("token")
        val (eRec, oRec) = h.sh(PluginSwitch.recoverCommand(h.herdr, p, token))
        assertTrue(journalFile.parentFile!!.listFiles()!!.any { it.name.startsWith("conflict-") })
        assertEquals(oRec, 0, eRec)
        assertTrue("old manifest restored", File(oldDir, "herdr-plugin.toml").isFile)
        assertEquals(oldDir.path, h.registry().getJSONObject(p.id).getString("root"))
        assertEquals("restored", JSONObject(journalFile.readText()).getString("phase"))
    }

    @Test fun realSwitchExclusiveLockSameSecondUniqueBackupsSymlinkParentAndGitThroughSymlink() = RealHarness().use { h ->
        val p = AppPlugin.APPROVALS

        // 1. Two switches within the same second produce two distinct backup dirs (no overwrite)!
        val dirs = mutableSetOf<String>()
        for (i in 1..2) {
            val old = File(h.home, "ext-$i").apply { mkdirs() }
            for ((k, v) in approvalsFiles("1.0.0")) File(old, k).writeText(v)
            h.setRegistry(mapOf(p.id to Triple(old.path, true, "1.0.0")))
            val (sid, hashes) = h.stage(p, approvalsFiles("1.2.0"))
            val (e, o) = h.sh(PluginSwitch.switchCommand(h.herdr, p, sid, hashes, update = false, keepReadme = false, bundledVersion = "1.2.0", initialize = false))
            assertEquals(o, 0, e)
            dirs += PluginSwitch.parseResult(o)!!.getString("kept")
        }
        assertEquals("same-second backups must have unique dirs", 2, dirs.size)

        // 2. Concurrent lock: two switches at once -> second immediately fails with code=locked!
        val (sidA, hashesA) = h.stage(p, approvalsFiles("1.2.0"))
        val (sidB, hashesB) = h.stage(p, approvalsFiles("1.2.0"))
        val cmdA = PluginSwitch.switchCommand(h.herdr, p, sidA, hashesA, update = true, keepReadme = false, bundledVersion = "1.2.0", initialize = false)
        val cmdB = PluginSwitch.switchCommand(h.herdr, p, sidB, hashesB, update = true, keepReadme = false, bundledVersion = "1.2.0", initialize = false)
        val procA = ProcessBuilder("sh", "-c", cmdA).redirectErrorStream(true).apply {
            environment()["HOME"] = h.home.path
            environment()["FAKE_HERDR_SLOW_LINK"] = "1.5"
        }.start()
        Thread.sleep(250)
        val refresh = h.sh(PluginSwitch.recoverCommand(h.herdr))
        assertEquals("refresh cannot undo a running switch", "locked", PluginSwitch.parseResult(refresh.second)?.optString("code"))
        val (eB, oB) = h.sh(cmdB)
        val eA = procA.waitFor()
        assertEquals(0, eA)
        assertEquals(1, eB)
        assertEquals("locked", PluginSwitch.parseResult(oB)?.optString("code"))

        // 3. Git checkout reached through a symlink -> is_git catches it and leaves folder untouched!
        val realRepo = File(h.home, "real-git-repo").apply { mkdirs() }
        File(realRepo, ".git").mkdirs()
        val gitSub = File(realRepo, "sub").apply { mkdirs() }
        for ((k, v) in approvalsFiles("1.0.0")) File(gitSub, k).writeText(v)
        val symRepo = File(h.home, "sym-repo").toPath()
        Files.createSymbolicLink(symRepo, realRepo.toPath())
        val viaSym = File(symRepo.toFile(), "sub")
        h.setRegistry(mapOf(p.id to Triple(viaSym.path, true, "1.0.0")))
        val (sidG, hashesG) = h.stage(p, approvalsFiles("1.2.0"))
        val (eG, oG) = h.sh(PluginSwitch.switchCommand(h.herdr, p, sidG, hashesG, update = false, keepReadme = false, bundledVersion = "1.2.0", initialize = false))
        // Parent of viaSym is a symlink, so symlink_parent refuses before touching anything!
        assertEquals(1, eG)
        assertEquals("symlink_parent", PluginSwitch.parseResult(oG)?.optString("code"))
        assertTrue("git repo untouched", File(gitSub, "herdr-plugin.toml").isFile)
    }

    @Test fun realSwitchRefusesServerOwnQueueAndVerifiesApprovalContinuity() = RealHarness().use { h ->
        val p = AppPlugin.APPROVAL_CODE
        val codeFiles = mapOf(
            "herdr-plugin.toml" to "id = \"herdrdroid.approval-code\"\nversion = \"1.1.0\"\n",
            "user-totp" to "#!/bin/sh\nif [ \"\$1\" = info ]; then echo '{\"v\":1,\"ok\":true,\"plugin_id\":\"herdrdroid.approval-code\"}'; else echo '{\"v\":1,\"code\":\"set\",\"id\":\"k1\"}'; fi\n",
            "README.md" to "# Code\n",
        )
        // Server-owned queue without info in ~/.local/bin + code tool in ~/bin -> approval-code refused!
        val ownQueue = File(h.home, ".local/bin/user-ask-queue").apply {
            parentFile.mkdirs(); writeText("#!/bin/sh\nexit 2\n"); setExecutable(true)
        }
        val oldCode = File(h.home, "bin/user-totp").apply {
            parentFile.mkdirs()
            writeText("#!/bin/sh\nif [ \"\$1\" = info ]; then echo '{\"v\":1,\"ok\":true,\"plugin_id\":\"herdrdroid.approval-code\"}'; else echo '{\"v\":1,\"code\":\"set\",\"id\":\"k1\"}'; fi\n")
            setExecutable(true)
        }
        val (sid1, hashes1) = h.stage(p, codeFiles)
        val (e1, o1) = h.sh(PluginSwitch.switchCommand(h.herdr, p, sid1, hashes1, update = false, keepReadme = false, bundledVersion = "1.1.0", initialize = false))
        assertFalse(File(h.home, ".local/share/herdrdroid/replaced/.stage-${p.key}-$sid1").exists())
        assertEquals(4, e1)
        assertEquals("server_own", PluginSwitch.parseResult(o1)?.optString("code"))
        assertTrue("code tool in ~/bin untouched", oldCode.isFile)

        // Even a matching ID cannot prove that a standalone command belongs to this app.
        ownQueue.delete()
        val (sid2, hashes2) = h.stage(p, codeFiles)
        val before = oldCode.readText()
        val result = h.sh(PluginSwitch.switchCommand(h.herdr, p, sid2, hashes2, false, false, "1.1.0", false))
        assertEquals(4, result.first)
        assertEquals(before, oldCode.readText())
        assertFalse(File(h.home, ".local/bin/user-totp").exists())
    }

    @Test fun interruptionAtEachPhaseRestoresUnchangedAndReplacedFiles() {
        for (installed in listOf(false, true)) for (step in 1..6) {
            val phase = "Phase $step:"
            RealHarness().use { h ->
                val p = AppPlugin.APPROVALS
                val dir = File(h.home, p.home)
                val original = approvalsFiles("1.0.0")
                if (installed) {
                    dir.mkdirs()
                    for ((name, content) in original) File(dir, name).writeText(content)
                    h.setRegistry(mapOf(p.id to Triple(dir.path, false, "1.0.0")))
                }
                val (sid, hashes) = h.stage(p, approvalsFiles())
                val command = PluginSwitch.switchCommand(h.herdr, p, sid, hashes, installed, false, "1.2.0", false)
                val stopped = command.replace("        # ---- $phase", "        os._exit(77)\n        # ---- $phase")
                val (exit, output) = h.sh(stopped)
                assertEquals("$phase $output", 77, exit)
                repeat(2) {
                    val (rc, msg) = h.sh(PluginSwitch.recoverCommand(h.herdr))
                    assertEquals(msg, 0, rc)
                    if (installed) {
                        for ((name, content) in original) assertEquals(phase, content, File(dir, name).readText())
                        assertFalse(h.registry().getJSONObject(p.id).getBoolean("enabled"))
                    } else {
                        assertFalse(phase, dir.exists())
                        assertFalse(phase, h.registry().has(p.id))
                    }
                }
            }
        }
    }

    @Test fun recoveryIsScopedAndSetupRunsAfterDurableCommit() = RealHarness().use { h ->
        val p = AppPlugin.APPROVALS
        val (sid, hashes) = h.stage(p, approvalsFiles())
        val base = File(h.home, ".local/share/herdrdroid/replaced")
        File(base, "loop-broken/journal.json").apply { parentFile.mkdirs(); writeText("[]") }
        val failed = h.sh(PluginSwitch.recoverCommand(h.herdr)).second
        assertFalse("Traceback" in failed)
        assertEquals("loop", PluginSwitch.parseResult(failed)!!.getJSONArray("failed").getJSONObject(0).getString("key"))
        val command = PluginSwitch.switchCommand(h.herdr, p, sid, hashes, false, false, "1.2.0", true)
        val trace = """
sync = os.fsync
def traced(fd):
    with open(os.path.join(HOME, "sync"), "a") as log:
        print(os.readlink("/proc/self/fd/" + str(fd)), file=log)
    if stat.S_ISDIR(os.fstat(fd).st_mode):
        raise OSError(errno.ENOTSUP, "directory sync unsupported")
    sync(fd)
os.fsync = traced
"""
        val (_, output) = h.sh(command.replace("def do_switch(cfg):", trace + "\ndef do_switch(cfg):"),
            mapOf("FAKE_HERDR_FAIL_ON" to "initialize"))
        assertTrue(output, "Installed, first setup did not finish" in output)
        assertTrue(File(h.home, p.home + "/herdr-plugin.toml").isFile)
        val journal = base.walkTopDown().single { it.name == "journal.json" && it.parentFile.name.startsWith("approvals-") }
        assertEquals("done", JSONObject(journal.readText()).getString("phase"))
        val synced = File(h.home, "sync").readLines()
        assertTrue(base.path in synced && File(h.home, p.home).path in synced)
        assertTrue(synced.any { it.endsWith("/approvals.py") })
    }

    @Test fun legacyCommandsMustPointToTheRegisteredShippedFileAndSurviveRollback() {
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        for (p in listOf(AppPlugin.LOOP, AppPlugin.QUESTIONS)) RealHarness(linkedParent = true).use { h ->
            val link = p.links.single()
            val dir = File(h.home, "original").apply { mkdirs() }
            val source = File(dir, link.file)
            val manifest = "id = \"${p.id}\"\nversion = \"1.0.0\"\n"
            File(dir, p.manifest).writeText(manifest)
            val shipped = File(repo, "${p.source}/${link.file}").readText()
            source.writeText(shipped)
            h.setRegistry(mapOf(p.id to Triple(dir.path, true, "1.0.0")))
            val slot = File(h.home, ".local/bin/${link.name}").apply { parentFile.mkdirs() }
            fun attempt(target: File): Pair<Int, String> {
                Files.createSymbolicLink(slot.toPath(), target.toPath())
                val (sid, hashes) = h.stage(p, mapOf(p.manifest to manifest, link.file to shipped))
                val cmd = PluginSwitch.switchCommand(h.herdr, p, sid, hashes, false, false, "1.0.0", false)
                val result = h.sh(cmd.replace("        # ---- Phase 5:", "        os._exit(77)\n        # ---- Phase 5:"))
                if (result.first == 77) assertEquals(0, h.sh(PluginSwitch.recoverCommand(h.herdr, p)).first)
                assertEquals(target.toPath(), Files.readSymbolicLink(slot.toPath()))
                assertTrue(slot.delete())
                return result
            }
            val other = File(h.home, "other")
            assertEquals(3, attempt(other).first)
            other.writeText(shipped)
            assertEquals(3, attempt(other).first)
            source.appendText("# edited")
            assertEquals(3, attempt(source).first)
            source.writeText(shipped)
            val (exit, output) = attempt(source)
            assertEquals(output, 77, exit)
            assertEquals(shipped, source.readText())
            assertTrue(h.registry().getJSONObject(p.id).getBoolean("enabled"))
        }
    }

    @Test fun retryAfterAnObstructedUpdateRelinksTheOriginalVersion() = RealHarness().use { h ->
        val p = AppPlugin.APPROVALS
        val dir = File(h.home, p.home).apply { mkdirs() }
        for ((name, data) in approvalsFiles("1.0.0")) File(dir, name).writeText(data)
        h.setRegistry(mapOf(p.id to Triple(dir.path, false, "1.0.0")))
        val (sid, hashes) = h.stage(p, approvalsFiles())
        val cmd = PluginSwitch.switchCommand(h.herdr, p, sid, hashes, true, false, "1.2.0", false)
        assertEquals(77, h.sh(cmd.replace("        # ---- Phase 5:", "        os._exit(77)\n        # ---- Phase 5:")).first)
        val manifest = File(dir, p.manifest)
        val saved = File(h.home, "saved")
        assertTrue(manifest.renameTo(saved))
        manifest.writeText("occupied")
        val recovery = PluginSwitch.recoverCommand(h.herdr, p)
        assertEquals(1, h.sh(recovery).first)
        assertTrue(manifest.delete() && saved.renameTo(manifest))
        assertEquals(0, h.sh(recovery).first)
        assertEquals("1.0.0", h.registry().getJSONObject(p.id).getString("version"))
    }

    @Test fun editedReplacementSurvivesRepeatedRecovery() = RealHarness().use { h ->
        val p = AppPlugin.APPROVALS
        val (sid, hashes) = h.stage(p, approvalsFiles())
        val cmd = PluginSwitch.switchCommand(h.herdr, p, sid, hashes, false, false, "1.2.0", false)
        assertEquals(77, h.sh(cmd.replace("        # ---- Phase 4:", "        os._exit(77)\n        # ---- Phase 4:")).first)
        val changed = File(h.home, p.home + "/README.md")
        changed.writeText("edited")
        repeat(2) {
            assertEquals(1, h.sh(PluginSwitch.recoverCommand(h.herdr)).first)
            assertEquals("edited", changed.readText())
        }
    }
}
