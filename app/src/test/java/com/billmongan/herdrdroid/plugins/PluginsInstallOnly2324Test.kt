package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ui.PluginButton
import com.billmongan.herdrdroid.ui.pluginButton
import com.billmongan.herdrdroid.ui.pluginStateText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
        assertTrue("reassures data stays: $msg", "settings" in msg.lowercase() || "requests" in msg.lowercase())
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
        val after = check(p) as PluginState.Installed
        assertTrue("installed and enabled with our copy: $after", after.enabled && after.own == null && !after.theirs)
    }

    @Test fun ownCommandIsReplacedWithAppLinkLeavingSingleCopy() = rig {
        val p = AppPlugin.APPROVAL_CODE
        a.plugins.theirs += "user-totp"
        val before = check(p) as PluginState.Installed
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, before, null))
        val done = runAct(p, PluginAct.INSTALL)
        assertFalse("replaces own command cleanly: ${done.text}", done.failed)
        assertTrue("app link is in place", "user-totp" in a.plugins.links)
        assertFalse("no beside copy remains", "user-totp" in a.plugins.theirs)
        val after = check(p) as PluginState.Installed
        assertTrue("single managed copy in use: $after", after.enabled && after.own == null && !after.theirs && after.less == null)
    }
}
