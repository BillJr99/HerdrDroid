package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** The folder suggestion must leave the Goal editable and Review reachable on an Android device. */
class SplitFolderSettleDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val originalDark = Palette.dark
    private lateinit var rig: SplitDeviceRig

    @After fun clean() {
        rule.runOnUiThread {
            if (::rig.isInitialized) rig.vm.clearForTest()
            Palette.dark = originalDark
        }
    }

    private fun folderAndGoal(dark: Boolean, fontScale: Float) {
        rule.runOnUiThread { rig = SplitDeviceRig() }
        rule.setContent {
            HerdrTheme(dark = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Surface { SessionDrawer(rig.vm, opening = false) }
                }
            }
        }
        rule.onNodeWithText("＋ New task").performClick()
        rule.onNodeWithText("Folder").performScrollTo().performTextReplacement("~/demo")
        rule.onNodeWithText("~/demo").assertExists()
        rule.onNodeWithText("demo").performScrollTo().assertExists()
        rule.onNodeWithText("Goal").performScrollTo().performTextInput("Write a planting guide")
        rule.onNodeWithText("Write a planting guide").assertExists()
        rule.waitUntil(10_000) {
            rule.runOnIdle { rig.vm.newTask.kind != null && rig.vm.newTask.git != null }
        }
        rule.onNodeWithText("Review").assertIsEnabled()
    }

    @Test fun folderFocusAndSuggestionSettleLargeText() = folderAndGoal(dark = false, fontScale = 2f)

    @Test fun folderFocusAndSuggestionSettleDark() = folderAndGoal(dark = true, fontScale = 1f)

    /**
     * A fake computer for New task: answers the sheet's reads, records
     * nothing, reaches no network. After NewTaskRig (test source set).
     */
    private class SplitDeviceRig : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        override var connection: Any? = Any()
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1,
            user = "fixture", herdrPath = "/fixture/herdr")

        init {
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            vm.holdReconnectForTest()
            set("herdr", Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("servers", listOf(server))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "~/demo", terminalId = "t1", scrollOffset = 0)))
        }

        private fun set(name: String, value: Any?) =
            AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, value)

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) {
            (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
        }

        private fun ok(out: String) = ExecResult(0, out, "")

        override suspend fun bulk(command: String) = ok(when {
            // installedAgents: the sheet's agent list.
            "bash -lc" in command -> "claude\ncodex\n"
            else -> ""
        })

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ok(when {
            // discoverBoard: no board plugin installed.
            "'plugin' 'list'" in command -> """{"result":{"plugins":[]}}"""
            // checkNewTaskFolder: not a git repository; the switch explains itself.
            "rev-parse" in command -> "NOTREPO\n"
            else -> ""
        })

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) =
            ExecResult(1, "", "not on this computer")
    }
}
