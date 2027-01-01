package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ui.PluginButton
import com.billmongan.herdrdroid.ui.pluginButton
import com.billmongan.herdrdroid.ui.pluginStateText
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * hd-plugins-install-only-0101: remove Manage and beside modes; Install replaces external copies cleanly,
 * moves old copies to ~/.local/share/herdrdroid/replaced/<plugin>-<stamp>/, keeps git/shared/foreign files safe,
 * and rolls back on any failure.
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

    @Test fun confirmationNamesReplacedCopyDestinationAndPreservedData() {
        val own = PluginState.Installed("1.0.0", enabled = true, own = "/home/dev/custom/approvals")
        val msg = pluginConfirmation(AppPlugin.APPROVALS, PluginAct.INSTALL, own, "Desk", "dev", "1.2.0")
        assertTrue("names replaced destination: $msg", "~/.local/share/herdrdroid/replaced/" in msg)
        assertTrue("reassures data stays: $msg", "settings" in msg.lowercase() && "requests" in msg.lowercase())
        assertFalse("no Manage mention: $msg", "Manage" in msg)

        val theirs = PluginState.Installed(null, enabled = true, theirs = true)
        val codeMsg = pluginConfirmation(AppPlugin.APPROVAL_CODE, PluginAct.INSTALL, theirs, "Desk", "dev", "1.1.0")
        assertTrue("names replaced destination: $codeMsg", "~/.local/share/herdrdroid/replaced/" in codeMsg)
        assertTrue("reassures keys stay: $codeMsg", "key" in codeMsg.lowercase())
        assertFalse("no beside wording: $codeMsg", "beside" in codeMsg.lowercase())
    }

    @Test fun disabledOutsidePluginInstallsDirectlyWithoutTurningOnFirst() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = false, root = "/home/dev/custom/approvals")
        val state = check(p) as PluginState.Installed
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, state, null))
        val done = runAct(p, PluginAct.INSTALL)
        assertFalse("disabled outside plugin installs cleanly: ${done.text}", done.failed)
        assertTrue("no second clash prompt for outside root", done.asks.isEmpty())
        assertTrue("names replaced destination: ${done.text}", "~/.local/share/herdrdroid/replaced/approvals-" in done.text)
        val after = check(p) as PluginState.Installed
        assertTrue("installed and enabled with our copy: $after", after.enabled && after.own == null && !after.theirs)
    }

    @Test fun gitCheckoutAndSharedFolderAreOnlyUnregisteredAndSaidSo() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/repo/plugins/approvals")
        a.plugins.moveFolderOutcome = "kept-git"
        check(p)
        val gitDone = runAct(p, PluginAct.INSTALL)
        assertFalse(gitDone.text, gitDone.failed)
        assertNull("git folder was not moved", a.plugins.movedFolder)
        assertTrue("says git checkout left in place: ${gitDone.text}", "git checkout" in gitDone.text)

        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/shared-dir")
        a.plugins.moveFolderOutcome = "kept-shared"
        check(p)
        val sharedDone = runAct(p, PluginAct.INSTALL)
        assertFalse(sharedDone.text, sharedDone.failed)
        assertNull("shared folder was not moved", a.plugins.movedFolder)
        assertTrue("says shared folder left in place: ${sharedDone.text}", "holds other files" in sharedDone.text)
    }

    @Test fun ownCommandAndPreviousManageCopyAreReplacedLeavingSingleCopy() = rig {
        val p = AppPlugin.APPROVAL_CODE
        a.plugins.theirs += "user-totp"
        val before = check(p) as PluginState.Installed
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, before, null))
        val done = runAct(p, PluginAct.INSTALL)
        assertFalse("replaces own command cleanly: ${done.text}", done.failed)
        assertTrue("app link is in place", "user-totp" in a.plugins.links)
        assertFalse("no external command remains", "user-totp" in a.plugins.theirs)
        val after = check(p) as PluginState.Installed
        assertTrue("single copy in use: $after", after.enabled && after.own == null && !after.theirs && after.less == null)

        // 2.3.23 Manage-switched server: our plugin folder already installed AND original command still present.
        a.plugins.theirs += "user-totp"
        val legacy = check(p) as PluginState.Installed
        assertTrue("legacy beside state shows theirs", legacy.theirs)
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, legacy, null))
        val cleaned = runAct(p, PluginAct.INSTALL)
        assertFalse(cleaned.text, cleaned.failed)
        assertFalse("original command moved away", "user-totp" in a.plugins.theirs)
        val finalState = check(p) as PluginState.Installed
        assertTrue("single clean copy after one Install: $finalState", finalState.enabled && finalState.own == null && !finalState.theirs && finalState.less == null)
    }

    @Test fun foreignFileInLocalBinIsLeftAloneAndSaidSo() = rig {
        val p = AppPlugin.APPROVAL_CODE
        a.plugins.foreignLinks += "user-totp"
        check(p)
        val done = runAct(p, PluginAct.INSTALL)
        assertTrue("refused when foreign file occupies name: ${done.text}", done.failed)
        assertTrue("says foreign file left alone: ${done.text}", "leaves it as it is" in done.text)
        assertTrue("nothing uploaded", a.plugins.uploaded.isEmpty())
        assertTrue("no link made", a.plugins.links.isEmpty())
    }

    @Test fun failureAtEachStepRollsEverythingBack() {
        // 1. New copy info fails before registration
        rig {
            val p = AppPlugin.APPROVALS
            a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/custom/approvals")
            a.plugins.script = { _, _ -> JSONObject().put("ok", false).put("error", JSONObject().put("message", "bad store")) }
            check(p)
            val done = runAct(p, PluginAct.INSTALL)
            assertTrue(done.text, done.failed && "Everything is again as it was." in done.text)
            assertEquals("/home/dev/custom/approvals", a.plugins.herdr.getValue(p.id).root)
            assertNull(a.plugins.movedFolder)
        }
        // 2. Register (herdr plugin link) fails
        rig {
            val p = AppPlugin.APPROVALS
            a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/custom/approvals")
            a.plugins.linkError = "herdr link failed"
            check(p)
            val done = runAct(p, PluginAct.INSTALL)
            assertTrue(done.text, done.failed && "Everything is again as it was." in done.text)
            assertEquals("/home/dev/custom/approvals", a.plugins.herdr.getValue(p.id).root)
            assertNull(a.plugins.movedFolder)
        }
        // 3. Link-make fails after old command moved -> old command restored!
        rig {
            val p = AppPlugin.APPROVAL_CODE
            a.plugins.theirs += "user-totp"
            a.plugins.linkMakeError = "ln failed"
            check(p)
            val done = runAct(p, PluginAct.INSTALL)
            assertTrue(done.text, done.failed && "Everything is again as it was." in done.text)
            assertTrue("old command restored", "user-totp" in a.plugins.theirs)
            assertTrue("no broken link left", a.plugins.links.isEmpty())
        }
        // 4. Move old folder fails -> registration and files rolled back!
        rig {
            val p = AppPlugin.APPROVALS
            a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/custom/approvals")
            a.plugins.moveFolderError = "permission denied"
            check(p)
            val done = runAct(p, PluginAct.INSTALL)
            assertTrue(done.text, done.failed && "Everything is again as it was." in done.text)
            assertEquals("old registration restored", "/home/dev/custom/approvals", a.plugins.herdr.getValue(p.id).root)
        }
    }

    @Test fun secondTapWhileRunningIsIgnored() = rig {
        val p = AppPlugin.APPROVALS
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val first = vm.pluginChecks.run(a.server.id, p, PluginAct.INSTALL)
        val second = vm.pluginChecks.run(a.server.id, p, PluginAct.INSTALL)
        assertNull("second tap ignored while first runs", second)
        gate.complete(Unit)
        until("first completes") { first?.isCompleted == true }
        assertFalse(vm.pluginChecks.work(a.server.id, p)!!.failed)
    }

    @Test fun twoServersInstallIndependently() = rig {
        val p = AppPlugin.APPROVAL_CODE
        a.plugins.theirs += "user-totp"
        b.plugins.theirs += "user-totp"
        check(p, a); check(p, b)
        val doneA = runAct(p, PluginAct.INSTALL, a)
        assertFalse(doneA.text, doneA.failed)
        assertTrue("server A has app link", "user-totp" in a.plugins.links)
        assertTrue("server B untouched", "user-totp" in b.plugins.theirs && b.plugins.links.isEmpty())
    }

    @Test fun connectionLostInMiddleFailsCleanlyThenRetrySucceeds() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", enabled = true, root = "/home/dev/custom/approvals")
        check(p)
        val gate = CompletableDeferred<Unit>()
        a.plugins.gate = gate
        val job = vm.pluginChecks.run(a.server.id, p, PluginAct.INSTALL)
        // Drop connection mid-install by replacing connection identity.
        a.connection = Any()
        gate.complete(Unit)
        until("failed on disconnect") { job?.isCompleted == true }
        val lost = checkNotNull(vm.pluginChecks.work(a.server.id, p))
        assertTrue("connection drop fails cleanly: ${lost.text}", lost.failed)

        // Retry on the new connection succeeds.
        val retried = runAct(p, PluginAct.INSTALL)
        assertFalse("retry succeeds: ${retried.text}", retried.failed)
        val after = check(p) as PluginState.Installed
        assertTrue(after.enabled && after.own == null)
    }

    // ---- real shell tests in a temp $HOME ----

    private fun home(test: (File) -> Unit) {
        val home = Files.createTempDirectory("plugin-replace-home").toFile()
        try { test(home) } finally { home.deleteRecursively() }
    }

    private fun sh(home: File, command: String): Pair<Int, String> {
        val run = ProcessBuilder("sh", "-c", command).apply { environment()["HOME"] = home.path }.redirectErrorStream(true).start()
        val said = run.inputStream.bufferedReader().readText()
        return run.waitFor() to said.trim()
    }

    @Test fun realShellMovesStandaloneFolderAndSymlinkWithoutFollowingAndLeavesGitAndSharedAlone() = home { home ->
        val p = AppPlugin.APPROVALS
        val stamp = "20270101-101500"
        val base = File(home, ".local/share/herdrdroid/replaced").apply { mkdirs() }
        fun writePending(path: String) = File(base, ".pending-${p.key}-$stamp").writeText(path)

        // 1. Standalone plugin-only folder -> moved with where.txt, and restore puts it back
        val standalone = File(home, "old-approvals").apply { mkdirs() }
        File(standalone, "approvals.py").writeText("# old")
        writePending(standalone.path)
        val (e1, o1) = sh(home, moveOldFolderCommand(p, stamp))
        assertEquals(o1, 0, e1)
        assertEquals("moved-folder", o1)
        assertFalse(standalone.exists())
        val rep = File(base, "${p.key}-$stamp")
        assertTrue(File(rep, "original/approvals.py").isFile)
        assertEquals("Moved from ${standalone.path}", File(rep, "where.txt").readText().trim())
        val (er1, _) = sh(home, moveOldFolderCommand(p, stamp, restore = true))
        assertEquals(0, er1)
        assertTrue("restored standalone folder", File(standalone, "approvals.py").isFile)

        // 2. Symlink -> moved itself, target untouched!
        val target = File(home, "real-target").apply { mkdirs() }
        File(target, "approvals.py").writeText("# target")
        val sym = File(home, "sym-approvals").toPath()
        Files.createSymbolicLink(sym, target.toPath())
        writePending(sym.toString())
        val (e2, o2) = sh(home, moveOldFolderCommand(p, stamp))
        assertEquals(o2, 0, e2)
        assertEquals("moved-link", o2)
        assertFalse(Files.exists(sym, LinkOption.NOFOLLOW_LINKS))
        assertTrue("symlink moved without following", Files.isSymbolicLink(File(rep, "original").toPath()))
        assertTrue("target untouched", File(target, "approvals.py").isFile)
        sh(home, moveOldFolderCommand(p, stamp, restore = true))

        // 3. Git checkout -> NOT moved
        val repoDir = File(home, "my-repo").apply { mkdirs() }
        File(repoDir, ".git").mkdirs()
        val gitPlugin = File(repoDir, "plugins/approvals").apply { mkdirs() }
        File(gitPlugin, "approvals.py").writeText("# git")
        writePending(gitPlugin.path)
        val (e3, o3) = sh(home, moveOldFolderCommand(p, stamp))
        assertEquals(o3, 0, e3)
        assertEquals("kept-git", o3)
        assertTrue("git folder untouched", File(gitPlugin, "approvals.py").isFile)

        // 4. Shared folder with extra files -> NOT moved
        val shared = File(home, "shared-dir").apply { mkdirs() }
        File(shared, "approvals.py").writeText("# shared")
        File(shared, "unrelated-notes.txt").writeText("keep me")
        writePending(shared.path)
        val (e4, o4) = sh(home, moveOldFolderCommand(p, stamp))
        assertEquals(o4, 0, e4)
        assertEquals("kept-shared", o4)
        assertTrue("shared folder untouched", File(shared, "unrelated-notes.txt").isFile)
    }

    @Test fun realShellMovesOwnCommandAndRefusesForeignFileWithoutSudo() = home { home ->
        val p = AppPlugin.APPROVAL_CODE
        val stamp = "20270101-101501"
        val localBin = File(home, ".local/bin/user-totp").apply {
            parentFile.mkdirs()
            writeText("#!/bin/sh\necho '{\"ok\": true}'\n")
            setExecutable(true)
        }
        val checkCmd = checkForeignLinksCommand(p)
        val moveCmd = moveOldLinksCommand(p, stamp)
        val restoreCmd = moveOldLinksCommand(p, stamp, restore = true)
        for (cmd in listOf(checkCmd, moveCmd, restoreCmd)) assertFalse("no sudo allowed", "sudo" in cmd)

        // Own command answering JSON info passes foreign check, moves to replaced/, and restores cleanly.
        assertEquals(0 to "", sh(home, checkCmd))
        assertEquals(0 to "moved-links", sh(home, moveCmd))
        assertFalse(Files.exists(localBin.toPath(), LinkOption.NOFOLLOW_LINKS))
        val rep = File(home, ".local/share/herdrdroid/replaced/${p.key}-$stamp")
        assertTrue(File(rep, "local-bin-user-totp").isFile)
        assertEquals("Moved from ${localBin.path}", File(rep, "where.txt").readText().trim())
        assertEquals(0, sh(home, restoreCmd).first)
        assertTrue(localBin.isFile)

        // Foreign file (not answering JSON info) is refused with exit 3 and exact inode untouched.
        localBin.writeText("#!/bin/sh\necho 'hello world'\n")
        val inode = Files.readAttributes(localBin.toPath(), "unix:ino", LinkOption.NOFOLLOW_LINKS)
        val (exit, out) = sh(home, checkCmd)
        assertEquals(3, exit)
        assertTrue(out, "leaves it as it is" in out)
        assertEquals(inode, Files.readAttributes(localBin.toPath(), "unix:ino", LinkOption.NOFOLLOW_LINKS))
    }
}
