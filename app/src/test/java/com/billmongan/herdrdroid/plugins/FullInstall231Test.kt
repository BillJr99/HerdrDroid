package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.3.1: the app's install against a real shell and real files in a made-up home, with small stand-ins for herdr and hermes. */
@RunWith(RobolectricTestRunner::class)
class FullInstall231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
    /** The Board has its own installer with its own tests. */
    private val all = AppPlugin.entries - AppPlugin.BOARD

    private inner class Computer : Herdr.Commands {
        val home: File = Files.createTempDirectory("full-install").toFile()
        private val bin = File(home, "programs").apply { mkdirs() }
        override val connection: Any = Any()
        /** Runs before the next command with this mark. */
        var before: Pair<String, () -> Unit>? = null
        var loopState = File(home, "loop-state")
        val herdr = Herdr(HerdrSsh("127.0.0.1", 2, "fixture", Credentials(null, null), null, { null }), "$bin/herdr", Backend.TUI, null, this)

        init { for ((name, text) in listOf("herdr" to HERDR, "hermes" to HERMES)) File(bin, name).apply { writeText(text); setExecutable(true) } }

        private fun sh(command: String, input: ByteArray): ExecResult {
            before?.let { (mark, act) -> if (mark in command) { before = null; act() } }
            val err = File(home, ".err")
            val p = ProcessBuilder("sh", "-c", command).directory(home).redirectError(err).apply { environment().let { it["HOME"] = home.path; if ("loop.py" in command || command.endsWith(" - shutdown")) it["HERDR_PLUGIN_STATE_DIR"] = loopState.path; it["PATH"] = "$bin:" + it["PATH"] } }.start()
            p.outputStream.use { runCatching { it.write(input) } }
            val out = p.inputStream.bufferedReader().readText()
            check(p.waitFor(60, TimeUnit.SECONDS))
            return ExecResult(p.exitValue(), out, err.readText().also { err.delete() })
        }
        override suspend fun bulk(command: String) = sh(command, ByteArray(0))
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = sh(command, ByteArray(0))
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            // The service uses the account directory even when HOME points to the fixture.
            if (command.endsWith(" stop") && "advice.py" in command) {
                val start = "import hashlib, json, os, sys"
                check(start in command)
                return sh(command.replaceFirst(start, """$start
import os, pwd, types
pwd.getpwuid = lambda uid: types.SimpleNamespace(pw_dir=os.environ["HOME"])"""), input)
            }
            return sh(command, input)
        }

        fun files(p: AppPlugin) = p.files.associateWith { File(repo, "${p.source}/$it").readBytes() }
        suspend fun install(p: AppPlugin, agreed: Set<String> = emptySet(), had: PluginState.Installed? = null, files: Map<String, ByteArray> = files(p)) =
            installPlugin(p, herdr, connection, files, manifestVersion(files.getValue(p.manifest).toString(Charsets.UTF_8)), { true }, {}, had, agreed)
        suspend fun state(p: AppPlugin) = herdr.readPlugins(connection, emptyMap()).getValue(p)
        fun state(): JSONObject = File(home, "herdr.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) } ?: JSONObject()
        fun at(p: AppPlugin, name: String) = File(home, "${p.home}/$name")
        /** Every file and link under the home, but not the stand-ins and what they keep. */
        fun tree(): Map<String, String> = home.walkTopDown().onEnter { it != bin && it != File(home, ".local/share/herdrdroid/replaced") }.filter { (it.isFile || Files.isSymbolicLink(it.toPath())) && it.name !in setOf("herdr.json", "hermes.json", ".err") }
            .associate { it.relativeTo(home).path to if (Files.isSymbolicLink(it.toPath())) "-> " + Files.readSymbolicLink(it.toPath()) else sha256(it.readBytes()) }
    }

    private fun on(test: suspend Computer.() -> Unit) = Computer().run { try { runBlocking { test(this@run) } } finally { home.deleteRecursively() } }
    private fun PluginInstallResult.ok() = assertTrue("$this", this is PluginInstallResult.Success)

    @Test fun bridgeInstallAndUpdateLeaveTheServiceAndSystemPackagesAlone() = on {
        val bin = File(home, "programs")
        val calls = File(home, "calls")
        val hermes = File(bin, "hermes")
        check(hermes.renameTo(File(bin, "hermes-fixture")))
        for (name in listOf("hermes", "sudo", "curl", "wget", "pip", "pip3", "systemctl")) {
            val action = if (name == "hermes") "exec \"\$HOME/programs/hermes-fixture\" \"\$@\"" else "exit 1"
            File(bin, name).apply {
                writeText("#!/bin/sh\necho \"$name \$1 \$2\" >> \"\$HOME/calls\"\n$action\n")
                check(setExecutable(true))
            }
        }
        val bridge = AppPlugin.HERDR_BRIDGE
        install(bridge).ok()
        install(bridge, had = PluginState.Installed("1.0.0", true)).ok()
        val seen = calls.readLines()
        assertEquals(2, seen.count { it == "hermes plugins validate" })
        assertTrue("hermes plugins enable" in seen)
        assertEquals(setOf("hermes plugins list", "hermes plugins validate", "hermes plugins enable"), seen.toSet())
    }

    @Test fun questionsInstallUpdatePowerAndRemoveUseOnlyTheTemporaryHome() = on {
        val p = AppPlugin.QUESTIONS
        val settings = File(home, ".claude/settings.json")
        fun active() = settings.readText().contains("AskUserQuestion")
        install(p).ok()
        assertTrue(active())
        assertTrue((state(p) as PluginState.Installed).queueing.orEmpty().startsWith("on"))
        assertNull(switchPlugin(p, PluginAct.DISABLE, herdr, connection))
        assertFalse(active())
        assertNull(switchPlugin(p, PluginAct.ENABLE, herdr, connection))
        assertTrue(active())
        settings.writeText("{}")
        val bundle = files(p)
        installPlugin(p, herdr, connection, bundle, manifestVersion(bundle.getValue(p.manifest).toString(Charsets.UTF_8)),
            { true }, {}, state(p) as PluginState.Installed, emptySet(), update = true).ok()
        assertTrue(active())
        assertNull(switchPlugin(p, PluginAct.REMOVE, herdr, connection))
        assertFalse(active())
    }

    @Test fun brokenQuestionSettingsNeverReachThePhone() = on {
        val settings = File(home, ".claude/settings.json")
        settings.parentFile!!.mkdirs()
        settings.writeText("{invalid-example")
        val r = install(AppPlugin.QUESTIONS) as PluginInstallResult.Failure
        assertEquals("{invalid-example", settings.readText())
        assertTrue("PreToolUse" in r.message)
        assertFalse("invalid-example" in r.message)
    }

    @Test fun eachInstallsFromNothingTwiceTheSameAndRemovesItsFiles() {
        for (p in all) on {
            assertTrue("${p.key} ${state(p)}", state(p) == PluginState.Absent(less = (state(p) as PluginState.Absent).less))
            install(p).ok()
            val state = state(p) as PluginState.Installed
            assertTrue("${p.key} $state", state.enabled && state.own == null && !state.theirs)
            val tree = tree()
            for (name in p.files) assertEquals(p.key, sha256(files(p).getValue(name)), tree["${p.home}/$name"])
            assertEquals(p.key, p.files.size + p.links.size + (if (p == AppPlugin.QUESTIONS) 1 else 0), tree.size)
            val times = p.files.associateWith { at(p, it).lastModified() }
            Thread.sleep(20)
            install(p).ok()
            assertEquals("${p.key}: a second install changes nothing", tree, tree())
            assertEquals(times, p.files.associateWith { at(p, it).lastModified() })
            if (p == AppPlugin.HERMES_TELEGRAM) assertEquals("one tab", 1, state().getJSONArray("panes").length())
            val key = File(home, ".local/state/user-totp/state.json").apply { parentFile!!.mkdirs(); writeText("{}") }
            assertNull(p.key, switchPlugin(p, PluginAct.REMOVE, herdr, connection))
            val kept = setOf(key.relativeTo(home).path)
            val expected = if (p == AppPlugin.ADVICE) kept + ".local/state/herdr-advice/lock" else kept
            val remaining = if (p == AppPlugin.LOOP) expected + setOf("loop-state/lock", "loop-state/state.lock", "loop-state/shutdown.json") else expected
            if (p == AppPlugin.QUESTIONS) {
                val backup = tree().keys.single { it.startsWith(".claude/settings.json.questions-") && it.endsWith(".bak") }
                assertEquals(remaining + setOf(".claude/settings.json", backup), tree().keys)
                assertFalse(File(home, ".claude/settings.json").readText().contains("AskUserQuestion"))
            } else assertEquals("${p.key}: only data is left", remaining, tree().keys)
            assertTrue(key.exists() && !at(p, "").exists())
            if (p == AppPlugin.HERMES_TELEGRAM) assertEquals("its tab is closed", 0, state().getJSONArray("panes").length())
            assertTrue(p.key, state(p) is PluginState.Absent || !(state(p) as PluginState.Installed).enabled)
        }
    }

    @Test fun whatTheUserEditedIsAskedAboutAndKeptBesideTheNewOne() {
        for (p in all) on {
            install(p).ok()
            val name = p.program.first()
            at(p, name).appendText("\n# mine\n")
            val mine = at(p, name).readText(); val tree = tree()
            val asks = (install(p) as PluginInstallResult.Asks).clashes
            assertEquals(p.key, listOf(name), asks.map { it.file })
            assertEquals("${p.key}: nothing is written before the answer", tree, tree())
            val done = install(p, asks.map { it.id }.toSet())
            if (p in listOf(AppPlugin.APPROVAL_CODE, AppPlugin.APPROVAL_QUEUE) && p.links.any { it.file == name }) {
                assertTrue(done is PluginInstallResult.Failure)
                assertEquals(tree, tree())
                return@on
            }
            done.ok()
            val kept = File(home, (done as PluginInstallResult.Success).kept!!.removePrefix("~/"))
            assertEquals(mine, File(kept, name).readText())
            assertEquals(sha256(files(p).getValue(name)), sha256(at(p, name).readBytes()))
            at(p, name).appendText("\n# again\n")
            val removal = switchPlugin(p, PluginAct.REMOVE, herdr, connection)
            if (p == AppPlugin.ADVICE) {
                assertEquals(PLUGIN_CHANGED, removal)
                assertTrue(state(p).let { it is PluginState.Installed && it.enabled })
            } else assertNull(removal)
            assertTrue("${p.key}: a remove leaves an edited file and the backup", at(p, name).exists() && File(kept, name).exists())
        }
    }

    @Test fun cancellingAnUpdateLeavesTheLoopRunning() = on {
        val p = AppPlugin.LOOP
        install(p).ok()
        at(p, "herdr-plugin.toml").appendText("\n# mine\n")
        val row = File(home, "loop-state/loops/p1.json").apply { parentFile!!.mkdirs(); writeText("{}") }
        assertTrue(install(p, had = PluginState.Installed("1.0.0", true)) is PluginInstallResult.Asks)
        assertTrue(row.exists())
    }

    private suspend fun Computer.withLoopWorker(script: File, test: suspend (Process) -> Unit) {
        val folder = loopState
        val worker = ProcessBuilder("python3", "-I", "-B", script.path, "run").apply {
            environment()["HERDR_PLUGIN_STATE_DIR"] = folder.path
            environment()["HERDR_BIN_PATH"] = File(home, "programs/herdr").path
        }.start()
        try {
            val marker = File(folder, "shutdown.json")
            val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!marker.exists() && worker.isAlive && System.nanoTime() < limit) Thread.sleep(10)
            assertTrue(marker.exists() && worker.isAlive)
            test(worker)
        } finally {
            if (worker.isAlive) worker.destroyForcibly()
        }
    }

    @Test fun anEditedProgramIsKeptAndNeverRunsDuringShutdown() = on {
        val p = AppPlugin.LOOP
        install(p).ok()
        val script = at(p, "loop.py")
        withLoopWorker(script) { worker ->
            script.writeText("raise RuntimeError('edited')")
            val row = File(loopState, "loops/p1.json").apply { writeText("""{"pane":"p1","next_round":9999999999}""") }
            assertNull(switchPlugin(p, PluginAct.DISABLE, herdr, connection))
            assertTrue(worker.waitFor(5, TimeUnit.SECONDS))
            assertTrue(!row.exists())
        }
        assertNull(switchPlugin(p, PluginAct.REMOVE, herdr, connection))
        assertEquals("raise RuntimeError('edited')", script.readText())
    }

    @Test fun leftoverRemovalStopsALiveLoopBeforeTheFirstDeletion() = on {
        val plugin = AppPlugin.LOOP
        // The worker imports the plugin's other files, so the leftover folder holds all of them.
        for ((name, bytes) in files(plugin)) at(plugin, name).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val script = at(plugin, "loop.py")
        loopState = File(home, ".local/state/herdr/plugins/${plugin.id}")
        withLoopWorker(script) { worker ->
            before = "# leftover " to { assertTrue(worker.waitFor(5, TimeUnit.SECONDS)) }
            val result = removeLeftovers(plugin, herdr, connection, { true }, {})
            assertNull(before)
            assertEquals(2, result.removed.size)
            assertFalse(script.exists())
            assertFalse(loopState.exists())
        }
    }

    @Test fun failedShutdownKeepsTheLinkAndFiles() = on {
        val p = AppPlugin.LOOP
        install(p).ok()
        at(p, "loop.py").appendText("\n# edited\n")
        // A directory in place of the lock file makes shutdown fail before it changes any state.
        assertTrue(File(home, "loop-state/state.lock").mkdirs())
        val before = tree()
        val error = switchPlugin(p, PluginAct.REMOVE, herdr, connection)
        assertTrue(error.orEmpty(), "may still" in error.orEmpty())
        assertEquals(before, tree())
    }

    @Test fun aLoopUpdateStopsItsWorkerFirst() = on {
        val p = AppPlugin.LOOP
        install(p).ok()
        val done = install(p, had = PluginState.Installed("1.0.0", true))
        assertTrue("$done", done is PluginInstallResult.Success)
    }

    @Test fun anUpdateOfUneditedFilesAsksNothing() = on {
        val p = AppPlugin.HERMES_TELEGRAM
        install(p).ok()
        // Any older version that this repository had.
        val old = File(repo, "plugins/shipped.sha256").readLines().first { it.endsWith(" ${p.key}/wsclient.py") }.substringBefore(' ')
        assertTrue(ShippedPlugins.has(p, "wsclient.py", old))
        assertFalse("another plugin's hash is not this one's", ShippedPlugins.has(AppPlugin.COGLOAD, "wsclient.py", old))
        at(p, "wsclient.py").delete()
        install(p, had = PluginState.Installed("1.0.0", true)).ok()
        assertTrue(at(p, "wsclient.py").exists())
        assertEquals("an update opens no second tab", 1, state().getJSONArray("panes").length())
    }

    @Test fun aFileThatAppearsDuringTheInstallIsNotLost() = on {
        val p = AppPlugin.APPROVALS
        before = "# plugin-switch" to { at(p, p.program.first()).apply { parentFile.mkdirs(); writeText("mine") } }
        val r = install(p) as PluginInstallResult.Failure
        assertTrue(r.message, "changed on the server during the install" in r.message && "Nothing was replaced" in r.message)
        assertEquals("mine", at(p, p.program.first()).readText())
        assertEquals("only that file is there", 1, tree().size)
        assertTrue(state(p) is PluginState.Absent)
    }

    @Test fun aLinkAFolderAndALinkedPluginFolderAreNotWrittenThrough() = on {
        val p = AppPlugin.COGLOAD
        val outside = File(home, "work/mine.py").apply { parentFile!!.mkdirs(); writeText("mine") }
        at(p, "").mkdirs()
        Files.createSymbolicLink(at(p, "cogload.py").toPath(), outside.toPath())
        val asks = (install(p) as PluginInstallResult.Asks).clashes
        install(p, asks.map { it.id }.toSet()).ok()
        assertEquals("the file behind the link stays", "mine", outside.readText())
        assertFalse(Files.isSymbolicLink(at(p, "cogload.py").toPath()))
        val q = AppPlugin.APPROVALS
        at(q, q.program.first()).mkdirs()
        assertTrue("is not a file" in (install(q) as PluginInstallResult.Failure).message)
        val r = AppPlugin.HERDR_BRIDGE
        at(r, "").parentFile!!.mkdirs(); Files.createSymbolicLink(File(home, r.home).toPath(), outside.parentFile!!.toPath())
        assertTrue("is a link to another folder" in (install(r) as PluginInstallResult.Failure).message)
        assertEquals(listOf("mine.py"), outside.parentFile!!.list()!!.toList())
    }

    @Test fun aFailedStepTakesTheOnesBeforeItBack() {
        for (p in all) on {
            // The last check fails: herdr's list and Hermes's list then say another version than the one that was sent.
            File(home, "programs/wrong-version").writeText("")
            val r = install(p) as PluginInstallResult.Failure
            assertTrue("${p.key} ${r.message}", "Everything is again as it was." in r.message)
            assertEquals("${p.key}: nothing half done", emptyMap<String, String>(), tree())
            File(home, "programs/wrong-version").delete()
            assertFalse(p.key, (state(p) as? PluginState.Installed)?.enabled == true)
        }
    }

    /** A step after the link: the manifest is given an `initialize` action that fails. */
    @Test fun failedSetupKeepsTheVerifiedInstallationAndAllowsRetry() = on {
        val p = AppPlugin.APPROVAL_CODE
        val bundle = files(p).mapValues { (n, b) -> if (n == p.manifest) b + "\n[[actions]]\nid = \"initialize\"\ncommand = [\"sh\", \"-c\", \"test -f \$HOME/programs/ready\"]\n".toByteArray() else b }
        val r = install(p, files = bundle) as PluginInstallResult.Failure
        assertEquals("Initializing plugin", r.step)
        assertTrue(r.message, "Installed, first setup did not finish" in r.message)
        assertTrue(at(p, p.manifest).isFile)
        assertTrue((state(p) as PluginState.Installed).enabled)
        val tree = tree()
        assertEquals("Initializing plugin", (install(p, files = bundle) as PluginInstallResult.Failure).step)
        File(home, "programs/ready").writeText("")
        install(p, files = bundle).ok()
        assertEquals("a link that was there stays", tree, tree())
        at(p, p.manifest).appendText("\n# local edit\n")
        assertTrue(install(p, files = bundle) is PluginInstallResult.Asks)
    }

    @Test fun aFailedUpdatePutsTheOldFilesBack() = on {
        val p = AppPlugin.COGLOAD
        install(p).ok()
        val tree = tree()
        val newer = files(p).mapValues { (n, b) -> if (n == "cogload.py") b + "\n# newer\n".toByteArray() else b }
        // Its hash is in no list, so the app does not start it.
        val r = install(p, had = PluginState.Installed("1.0.0", true), files = newer) as PluginInstallResult.Failure
        assertEquals(PLUGIN_CHANGED, r.message)
        assertEquals(tree, tree())
        assertTrue((state(p) as PluginState.Installed).enabled)
    }

    @Test fun aRegistrationOfTheUsersOwnIsAskedAboutAndRestoredWhenAStepFails() = on {
        val p = AppPlugin.APPROVALS
        val own = File(home, "work/approvals").also { File(repo, p.source).copyRecursively(it) }
        herdr.cmd("plugin", "link", own.path).let { immediate(it, 5, connection) }
        val asks = (install(p) as PluginInstallResult.Asks).clashes
        assertEquals(own.path, asks.single().root)
        File(home, "programs/wrong-version").writeText("")
        assertTrue(install(p, asks.map { it.id }.toSet()) is PluginInstallResult.Failure)
        assertEquals(own.path, state().getJSONObject("plugins").getJSONObject(p.id).getString("root"))
        File(home, "programs/wrong-version").delete()
        install(p, asks.map { it.id }.toSet()).ok()
        assertTrue("the registration now points to the app", state(p).let { it is PluginState.Installed && it.own == null })
    }

    private companion object {
        const val HERDR = """#!/usr/bin/env python3
import json, os, re, subprocess, sys
here = os.path.dirname(os.path.abspath(__file__)); path = os.path.expanduser("~/herdr.json")
s = json.load(open(path)) if os.path.exists(path) else {"plugins": {}, "panes": []}
a = sys.argv[1:]
def save(): json.dump(s, open(path, "w"))
if a[:2] == ["plugin", "list"]:
    rows = []
    for i, p in s["plugins"].items():
        t = open(p["root"] + "/herdr-plugin.toml").read()
        v = re.search(r'^version = "(.+)"', t, re.M)[1]
        if os.path.exists(here + "/wrong-version"): v = "0.0.0"
        rows.append({"plugin_id": i, "enabled": p["on"], "plugin_root": p["root"], "version": v,
                     "actions": [{"id": x} for x in re.findall(r'\[\[actions\]\]\nid = "(.+)"', t)]})
    print(json.dumps({"result": {"plugins": rows}}))
elif a[:2] == ["plugin", "link"]:
    root = a[2]; s["plugins"][re.search(r'^id = "(.+)"', open(root + "/herdr-plugin.toml").read(), re.M)[1]] = {"root": root, "on": True}; save()
elif a[:2] == ["plugin", "unlink"]: del s["plugins"][a[2]]; save()
elif a[:2] in (["plugin", "enable"], ["plugin", "disable"]): s["plugins"][a[2]]["on"] = a[1] == "enable"; save()
elif a[:3] == ["plugin", "action", "invoke"]:
    root = s["plugins"][a[5]]["root"]; c = re.search(r'id = "%s".*?command = (\[[^\]]+\])' % a[3], open(root + "/herdr-plugin.toml").read(), re.S)[1]
    sys.exit(subprocess.run(json.loads(c), cwd=root, env={**os.environ, "HERDR_BIN_PATH": os.path.abspath(__file__), "HERDR_PLUGIN_STATE_DIR": here + "/state"}).returncode)
elif a[:2] == ["pane", "list"]: print(json.dumps({"result": {"panes": s["panes"]}}))
elif a[:3] == ["plugin", "pane", "open"]: s["panes"].append({"pane_id": "w1:p1", "title": "Hermes Telegram"}); save()
elif a[:3] == ["plugin", "pane", "close"]: s["panes"] = [p for p in s["panes"] if p["pane_id"] != a[3]]; save()
else: sys.exit("herdr stand-in: " + " ".join(a))
"""
        const val HERMES = """#!/usr/bin/env python3
import json, os, re, sys
here = os.path.dirname(os.path.abspath(__file__)); path = os.path.expanduser("~/hermes.json"); base = os.path.expanduser("~/.hermes/plugins")
on = json.load(open(path)) if os.path.exists(path) else []
a = sys.argv[1:]
if a[1] == "list":
    rows = []
    for n in sorted(os.listdir(base)) if os.path.isdir(base) else []:
        if os.path.exists(base + "/" + n + "/plugin.yaml"):
            v = re.search(r'^version:\s*"?([^"\s]+)', open(base + "/" + n + "/plugin.yaml").read(), re.M)[1]
            rows.append({"name": n, "status": "enabled" if n in on else "disabled", "version": "0.0.0" if os.path.exists(here + "/wrong-version") else v})
    print(json.dumps(rows))
elif a[1] == "validate": sys.exit(0 if os.path.exists(a[2] + "/plugin.yaml") else 1)
elif a[1] in ("enable", "disable"):
    on = [n for n in on if n != a[-1]] + ([a[-1]] if a[1] == "enable" else []); json.dump(on, open(path, "w"))
else: sys.exit("hermes stand-in: " + " ".join(a))
"""
    }
}
