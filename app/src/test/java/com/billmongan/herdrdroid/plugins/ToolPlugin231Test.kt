package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.questions.codeToolsCommand
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.3.1: a plugin that puts a command on the server: its link, a server that has its own, and the setup after an install. */
@RunWith(RobolectricTestRunner::class)
class ToolPlugin231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val p = AppPlugin.APPROVAL_CODE
    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }

    // ---- on made-up servers ----

    private fun rig(test: AskRig.() -> Unit) = AskRig().run { a.plugins.listWorks = true; b.plugins.listWorks = true; try { test() } finally { close() } }
    private fun AskRig.until(what: String, done: () -> Boolean) {
        repeat(500) { idle(); if (done()) return; Thread.sleep(10) }
        throw AssertionError("never: $what")
    }
    private fun AskRig.check(side: AskSide = a): PluginState {
        val job = vm.pluginChecks.check(side.server.id); until("checked") { job.isCompleted }
        return vm.pluginChecks.state(side.server.id, p)
    }
    private fun AskRig.run(act: PluginAct, side: AskSide = a): PluginWork {
        vm.pluginChecks.run(side.server.id, p, act)
        until("done") { vm.pluginChecks.work(side.server.id, p)?.running == false }
        repeat(20) { idle(); Thread.sleep(5) }
        return checkNotNull(vm.pluginChecks.work(side.server.id, p))
    }
    private val AskRig.opened get() = vm.waiting.code.setup?.server?.id

    @Test fun aNewToolThatWasLinkedByHandWaitsForItsKey() = rig {
        check() // which reads what the app brings along
        a.plugins.herdr[p.id] = FakePlugins.Entry(vm.pluginChecks.bundled(p)!!, true, "/home/dev/" + p.home)
        a.plugins.links += "user-totp"
        a.codeTool.beside = "key: present\nlocked out: no\n"
        val state = check() as PluginState.Installed
        assertTrue(state.newer == null && state.less == null)
        vm.waiting.code.refresh(a.server.id); until("asked") { vm.waiting.code.answered(a.server.id) }
        val now = vm.waiting.code.status.getValue(a.server.id)
        assertTrue(now.waits && now.tool.endsWith("/bin/demo-totp"))
    }

    @Test fun aRemoveTakesTheLinkFirstAndSaysThatTheKeyStays() = rig {
        assertFalse(run(PluginAct.INSTALL).failed)
        assertEquals(setOf("user-totp"), a.plugins.links)
        assertEquals("the link is made last", true, "# link-make" in a.plugins.ran.last())
        a.plugins.ran.clear()
        assertEquals("Removed. The key for your codes is still on the server.", run(PluginAct.REMOVE).text)
        assertEquals(emptySet<String>(), a.plugins.links)
        assertTrue("# link-remove" in a.plugins.ran.first() && "'unlink'" in a.plugins.ran.last())
        assertTrue(check() is PluginState.Absent)
        val asks = pluginConfirmation(p, PluginAct.REMOVE, PluginState.Installed("1.0.0", true), "Desk", "dev", "1.0.0")
        assertTrue(asks, "The key for your codes stays on the server too" in asks && "deletes its own link in ~/.local/bin" in asks)
        assertTrue("a link to its program in ~/.local/bin" in pluginConfirmation(p, PluginAct.INSTALL, PluginState.Absent(), "Desk", "dev", "1.0.0"))
    }

    @Test fun aServerWithItsOwnToolCountsAsInstalledAndIsLeftAlone() = rig {
        a.plugins.theirs += "user-totp"
        assertEquals(PluginState.Installed(null, true, theirs = true), check())
        assertTrue(run(PluginAct.INSTALL).failed)
        assertEquals("nothing was written or run", emptyList<String>(), a.plugins.ran)
        assertEquals(emptySet<String>(), a.plugins.uploaded.keys)
        assertNull(opened)
    }

    /** 2.3.5 (the user: "The app should have prompted to update the tool ... but didn't"). */
    @Test fun anOlderToolIsUpdatedByOneBesideItAndThenTheKeyIsOffered() = rig {
        a.plugins.theirs += "user-totp"; a.plugins.older += "user-totp"
        a.codeTool.plain = "key: present\nlocked out: no\n"
        val state = check() as PluginState.Installed
        assertTrue(state.theirs && state.newer == vm.pluginChecks.bundled(p))
        val asks = pluginConfirmation(p, PluginAct.UPDATE, state, "Desk", "dev", state.newer)
        assertTrue(asks, "never changes, renames or deletes it" in asks && "a link to its program" !in asks)
        a.codeTool.plain = null; a.codeTool.beside = "key: present\nlocked out: no\n"
        val done = run(PluginAct.UPDATE)
        assertFalse(done.text, done.failed)
        assertTrue(done.text, "beside the older tool" in done.text)
        assertTrue("no link is made and none is taken away", a.plugins.links.isEmpty() && a.plugins.ran.none { "# link-" in it } && "# start-beside" in a.plugins.ran.last())
        val now = check() as PluginState.Installed
        assertTrue(!now.theirs && now.newer == null && now.less == OLDER_BESIDE)
        assertEquals(a.server.id, opened)
        // Nothing on another server, so the older tool's own key file is what is offered.
        until("looked") { !vm.waiting.code.looking }
        assertEquals(listOf(a.server.id to true), vm.waiting.code.sources.filter { it.note == null }.map { it.server.id to it.file })
    }

    @Test fun aNewToolThatDoesNotStartIsTakenBack() = rig {
        a.plugins.theirs += "user-totp"; a.plugins.older += "user-totp"; check()
        a.plugins.linkMakeError = "The program does not start on this server."
        val done = run(PluginAct.UPDATE)
        assertTrue(done.text, done.failed && "Everything is again as it was." in done.text)
        assertNull(opened)
    }

    @Test fun theAppFindsItsOwnToolAndTheOlderOneBesideIt() = home { home ->
        val ours = File(home, p.home + "/user-totp").path
        fun found() = sh(home, codeToolsCommand())
        assertEquals(127 to "", found())
        val old = tool(File(home, "bin/demo-totp"))
        assertEquals(0 to old.path, found())
        install(home).setExecutable(true)
        assertEquals("no link yet", 0 to "ours $ours\n${old.path}", found())
        // As somebody makes it by hand: the link is the same tool, not a second one.
        link(home).parentFile.mkdirs(); Files.createSymbolicLink(link(home).toPath(), File(ours).toPath())
        assertEquals(0 to "ours $ours\n${old.path}", found())
        assertEquals("link-user-totp", sh(home, linkProbe(p)).second)
        old.delete()
        assertEquals("ours $ours", found().second)
    }

    @Test fun aPluginWithoutItsLinkCanBeInstalledAgain() = rig {
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + p.home)
        assertTrue((check() as PluginState.Absent).less!!.startsWith("Its command is missing"))
        assertFalse(run(PluginAct.INSTALL).failed)
        assertTrue(check() is PluginState.Installed)
    }

    @Test fun anInstallOpensTheSetupOnceWhereThereIsNoCode() = rig {
        run(PluginAct.INSTALL)
        assertEquals(a.server.id, opened)
        assertEquals("the install makes no key", 0, a.codeTool.made)
        vm.waiting.code.close(); until("closed") { opened == null }
        check(); repeat(20) { idle() }
        assertNull("a look opens nothing", opened)
        assertEquals(com.billmongan.herdrdroid.questions.CodeState.NONE, vm.waiting.code.status[a.server.id]?.state)
    }

    @Test fun aCodeThatIsThereIsNeverReplaced() = rig {
        a.codeTool.active = "s7"
        assertFalse(run(PluginAct.INSTALL).failed)
        assertNull(opened); assertEquals("s7", a.codeTool.active)
    }

    @Test fun anUpdateAFailedInstallAndAnUnreadableStateOpenNothing() = rig {
        a.plugins.linkMakeError = "The program does not start on this server."
        assertTrue("does not start" in run(PluginAct.INSTALL).text); assertNull(opened)
        a.plugins.linkMakeError = null
        a.codeTool.old = true
        assertFalse(run(PluginAct.INSTALL).failed); assertNull(opened)
        a.codeTool.old = false
        assertFalse(run(PluginAct.UPDATE).failed); assertNull(opened)
    }

    @Test fun twoServersComeOneAfterTheOther() = rig {
        run(PluginAct.INSTALL); run(PluginAct.INSTALL, b)
        assertEquals(a.server.id, opened)
        vm.waiting.code.close(); until("the second") { opened == b.server.id }
        vm.waiting.code.close(); repeat(20) { idle() }
        assertNull(opened)
    }

    // ---- something of the user's in the way ----

    @Test fun anEditedFileIsAskedAboutBeforeAnythingIsWritten() = rig {
        val q = AppPlugin.APPROVALS
        fun go(vararg agreed: String): PluginWork { vm.pluginChecks.run(a.server.id, q, PluginAct.INSTALL, agreed.toSet()); until("done") { vm.pluginChecks.work(a.server.id, q)?.running == false }; return vm.pluginChecks.work(a.server.id, q)!! }
        val mine = "0".repeat(64)
        a.plugins.edited["approvals/approvals.py"] = mine
        val asks = go().asks.single()
        assertEquals("approvals.py", asks.file)
        assertEquals(emptyList<String>(), a.plugins.ran); assertEquals(emptySet<String>(), a.plugins.uploaded.keys)
        vm.pluginChecks.keepMine(a.server.id, q); idle()
        assertTrue("nothing was installed" in vm.pluginChecks.work(a.server.id, q)!!.text)
        assertEquals("keeping changes nothing", emptyList<String>(), a.plugins.ran)
        a.plugins.edited["approvals/approvals.py"] = "1".repeat(64)
        assertEquals("a yes counts only for the file that was shown", 1, go(asks.id).asks.size)
        val done = go("approvals.py " + "1".repeat(64))
        assertFalse(done.text, done.failed)
        assertTrue(done.text, "Your old files are in ~/.local/share/herdrdroid/plugins/approvals/backup-20260102-030405." in done.text)
    }

    @Test fun anEditedReadmeCanStay() = rig {
        a.plugins.edited["approval-code/README.md"] = "0".repeat(64)
        assertEquals("README.md", run(PluginAct.INSTALL).asks.single().file)
        vm.pluginChecks.keepMine(a.server.id, p); until("done") { vm.pluginChecks.work(a.server.id, p)?.running == false }
        assertTrue("approval-code/user-totp" in a.plugins.uploaded && "approval-code/README.md" !in a.plugins.uploaded)
    }

    /** An update that stops to ask goes on as an update: it turns nothing on, opens nothing and says Updated. */
    @Test fun anUpdateThatAskedStaysAnUpdate() {
        for (keep in listOf(false, true)) rig {
            val q = AppPlugin.APPROVALS
            fun ended(): PluginWork { until("done") { vm.pluginChecks.work(a.server.id, q)?.running == false }; return vm.pluginChecks.work(a.server.id, q)!! }
            a.plugins.herdr[q.id] = FakePlugins.Entry("0.1.0", true, "/home/dev/" + q.home, PluginFiles.OLD)
            check()
            a.plugins.edited["approvals/README.md"] = "0".repeat(64)
            vm.pluginChecks.run(a.server.id, q, PluginAct.UPDATE)
            val asked = ended()
            assertEquals(PluginAct.UPDATE, asked.act)
            if (keep) vm.pluginChecks.keepMine(a.server.id, q) else vm.pluginChecks.run(a.server.id, q, asked.act, agreed = asked.asks.map { it.id }.toSet())
            val done = ended()
            assertTrue("$keep ${done.text}", !done.failed && done.text.startsWith("Updated and checked."))
            assertFalse("a setting that was off stays off", "Turned on" in done.text || a.server.id in vm.approvalNoticeServers)
        }
    }

    @Test fun aCopyInAFolderOfTheUsersOwnIsAskedAboutAndCanBeUsed() = rig {
        check()
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.1.0", true, "/work/mine")
        val q = AppPlugin.APPROVALS
        vm.pluginChecks.run(a.server.id, q, PluginAct.INSTALL); until("asked") { vm.pluginChecks.work(a.server.id, q)?.running == false }
        assertEquals("/work/mine", vm.pluginChecks.work(a.server.id, q)!!.asks.single().root)
        vm.pluginChecks.keepMine(a.server.id, q); until("kept") { vm.pluginChecks.work(a.server.id, q)?.running == false }
        assertEquals("Your copy stays, and the app uses it.", vm.pluginChecks.work(a.server.id, q)!!.text)
        assertEquals("/work/mine", a.plugins.herdr.getValue(q.id).root)
    }

    // ---- the commands in a real shell, with a made-up home ----

    private fun home(test: (File) -> Unit) {
        val home = Files.createTempDirectory("tool-home").toFile()
        try { test(home) } finally { home.deleteRecursively() }
    }
    private fun sh(home: File, command: String): Pair<Int, String> {
        val run = ProcessBuilder("sh", "-c", command).apply { environment()["HOME"] = home.path }.redirectErrorStream(true).start()
        val said = run.inputStream.bufferedReader().readText()
        return run.waitFor() to said.trim()
    }
    private fun install(home: File) = File(repo, p.source + "/user-totp").copyTo(File(home, p.home + "/user-totp"), overwrite = true)
    private fun link(home: File) = File(home, ".local/bin/user-totp")
    private fun tool(file: File, text: String = "mine") = file.apply { parentFile.mkdirs(); writeText(text); setExecutable(true) }

    @Test fun theLinkIsMadeOnceAndTakenAway() = home { home ->
        install(home)
        assertEquals(0 to "", sh(home, linkProbe(p)).let { it.first * 0 to it.second })
        for (said in listOf("link-made", "")) { assertEquals(0 to "", sh(home, linkCheckCommand(p))); assertEquals(0 to said, sh(home, linkCommand(p))) }
        assertEquals(File(home, p.home + "/user-totp").path, Files.readSymbolicLink(link(home).toPath()).toString())
        assertEquals("link-user-totp", sh(home, linkProbe(p)).second)
        assertEquals("starting it for the check saves nothing", false, File(home, ".local/state").exists())
        val key = tool(File(home, ".local/state/user-totp/state.json"), "{}")
        assertEquals(0 to "", sh(home, unlinkCommand(p)))
        assertFalse(Files.exists(link(home).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(key.exists() && File(home, p.home + "/user-totp").exists())
    }

    @Test fun nothingOfTheUsersIsReplacedOrRemoved() = home { home ->
        install(home)
        fun kept(what: String, probe: String) {
            val before = Files.readAttributes(link(home).toPath(), "unix:ino", java.nio.file.LinkOption.NOFOLLOW_LINKS)
            assertTrue(what, sh(home, linkCheckCommand(p)).first in setOf(1, 3))
            assertEquals(what, 1, sh(home, linkCommand(p)).first)
            assertEquals(what, 0, sh(home, unlinkCommand(p)).first)
            assertEquals(what, before, Files.readAttributes(link(home).toPath(), "unix:ino", java.nio.file.LinkOption.NOFOLLOW_LINKS))
            assertEquals(what, probe, sh(home, linkProbe(p)).second)
        }
        File(home, p.home + "/user-totp").setExecutable(true)
        val beside = "theirs-user-totp\nbeside-user-totp\nolder-user-totp"
        tool(link(home)); kept("a program", beside)
        link(home).setExecutable(false); kept("a file that can't run", "")
        link(home).delete(); Files.createSymbolicLink(link(home).toPath(), tool(File(home, "mine/totp")).toPath()); kept("a link of the user's own", beside)
        link(home).delete(); Files.createSymbolicLink(link(home).toPath(), File(home, "gone").toPath()); kept("a link to nothing", "")
    }

    @Test fun aToolUnderAnotherNameIsTheServersOwn() = home { home ->
        install(home); tool(File(home, "bin/demo-totp"))
        assertEquals("theirs-user-totp\nolder-user-totp", sh(home, linkProbe(p)).second)
        // One that answers as the app's does is no older one.
        tool(File(home, "bin/demo-totp"), "#!/bin/sh\necho '{\"copies\": true}'\n")
        assertEquals("theirs-user-totp", sh(home, linkProbe(p)).second)
        val (exit, said) = sh(home, linkCheckCommand(p))
        assertTrue(said, exit == 1 && "has its own copy" in said)
    }

    @Test fun aProgramThatDoesNotStartGetsNoLink() = home { home ->
        tool(File(home, p.home + "/user-totp"), "#!/no/such/python\n")
        val (exit, said) = sh(home, linkCommand(p))
        assertTrue(said, exit == 1 && "does not start on this server" in said)
        assertFalse(Files.exists(link(home).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
    }
}
