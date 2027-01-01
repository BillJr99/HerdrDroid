package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.2.33: what Settings, Plugins says about a server, and what a tap there does. Every server here is made up. */
@RunWith(RobolectricTestRunner::class)
class PluginChecks2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val ours = "/home/dev/.local/share/herdrdroid/plugins/"

    private fun rig(test: AskRig.() -> Unit) = AskRig().run { a.plugins.listWorks = true; b.plugins.listWorks = true; try { test() } finally { close() } }

    private fun AskRig.until(what: String, done: () -> Boolean) {
        repeat(500) { idle(); if (done()) return; Thread.sleep(10) }
        throw AssertionError("never: $what")
    }
    private fun AskRig.state(p: AppPlugin, side: AskSide = a) = vm.pluginChecks.state(side.server.id, p)
    private fun AskRig.check(side: AskSide = a) { val job = vm.pluginChecks.check(side.server.id); until("checked") { job.isCompleted } }
    private fun AskRig.run(p: AppPlugin, act: PluginAct): PluginWork {
        vm.pluginChecks.run(a.server.id, p, act)
        until("done") { vm.pluginChecks.work(a.server.id, p)?.running == false }
        return checkNotNull(vm.pluginChecks.work(a.server.id, p))
    }

    @Test fun eachStateIsSaidForWhatItIs() = rig {
        a.plugins.herdr["herdrdroid.board"] = FakePlugins.Entry("9.0.0", true, ours + "board", PluginFiles.CHANGED)
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("0.9.0", true, ours + "cogload")
        val telegramVersion = PluginSpecs.spec(AppPlugin.HERMES_TELEGRAM.key).version
        a.plugins.herdr["herdrdroid.hermes-telegram"] = FakePlugins.Entry(telegramVersion, false, "/work/clone/herdr-plugin/hermes-telegram")
        a.plugins.there = setOf("python3", "git")
        check()
        assertEquals("a newer one that this app does not know", PluginState.Installed("9.0.0", true, changed = true), state(AppPlugin.BOARD))
        assertEquals(PluginState.Installed("0.9.0", true, newer = "1.0.0"), state(AppPlugin.COGLOAD))
        assertEquals("linked from a folder of one's own is installed too",
            PluginState.Installed(telegramVersion, false, own = "/work/clone/herdr-plugin/hermes-telegram"), state(AppPlugin.HERMES_TELEGRAM))
        assertEquals("it can be installed without a queue", null, (state(AppPlugin.APPROVALS) as PluginState.Absent).missing)
        assertEquals(PluginState.Absent(PluginNeed.HERMES.why), state(AppPlugin.HERDR_BRIDGE))
    }

    @Test fun pluginsThatAreNotTheAppsOwnAreNeitherShownNorTouched() = rig {
        a.plugins.herdr["someone.agent-tracker"] = FakePlugins.Entry("2.0.0", true, "/work/tracker")
        a.plugins.herdr["herdrdroid.policy"] = FakePlugins.Entry("1.0.0", true, "/work/policy")
        a.plugins.herdr["herdrdroid.board"] = FakePlugins.Entry("1.0.0", true, "/home/dev/board")
        check()
        assertEquals(AppPlugin.entries.toSet(), AppPlugin.entries.filter { state(it) != PluginState.Checking }.toSet())
        assertEquals("/home/dev/board", (state(AppPlugin.BOARD) as PluginState.Installed).own)
        run(AppPlugin.APPROVALS, PluginAct.INSTALL)
        assertEquals(setOf("someone.agent-tracker", "herdrdroid.policy", "herdrdroid.board", "herdrdroid.approvals"), a.plugins.herdr.keys)
        assertEquals(listOf("/work/tracker", "/work/policy", "/home/dev/board"), a.plugins.herdr.values.take(3).map { it.root })
    }

    @Test fun approvalsIsInstalledOnAServerWithoutAQueueAndTurnsItsReminderOn() = rig {
        a.hasTool = false; a.plugins.there = setOf("python3")
        check()
        assertFalse(run(AppPlugin.APPROVALS, PluginAct.INSTALL).failed)
        assertTrue(state(AppPlugin.APPROVALS) is PluginState.Installed); assertTrue(told())
    }

    @Test fun aServerWithoutHermesOrAQueueSaysWhatEachPluginLacks() = rig {
        a.plugins.there = setOf("python3", "git"); a.plugins.hermes = null
        check()
        for (p in listOf(AppPlugin.HERMES_TELEGRAM, AppPlugin.HERDR_BRIDGE)) assertTrue((state(p) as PluginState.Absent).missing!!.startsWith("Needs Hermes"))
        assertEquals(null, (state(AppPlugin.APPROVALS) as PluginState.Absent).missing)
    }

    @Test fun aPartThatCannotBeReadLeavesTheOthersAndIsNeverNotInstalled() = rig {
        a.plugins.hermes = null
        check()
        assertTrue(state(AppPlugin.HERDR_BRIDGE) is PluginState.Unknown)
        assertEquals(PluginState.Absent(), state(AppPlugin.APPROVALS))
        a.plugins.hermes = """[{"name":"herdr-bridge","status":"enabled","version":"1.0.0"}]"""; a.plugins.listWorks = false
        check()
        assertEquals(PluginState.Installed("1.0.0", true), state(AppPlugin.HERDR_BRIDGE))
        for (p in AppPlugin.entries - AppPlugin.HERDR_BRIDGE) assertTrue(p.key, state(p) is PluginState.Unknown)
        a.plugins.listWorks = true; a.plugins.probeWorks = false
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, ours + "cogload")
        check()
        assertEquals(PluginState.Installed("1.0.0", true), state(AppPlugin.COGLOAD))
        assertTrue("whether it could be installed is not known", state(AppPlugin.APPROVALS) is PluginState.Unknown)
    }

    @Test fun anOfflineServerIsNotCheckedAndSaysSo() = rig {
        seed(error = "Connection refused")
        check(b)
        for (p in AppPlugin.entries) assertEquals(PluginState.Unknown(PluginChecks.OFFLINE), state(p, b))
        vm.pluginChecks.run(b.server.id, AppPlugin.APPROVALS, PluginAct.INSTALL)
        assertTrue(checkNotNull(vm.pluginChecks.work(b.server.id, AppPlugin.APPROVALS)).failed)
        assertEquals(emptyList<String>(), b.plugins.ran)
    }

    @Test fun herdrCoreRunsNoHerdrPlugins() = runBlocking {
        val side = AskSide("core")
        val got = Herdr(side.ssh, "/fixture/herdr", Backend.CORE, null, side).readPlugins(side.connection!!, emptyMap())
        for (p in AppPlugin.entries.filter { it.host == PluginHost.HERDR }) assertTrue((got[p] as PluginState.Absent).missing!!.contains("herdr-core"))
        assertEquals(PluginState.Absent(), got[AppPlugin.HERDR_BRIDGE])
    }

    @Test fun whatAServerHadIsKeptWhileItCantBeAskedAndAfterARestart() = rig {
        assertEquals("never looked", null, vm.pluginChecks.known(a.server.id, AppPlugin.APPROVALS))
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.1.0", true, ours + "approvals")
        check()
        a.plugins.listWorks = false; check()
        assertTrue(state(AppPlugin.APPROVALS) is PluginState.Unknown)
        assertEquals(true, vm.pluginChecks.known(a.server.id, AppPlugin.APPROVALS)); assertEquals(false, vm.pluginChecks.known(a.server.id, AppPlugin.COGLOAD))
        val again = PluginChecks(vm)
        assertEquals(true, again.known(a.server.id, AppPlugin.APPROVALS)); assertEquals(null, again.known(b.server.id, AppPlugin.APPROVALS))
    }

    @Test fun aQuickRevisitReusesTheLastAnswerAndDoesNotProbe() = rig {
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, ours + "cogload")
        val checks = PluginChecks(vm, reuseMs = 30_000)
        val first = checks.check(a.server.id)
        until("checked") { first.isCompleted }
        assertEquals(PluginState.Installed("1.0.0", true), checks.state(a.server.id, AppPlugin.COGLOAD))
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val again = checks.onOpen(a.server.id)
        assertTrue(again.isCompleted)
        assertEquals("no second look", gate, a.plugins.gate)
        assertEquals(PluginState.Installed("1.0.0", true), checks.state(a.server.id, AppPlugin.COGLOAD))
    }

    @Test fun aRevisitAfterTheWindowRefreshesBehindTheLastAnswer() = rig {
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, ours + "cogload")
        val checks = PluginChecks(vm, reuseMs = 0)
        val first = checks.check(a.server.id)
        until("checked") { first.isCompleted }
        assertEquals(PluginState.Installed("1.0.0", true), checks.state(a.server.id, AppPlugin.COGLOAD))
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val again = checks.onOpen(a.server.id)
        assertFalse(again.isCompleted)
        assertEquals("the look is running", null, a.plugins.gate)
        // The last answer stays on screen, and no old label is set.
        assertEquals(PluginState.Installed("1.0.0", true), checks.state(a.server.id, AppPlugin.COGLOAD))
        assertEquals(null, checks.previous(a.server.id, AppPlugin.COGLOAD))
        a.plugins.gate = gate // Keep the explicit probe in flight for the Checking assertion.
        val forced = checks.check(a.server.id)
        assertFalse(again === forced)
        assertEquals(PluginState.Checking, checks.state(a.server.id, AppPlugin.COGLOAD))
        gate.complete(Unit)
        until("both checks") { again.isCompleted && forced.isCompleted }
        assertEquals(null, checks.previous(a.server.id, AppPlugin.COGLOAD))
        assertEquals(PluginState.Installed("1.0.0", true), checks.state(a.server.id, AppPlugin.COGLOAD))
    }

    @Test fun aUserChangeInvalidatesTheCachedAnswer() = rig {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        val checks = PluginChecks(vm, reuseMs = 30_000)
        val first = checks.check(a.server.id)
        until("checked") { first.isCompleted }
        assertFalse(checks.on(a.server.id, PluginSetting.APPROVAL_NOTICE))
        checks.turn(a.server.id, AppPlugin.APPROVALS, true)
        assertTrue(checks.on(a.server.id, PluginSetting.APPROVAL_NOTICE))
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val again = checks.onOpen(a.server.id)
        assertFalse(again.isCompleted)
        assertEquals(null, a.plugins.gate)
        gate.complete(Unit)
        until("refreshed") { again.isCompleted }
    }

    @Test fun aVisitRechecksOnceWhenTheLiveConnectionChanges() = rig {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        a.plugins.gate = first
        val visit = vm.pluginChecks.onOpen(a.server.id)
        until("first read") { a.plugins.gate == null }
        a.connection = Any()
        a.plugins.gate = second
        first.complete(Unit)
        until("replacement read") { a.plugins.gate == null || visit.isCompleted }
        assertFalse(visit.isCompleted)
        assertEquals(PluginState.Checking, state(AppPlugin.APPROVAL_CODE))
        second.complete(Unit)
        until("fresh answer") { visit.isCompleted }
        assertTrue(state(AppPlugin.APPROVAL_CODE) is PluginState.Absent)
        assertTrue(a.plugins.ran.isEmpty())
    }

    @Test fun aSecondConnectionChangeLeavesRetryToTheUser() = rig {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        a.plugins.gate = first
        val visit = vm.pluginChecks.onOpen(a.server.id)
        until("first read") { a.plugins.gate == null }
        a.connection = Any()
        a.plugins.gate = second
        first.complete(Unit)
        until("replacement read") { a.plugins.gate == null }
        a.connection = Any()
        second.complete(Unit)
        until("stopped") { visit.isCompleted }
        assertTrue(state(AppPlugin.APPROVAL_CODE) is PluginState.Unknown)
        assertTrue(a.plugins.ran.isEmpty())
    }

    @Test fun anotherServersAnswerIsNeverShown() = rig {
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, ours + "cogload")
        val slow = vm.pluginChecks.check(a.server.id); idle()
        check(b)
        assertEquals(PluginState.Absent(), state(AppPlugin.COGLOAD, b))
        assertEquals(PluginState.Checking, state(AppPlugin.COGLOAD))
        gate.complete(Unit); until("the slow one") { slow.isCompleted }
        assertEquals(PluginState.Absent(), state(AppPlugin.COGLOAD, b))
        assertEquals(PluginState.Installed("1.0.0", true), state(AppPlugin.COGLOAD))
    }

    @Test fun anOlderLookDoesNotReplaceANewerOne() = rig {
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val slow = vm.pluginChecks.check(a.server.id); until("it waits") { a.plugins.gate == null }
        a.plugins.listWorks = false
        check()
        a.plugins.listWorks = true
        gate.complete(Unit); until("the slow one") { slow.isCompleted }
        assertTrue(state(AppPlugin.COGLOAD) is PluginState.Unknown)
    }

    @Test fun installAndReinstallEnableButUpdateKeepsServerChoice() = rig {
        val p = AppPlugin.APPROVALS
        assertFalse(run(p, PluginAct.INSTALL).failed)
        assertTrue(a.plugins.herdr.getValue(p.id).enabled)
        b.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, ours + p.key)
        assertFalse(run(p, PluginAct.DISABLE).failed)
        check(b)
        assertTrue((state(p, b) as PluginState.Installed).enabled)
        assertFalse(vm.pluginChecks.has(a.server.id, p))
        assertFalse(run(p, PluginAct.UPDATE).failed)
        check()
        assertFalse((state(p) as PluginState.Installed).enabled)
        assertFalse(run(p, PluginAct.INSTALL).failed)
        assertTrue(a.plugins.herdr.getValue(p.id).enabled)
    }

    @Test fun approvalSwitchesKeepTheirFilesAndExplainWhatStops() = rig {
        for (p in listOf(AppPlugin.APPROVAL_CODE, AppPlugin.APPROVAL_QUEUE)) {
            a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, ours + p.key)
            a.plugins.links += p.links.map { it.name }
            check()
            val text = pluginConfirmation(p, PluginAct.DISABLE, state(p), "Lab", "", null)
            assertTrue(text.contains(if (p == AppPlugin.APPROVAL_CODE) "key stays" else "requests stay"))
            assertFalse(run(p, PluginAct.DISABLE).failed)
            assertTrue(a.plugins.herdr.containsKey(p.id))
            assertTrue(p.links.all { it.name in a.plugins.links })
            assertFalse(a.plugins.ran.any { "unlink" in it || "link-remove" in it })
        }
    }

    @Test fun updateOnANewPhoneKeepsTheServersOffChoice() {
        for (p in listOf(AppPlugin.APPROVALS, AppPlugin.HERDR_BRIDGE)) rig {
            if (p.host == PluginHost.HERMES)
                a.plugins.hermes = """[{"name":"herdr-bridge","status":"disabled","version":"1.0.0"}]"""
            else a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", false, ours + p.key)
            assertFalse(state(p) is PluginState.Installed)
            assertFalse(run(p, PluginAct.UPDATE).failed)
            assertFalse((state(p) as PluginState.Installed).enabled)
        }
    }

    @Test fun onlyLegacyListsCanOmitEnabled() {
        val row = org.json.JSONObject("""{"result":{"plugins":[{"plugin_id":"new","version":"1.2.2"}]}}""")
        assertEquals(null, parsePluginInfo(row, "new"))
        val entry = row.getJSONObject("result").getJSONArray("plugins").getJSONObject(0)
        entry.put("version", "1.0.0").put("enabled", false)
        assertFalse(parsePluginInfo(row, "new")!!.enabled)
    }

    @Test fun updateAdviceFromBothPreviousVersions() {
        for (version in listOf("1.4.1", "1.5.0")) rig {
            val p = AppPlugin.ADVICE
            val latest = PluginSpecs.spec(p.key).version
            a.plugins.herdr[p.id] = FakePlugins.Entry(version, true, ours + p.key)
            check()
            assertEquals(PluginState.Installed(version, true, newer = latest), state(p))
            assertFalse(run(p, PluginAct.UPDATE).failed)
            assertEquals(PluginState.Installed(latest, true), state(p))
        }
    }

    @Test fun stoppedWorkerIsNotAFailedStart() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, ours + p.key)
        a.plugins.script = { _, _ -> org.json.JSONObject().put("ok", true).put("running", false) }
        val service = vm.pluginChecks.recommendations
        service.refresh(a.server.id, true, "stop")
        until("stopped") { !service.busy(a.server.id) }
        assertEquals(null, service.problem(a.server.id))
        service.refresh(a.server.id, true)
        until("attempted start") { !service.busy(a.server.id) }
        assertEquals("The worker did not start.", service.problem(a.server.id))
    }

    @Test fun privateCommandsUseTheServersReadBack() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.2.3", true, ours + p.key)
        val service = vm.pluginChecks.recommendations
        var name = ""
        a.plugins.script = { command, body ->
            if (command == "private-set" && body.getBoolean("on")) name = body.getString("name")
            org.json.JSONObject().put("ok", command in listOf("private-get", "private-set"))
                .put("names", org.json.JSONArray(listOf(name).filter { it.isNotEmpty() }))
                .put("panes", org.json.JSONArray(listOf("pane-1"))).put("error", "")
        }
        runBlocking {
            assertEquals(emptyList<String>(), service.privatePanes(a.server.id)?.names)
            val saved = service.privatePanes(a.server.id, org.json.JSONObject().put("name", "writer").put("on", true))
            assertEquals(ServerAdvice.PrivatePanes(listOf("writer"), listOf("pane-1"), null), saved)
            assertEquals(saved, service.privatePanes(a.server.id))
        }
    }

    @Test fun aCommandStopExplainsWhyTheWorkerIsDown() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.2.3", true, ours + p.key)
        a.plugins.script = { _, _ -> org.json.JSONObject("""{"ok":true,"running":false,"stopped_by":"command"}""") }
        val service = vm.pluginChecks.recommendations
        service.refresh(a.server.id, true, "stop")
        until("stop reason") { !service.busy(a.server.id) }
        assertEquals("A command stopped the worker.", service.problem(a.server.id))
    }

    @Test fun aDisabledExternalCopyCannotBeEnabledByRelinking() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = FakePlugins.Entry("0.1.0", false, "/work/mine", PluginFiles.CHANGED)
        check()
        a.plugins.disableFails = true
        assertTrue(run(p, PluginAct.UPDATE).failed)
        assertFalse(a.plugins.herdr.getValue(p.id).enabled)
        assertFalse(a.plugins.ran.any { " plugin link " in it })
    }

    @Test fun oldListWithoutEnabledMeansOn() {
        val row = org.json.JSONObject("""{"result":{"plugins":[{"plugin_id":"old","version":"1.0.0"}]}}""")
        assertTrue(parsePluginInfo(row, "old")!!.enabled)
    }

    @Test fun crashOrExternalStopRestartsOnlyWhileEnabled() = rig {
        val p = AppPlugin.ADVICE
        var running = false
        var starts = 0
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, ours + p.key)
        a.plugins.script = { command, _ ->
            if (command == "start") { starts++; running = true }
            if (command == "stop") running = false
            org.json.JSONObject().put("ok", true).put("running", running)
        }
        val service = vm.pluginChecks.recommendations
        fun refresh() {
            service.refresh(a.server.id, true)
            until("worker check") { !service.busy(a.server.id) }
        }
        refresh()
        assertEquals(1, starts)
        running = false
        refresh()
        assertEquals(2, starts)
        check()
        assertFalse(run(p, PluginAct.DISABLE).failed)
        refresh()
        assertFalse(running)
        assertEquals(2, starts)
    }

    @Test fun recommendationsStartAfterConfigurationAndStopBeforeRemoval() = rig {
        val calls = mutableListOf<String>()
        var running = false
        a.plugins.script = { command, _ ->
            calls += command
            if (command == "start") running = true
            if (command == "stop") running = false
            org.json.JSONObject().put("ok", true).put("running", running).put("id", "herdrdroid.advice")
                .put("interface", 1).put("last_round", System.currentTimeMillis() / 1000)
        }
        val service = vm.pluginChecks.recommendations
        val install = run(AppPlugin.ADVICE, PluginAct.INSTALL)
        assertFalse(install.text, install.failed)
        until("started") { service.active(a.server.id) }
        assertTrue(calls.indexOf("config") in 0 until calls.indexOf("start"))
        assertFalse(run(AppPlugin.ADVICE, PluginAct.REMOVE).failed)
        assertTrue("stop" in calls && !running)
        assertTrue(state(AppPlugin.ADVICE) is PluginState.Absent)
    }

    @Test fun eachPluginIsInstalledFromTheAppAndCheckedAndRemoved() = rig {
        for (p in listOf(AppPlugin.COGLOAD, AppPlugin.HERMES_TELEGRAM, AppPlugin.APPROVALS, AppPlugin.HERDR_BRIDGE)) {
            a.plugins.uploaded.clear(); a.plugins.ran.clear()
            val work = run(p, PluginAct.INSTALL)
            assertFalse("${p.key}: ${work.text}", work.failed)
            assertEquals(p.files.map { "${p.key}/$it" }.toSet(), a.plugins.uploaded.keys)
            assertEquals(PluginState.Installed(checkNotNull(vm.pluginChecks.bundled(p)), true), state(p))
            assertFalse(a.plugins.ran.any { "sudo" in it || Regex("""\brm\b""").containsMatchIn(it) })
            assertFalse(run(p, PluginAct.REMOVE).failed)
            assertEquals(p != AppPlugin.HERDR_BRIDGE, state(p) is PluginState.Absent)
        }
    }

    @Test fun bridgeBackupPreservesRelativeLinkAndRefusesAnOccupiedDestination() {
        val home = java.nio.file.Files.createTempDirectory("bridge-backup").toFile()
        val link = java.io.File(home, AppPlugin.HERDR_BRIDGE.home)
        val target = java.io.File(link.parentFile, "original")
        val backup = ".herdr-bridge-backup-123"
        fun move(restore: Boolean) = ProcessBuilder("sh", "-c", backupBridgeCommand(backup, restore))
            .apply { environment()["HOME"] = home.path }.start().waitFor()
        try {
            target.mkdirs()
            val sentinel = java.io.File(target, "kept").apply { writeText("unchanged") }
            java.nio.file.Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get("original"))
            assertEquals(0, move(false))
            assertTrue(link.mkdir())
            assertTrue(move(true) != 0)
            assertTrue(link.delete())
            assertEquals(0, move(true))
            assertEquals(sentinel.canonicalFile, java.io.File(link, "kept").canonicalFile)
            assertEquals("unchanged", sentinel.readText())
            assertTrue(move(false) != 0)
        } finally {
            if (java.nio.file.Files.isSymbolicLink(link.toPath())) link.delete()
            home.deleteRecursively()
        }
    }

    @Test fun manageRejectsAChangedRegistration() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, "/work/first")
        check()
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, "/work/second")
        assertTrue(run(p, PluginAct.UPDATE).failed)
        assertTrue(a.plugins.uploaded.isEmpty())
    }

    @Test fun anUpdateReplacesTheOlderCopyAndAnOwnFolderIsNotWrittenTo() = rig {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("0.1.0", true, "/work/mine", PluginFiles.CHANGED)
        check()
        assertEquals(PluginState.Installed("0.1.0", true, own = "/work/mine", newer = PluginSpecs.spec(AppPlugin.APPROVALS.key).version, changed = true), state(AppPlugin.APPROVALS))
        assertEquals("an update turns on nothing", "Updated and checked.", run(AppPlugin.APPROVALS, PluginAct.UPDATE).text)
        assertEquals(PluginState.Installed(PluginSpecs.spec(AppPlugin.APPROVALS.key).version, true), state(AppPlugin.APPROVALS))
        assertFalse(a.plugins.ran.any { "/work/mine" in it })
    }

    /** A Board whose copies open [stores], by the folder they run from. */
    private fun AskRig.boards(stores: Map<String, String>) {
        a.plugins.herdr["herdrdroid.board"] = FakePlugins.Entry("1.0.0", true, "/home/dev/board")
        a.plugins.script = { command, _ -> org.json.JSONObject().put("ok", true).also {
            if (command == "info") it.put("store_id", stores.getValue(a.plugins.ran.last().substringBefore("/board.py").substringAfterLast("'")))
        } }
    }

    @Test fun anOldUnchangedBoardInAnotherFolderIsUpdatedAndKeepsItsStore() = rig {
        boards(mapOf("/home/dev/board" to "one", ours + "board" to "one"))
        check()
        assertEquals(PluginState.Installed("1.0.0", true, own = "/home/dev/board", newer = vm.pluginChecks.bundled(AppPlugin.BOARD)), state(AppPlugin.BOARD))
        val work = run(AppPlugin.BOARD, PluginAct.UPDATE)
        assertEquals("Updated and checked.", work.text)
        assertEquals(PluginState.Installed(vm.pluginChecks.bundled(AppPlugin.BOARD), true), state(AppPlugin.BOARD))
        assertFalse("nothing is written to that folder", a.plugins.ran.any { "/home/dev/board" in it && "info" !in it })
    }

    @Test fun anUpdateThatWouldOpenAnotherBoardIsTakenBack() = rig {
        boards(mapOf("/home/dev/board" to "one", ours + "board" to "two"))
        check()
        val work = run(AppPlugin.BOARD, PluginAct.UPDATE)
        assertTrue(work.text, work.failed && "does not open the same board" in work.text && "again" in work.text)
        assertEquals("/home/dev/board", a.plugins.herdr.getValue("herdrdroid.board").root)
    }

    @Test fun changedFilesInTheAppsFolderAreKeptBeforeAnUpdateAndUnchangedOnesAreNot() = rig {
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, ours + "cogload", PluginFiles.CHANGED)
        check()
        assertEquals("the same version number does not hide it", PluginState.Installed("1.0.0", true, newer = "1.0.0", changed = true), state(AppPlugin.COGLOAD))
        a.plugins.herdr.getValue("herdrdroid.cogload").files = PluginFiles.SAME
        run(AppPlugin.COGLOAD, PluginAct.UPDATE)
        val kept = a.plugins.ran.single { "backup-" in it }
        for (name in AppPlugin.COGLOAD.files) assertTrue(kept, name in kept)
        a.plugins.ran.clear(); a.plugins.herdr.getValue("herdrdroid.cogload").files = PluginFiles.OLD
        check()
        assertEquals(PluginState.Installed("1.0.0", true, newer = "1.0.0"), state(AppPlugin.COGLOAD))
        run(AppPlugin.COGLOAD, PluginAct.UPDATE)
        assertTrue(a.plugins.ran.none { "backup-" in it })
    }

    @Test fun withoutTheFilesOnlyTheVersionTells() = rig {
        a.plugins.hashWorks = false
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("0.9.0", true, ours + "cogload")
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry(PluginSpecs.spec(AppPlugin.APPROVALS.key).version, true, ours + "approvals", PluginFiles.CHANGED)
        check()
        assertEquals(PluginState.Installed("0.9.0", true, newer = "1.0.0"), state(AppPlugin.COGLOAD))
        assertEquals(PluginState.Installed(PluginSpecs.spec(AppPlugin.APPROVALS.key).version, true), state(AppPlugin.APPROVALS))
    }

    // ---- the settings of a plugin ----

    private fun AskRig.told(side: AskSide = a) = vm.pluginChecks.on(side.server.id, PluginSetting.APPROVAL_NOTICE)

    @Test fun anInstallThatTheCheckConfirmedTurnsItsSettingsOnForThatServerOnly() = rig {
        assertFalse(told())
        assertEquals("Installed and checked. Turned on: Tell agents how you answer.", run(AppPlugin.APPROVALS, PluginAct.INSTALL).text)
        assertTrue(told()); assertFalse(told(b))
        assertEquals("kept", setOf(a.server.id), com.billmongan.herdrdroid.store.AppPrefs(vm.getApplication()).approvalNoticeServers)
    }

    @Test fun aFailedOrUnconfirmedInstallTurnsOnNothing() = rig {
        a.plugins.linkError = "plugin server is not running"
        assertTrue(run(AppPlugin.APPROVALS, PluginAct.INSTALL).failed)
        assertFalse(told())
        a.plugins.linkError = null
        a.plugins.script = { _, _ -> a.plugins.listWorks = false; org.json.JSONObject().put("ok", true) }
        assertTrue("the check after it could not be read", run(AppPlugin.APPROVALS, PluginAct.INSTALL).failed)
        assertFalse(told())
    }

    @Test fun aSettingThatWasTurnedOffStaysOff() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL)
        vm.changeApprovalNotice(a.server.id, false)
        check(); assertFalse(told())
        run(AppPlugin.APPROVALS, PluginAct.UPDATE); assertFalse(told())
        a.plugins.herdr.getValue("herdrdroid.approvals").enabled = false
        run(AppPlugin.APPROVALS, PluginAct.ENABLE); assertFalse(told())
    }

    @Test fun reinstallKeepsTheCoordinatorOptOut() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL)
        vm.changeCoordinatorAdvice(a.server.id, com.billmongan.herdrdroid.questions.AdviceMode.NEVER)
        assertFalse(run(AppPlugin.APPROVALS, PluginAct.REMOVE).failed)
        assertFalse(run(AppPlugin.APPROVALS, PluginAct.INSTALL).failed)
        assertFalse(vm.pluginChecks.on(a.server.id, PluginSetting.COORDINATOR_ADVICE))
        assertTrue(vm.pluginChecks.on(b.server.id, PluginSetting.COORDINATOR_ADVICE))
    }

    @Test fun aRemoveKeepsItsSettingsForThatServerOnly() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); vm.changeApprovalNotice(b.server.id, true)
        assertEquals("Removed.", run(AppPlugin.APPROVALS, PluginAct.REMOVE).text)
        assertTrue("kept", told()); assertTrue(told(b))
    }

    // ---- slice B: the partial warning ----

    private fun AskRig.warn(p: AppPlugin) = vm.pluginChecks.partialWarning(p)

    @Test fun aPluginOnOneServerButNotAnotherWarns() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        check(); check(b)
        assertEquals(PluginChecks.PartialWarning(listOf(a.server.label), listOf(b.server.label)), warn(AppPlugin.APPROVALS))
    }

    @Test fun noWarningWhenEveryServerHasItOrNoneDoes() = rig {
        check(); check(b)
        assertEquals(null, warn(AppPlugin.APPROVALS))
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        b.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        check(); check(b)
        assertEquals(null, warn(AppPlugin.APPROVALS))
    }

    @Test fun aDismissalLastsUntilTheSetOfServersWithItChanges() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        check(); check(b)
        assertTrue(warn(AppPlugin.APPROVALS) != null)
        vm.pluginChecks.dismissPartial(AppPlugin.APPROVALS)
        assertEquals(null, warn(AppPlugin.APPROVALS))
        b.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        check(b)
        assertEquals("on every server: no warning", null, warn(AppPlugin.APPROVALS))
        a.plugins.herdr.remove(AppPlugin.APPROVALS.id)
        check()
        assertEquals(PluginChecks.PartialWarning(listOf(b.server.label), listOf(a.server.label)), warn(AppPlugin.APPROVALS))
    }

    @Test fun serversThatAreNotCheckedAreNeverMissing() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        check(); check(b)
        b.plugins.listWorks = false
        check(b)
        assertEquals(null, warn(AppPlugin.APPROVALS))
        seed("unreachable")
        assertEquals(null, warn(AppPlugin.APPROVALS))
    }

    // ---- slice B: leftover removal ----

    private fun AskRig.leftovers(p: AppPlugin): PluginWork {
        vm.pluginChecks.leftovers(a.server.id, p)
        until("done") { vm.pluginChecks.work(a.server.id, p)?.running == false }
        return checkNotNull(vm.pluginChecks.work(a.server.id, p))
    }

    private fun AskRig.seedLeftovers(vararg paths: String) {
        a.plugins.leftoverPresent += paths.map { "\$HOME/$it" }.toSet()
    }

    @Test fun loopLeftoversWaitForConfirmedShutdown() = rig {
        seedLeftovers(".local/share/herdrdroid/plugins/loop", ".local/state/herdr/plugins/herdrdroid.loop")
        val before = a.plugins.leftoverPresent.toSet()
        var running = true
        var refused = true
        a.plugins.real = { command, _ ->
            if (command.endsWith(" - shutdown")) {
                if (refused) ExecResult(1, """{"ok":false,"running":true}""", "")
                else {
                    running = false
                    ExecResult(0, """{"ok":true,"running":false}""", "")
                }
            } else null
        }
        val failed = leftovers(AppPlugin.LOOP)
        assertTrue(failed.text, failed.failed && "Loops may still run" in failed.text)
        assertEquals(before, a.plugins.leftoverPresent)
        assertTrue(a.plugins.ran.none { "# leftover " in it })
        refused = false
        val done = leftovers(AppPlugin.LOOP)
        assertFalse(done.text, done.failed)
        assertFalse(running)
        assertTrue(a.plugins.leftoverPresent.isEmpty())
    }

    @Test fun leftoversRemoveListedPathsAndSaySo() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        seedLeftovers(".local/share/herdrdroid/plugins/approvals")
        val w = leftovers(AppPlugin.APPROVALS)
        assertFalse(w.text, w.failed)
        assertTrue(w.text, "Removed leftovers" in w.text)
        assertTrue(a.plugins.leftoverPresent.isEmpty())
    }

    @Test fun aLinkIsLeftAloneAndSaid() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        seedLeftovers(".local/share/herdrdroid/plugins/approvals")
        a.plugins.leftoverLinks += "\$HOME/.local/share/herdrdroid/plugins/approvals"
        val w = leftovers(AppPlugin.APPROVALS)
        assertFalse(w.text, w.failed)
        assertTrue(w.text, "link, left alone" in w.text)
        assertEquals(setOf("\$HOME/.local/share/herdrdroid/plugins/approvals"), a.plugins.leftoverPresent)
    }

    @Test fun leftoversTheServerKeepsAreSaid() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        seedLeftovers(".local/share/herdrdroid/plugins/approvals")
        a.plugins.leftoverStuck += "\$HOME/.local/share/herdrdroid/plugins/approvals"
        val w = leftovers(AppPlugin.APPROVALS)
        assertTrue(w.text, w.failed)
        assertTrue(w.text, "Still there" in w.text)
    }

    @Test fun leftoversOnAnInstalledPluginRefuse() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL)
        val w = leftovers(AppPlugin.APPROVALS)
        assertTrue(w.text, w.failed && "Still installed" in w.text)
        assertTrue(a.plugins.ran.none { "# leftover" in it })
    }

    @Test fun leftoversWhenTheServerDropsFail() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        seedLeftovers(".local/share/herdrdroid/plugins/approvals")
        a.plugins.leftoverBreak = true
        val w = leftovers(AppPlugin.APPROVALS)
        assertTrue(w.text, w.failed)
    }

    @Test fun anUninstallTheCheckCannotConfirmFails() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL)
        a.plugins.listWorks = false
        val w = run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        assertTrue(w.text, w.failed && "doesn't show the change" in w.text)
    }

    // ---- slice B, round 2: a fresh look before deleting leftovers ----

    @Test fun leftoversRefuseWhenThePluginIsBack() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        seedLeftovers(".local/share/herdrdroid/plugins/approvals")
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        val w = leftovers(AppPlugin.APPROVALS)
        assertTrue(w.text, w.failed && "Still installed" in w.text)
        assertEquals(1, a.plugins.leftoverPresent.size)
    }

    @Test fun leftoversFailWhenTheCheckCannotConfirm() = rig {
        run(AppPlugin.APPROVALS, PluginAct.INSTALL); run(AppPlugin.APPROVALS, PluginAct.REMOVE)
        seedLeftovers(".local/share/herdrdroid/plugins/approvals")
        a.plugins.listWorks = false
        val w = leftovers(AppPlugin.APPROVALS)
        assertTrue(w.text, w.failed)
        assertEquals(1, a.plugins.leftoverPresent.size)
    }

    // ---- slice B, round 2: the dismissal uses last known answers ----

    @Test fun dismissalUsesLastKnownAnswers() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        b.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, ours + "approvals")
        check(); check(b)
        assertEquals(null, warn(AppPlugin.APPROVALS))
        seed("unreachable")
        vm.pluginChecks.dismissPartial(AppPlugin.APPROVALS)
        seed(null)
        b.plugins.herdr.remove(AppPlugin.APPROVALS.id)
        check(b)
        // b lost it while it was away: the set changed, so the warning shows.
        assertEquals(PluginChecks.PartialWarning(listOf(a.server.label), listOf(b.server.label)), warn(AppPlugin.APPROVALS))
        vm.pluginChecks.dismissPartial(AppPlugin.APPROVALS)
        assertEquals(null, warn(AppPlugin.APPROVALS))
    }

    @Test fun aFailedInstallShowsTheServersWordsAndIsNotInstalled() = rig {
        a.plugins.linkError = "plugin server is not running"
        val work = run(AppPlugin.APPROVALS, PluginAct.INSTALL)
        assertTrue(work.text, work.failed && "plugin server is not running" in work.text)
        assertEquals(PluginState.Absent(), state(AppPlugin.APPROVALS))
        a.plugins.linkError = null
        a.plugins.script = { _, _ -> org.json.JSONObject("""{"ok":false,"error":{"code":"config","message":"config.json could not be read"}}""") }
        assertTrue("it is linked and does not run", "config.json could not be read" in run(AppPlugin.APPROVALS, PluginAct.INSTALL).text)
    }

    @Test fun twoTapsStartOneInstall() = rig {
        repeat(2) { vm.pluginChecks.run(a.server.id, AppPlugin.APPROVALS, PluginAct.INSTALL) }
        until("done") { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false }
        assertEquals(1, a.plugins.ran.count { " plugin link " in it })
    }

    @Test fun nothingIsChangedWhileTheAppIsLocked() = rig {
        state("locked", true)
        vm.pluginChecks.run(a.server.id, AppPlugin.APPROVALS, PluginAct.INSTALL); idle()
        assertEquals(emptyList<String>(), a.plugins.ran)
    }
}
