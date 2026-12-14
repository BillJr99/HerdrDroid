package com.billmongan.herdrdroid.herdr

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ui.SlashCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Junie (JetBrains Junie CLI 26.12.1) as a supported agent (2.2.17). Herdr status is primary;
 * the screen is the fallback for blocked and for a pane herdr does not know.
 *
 * Fixtures are real captures from a sanitized pane (outputs/hd2217/junie), copied to
 * captures/hd2217-junie. The approval fixture is real; the "Allow viewing files?" variant is not
 * captured and is not asserted here.
 */
@RunWith(AndroidJUnit4::class)
class JunieNative2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val server = Server(id = "fixture-junie", name = "Lab", host = "127.0.0.1", port = 1, user = "fixj", herdrPath = "/fixture/herdr")
    private val herdr = Herdr(HerdrSsh("127.0.0.1", 1, "fixj", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, null)
    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2217-junie/$name")).readText()
    private val idle = res("fixture-idle.txt")
    private val thinking = res("fixture-working-thinking.txt")
    private val sending = res("fixture-working-sending.txt")
    private val tool = res("fixture-working-tool.txt")
    private val result = res("fixture-task-result.txt")
    private val permission = res("fixture-permission.txt")
    private val sessionPermission = res("fixture-permission-session.txt")

    private fun statusOf(status: String) = when (status) {
        "blocked" -> Status.NEEDS_YOU
        "working" -> Status.WORKING
        "done" -> Status.DONE
        "idle" -> Status.IDLE
        else -> Status.UNKNOWN
    }

    private fun pane(status: String = "unknown") =
        Pane("w2:pNative", "w2:t1", "w2", "junie", statusOf(status), "junie", "/home/user/work/junie",
            tabLabel = "junie", sessionId = null, terminalId = "t1")

    private fun paneJson(agent: String?, tabLabel: String, status: String = "unknown"): TuiPaneList {
        val agentField = if (agent == null) "\"agent\":null" else "\"agent\":\"$agent\""
        val panes = """{"result":{"panes":[{"pane_id":"w2:p1","tab_id":"w2:t1","workspace_id":"w2","terminal_id":"t1",""" +
            """$agentField,"agent_status":"$status","terminal_title_stripped":"user@host: ~/work/junie",""" +
            """"foreground_cwd":"/home/user/work/junie"}]}}"""
        val tabs = """{"result":{"tabs":[{"tab_id":"w2:t1","label":"$tabLabel"}]}}"""
        return herdr.parseTuiPaneList("$panes\n@@herdrdroid-tabs@@ 0\n$tabs")
    }

    @Test fun namesAndKinds() {
        assertEquals("junie", canonicalAgent("junie"))
        assertEquals("junie", canonicalAgent("junie-cli"))
        assertEquals("junie", canonicalAgent("jetbrains-junie"))
        assertEquals("Junie", Pane("p", "t", "w", "junie", Status.IDLE, "junie", "/").agentName)
        assertFalse("herdr 0.9.5 rejects --kind junie; launch via pane run", "junie" in HERDR_KINDS)
        assertNull("Junie restart must use pane run, not --kind junie", AgentUpdates.spec("junie")?.herdrKind)
        assertTrue("junie" in INSTALLED_AGENT_NAMES)
        val junieCaps = QuestionCaptures.all().filter { it.id.startsWith("captures/hd2217-junie/") }
        assertTrue("expected junie captures in inventory", junieCaps.isNotEmpty())
        assertTrue("junie captures must resolve to agent=junie: ${junieCaps.map { it.agent }}", junieCaps.all { it.agent == "junie" })
    }

    @Test fun tabLabelFallback() {
        assertEquals("junie", agentFromTabLabel("junie"))
        assertEquals("junie", agentFromTabLabel("junie-tmp1"))
        assertEquals("junie", agentFromTabLabel("junie-2"))
        assertNull(agentFromTabLabel("juniex"))
        assertNull(agentFromTabLabel("juni"))
        assertEquals("vibe", agentFromTabLabel("vibe"))
    }

    @Test fun tabLabelFallbackThroughPaneList() {
        assertEquals("junie", paneJson(null, "junie").panes.single().agent)
        assertEquals("junie", paneJson(null, "junie-tmp1").panes.single().agent)
        assertEquals("junie", paneJson(null, "junie-2").panes.single().agent)
        assertNull(paneJson(null, "juniex").panes.single().agent)
        assertNull(paneJson(null, "juni").panes.single().agent)
    }

    @Test fun herdrStatusMappingThroughPaneList() {
        assertEquals(Status.WORKING, paneJson("junie", "junie", "working").panes.single().status)
        assertEquals(Status.NEEDS_YOU, paneJson("junie", "junie", "blocked").panes.single().status)
        assertEquals(Status.IDLE, paneJson("junie", "junie", "idle").panes.single().status)
        assertEquals(Status.DONE, paneJson("junie", "junie", "done").panes.single().status)
    }

    @Test fun screenFallback() {
        assertEquals("junie", screenAgent(idle))
        assertEquals("junie", screenAgent(thinking))
        assertNull(screenAgent("user@host:~$"))
        assertNull(screenAgent(""))
    }

    @Test fun footerModelAndHeader() {
        assertEquals("Junie Lite JetBrains AI", footerModel("junie", idle))
        assertEquals("Junie Lite JetBrains AI", footerModel("junie", thinking))
        assertEquals("Junie Lite JetBrains AI", headerModel("junie", null, thinking))
    }

    @Test fun workingAndIdleFromTheScreen() {
        assertTrue(composerFooterSaysWorking(thinking))
        assertTrue(composerFooterSaysWorking(sending))
        assertTrue(composerFooterSaysWorking(tool))
        assertFalse(composerFooterSaysWorking(idle))
        assertFalse(composerFooterSaysWorking(result))
        val unknown = pane()
        val marked = markScreenNeedsYou(listOf(unknown), mapOf(unknown.id to idle)).single()
        assertEquals(Status.IDLE, marked.status)
        val workingPane = pane()
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(workingPane), mapOf(workingPane.id to thinking)).single().status)
        assertNull(detectPrompt(idle, blocked = true, agent = "junie"))
    }

    @Test fun placeholdersAreNotDrafts() {
        assertNull(paneDraftOf(idle, "junie"))
        assertNull(paneDraftOf(thinking, "junie"))
        assertNull(paneDraftOf(result, "junie"))
        assertEquals("", inputLineOf(idle, "junie"))
        assertEquals("", inputLineOf(thinking, "junie"))
        assertTrue(isComposerHint("junie", "What can I do?"))
        assertTrue(isComposerHint("junie", "Type your prompt..."))
        assertNull(stuckComposerDraft(idle, "junie"))
    }

    @Test fun herdrStatusIsTakenAsIs() {
        assertEquals(Status.WORKING, pane("working").status)
        assertEquals(Status.NEEDS_YOU, pane("blocked").status)
        assertEquals(Status.IDLE, pane("idle").status)
        assertEquals(Status.DONE, pane("done").status)
        assertNull(QuotaProfiles.forAgent("junie"))
        assertTrue(parseQuota(idle).isEmpty())
    }

    @Test fun permissionDialogBecomesACard() {
        val prompt = detectPrompt(permission, blocked = true, agent = "junie")
        assertNotNull(prompt)
        assertEquals("Allow running this command?", prompt!!.question)
        assertEquals(listOf("Allow once", "Always allow", "Deny", "Or reject with a reason"), prompt.choices.map { it.label })
        assertEquals("1", prompt.selected)
        assertEquals(listOf("enter"), menuKeys(prompt, prompt.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(prompt, prompt.choices[1]))
        assertEquals(listOf("down", "down", "enter"), menuKeys(prompt, prompt.choices[2]))
        // The dialog beats herdr's working/idle while it is on screen.
        val working = pane("working")
        assertEquals(Status.NEEDS_YOU, markScreenNeedsYou(listOf(working), mapOf(working.id to permission)).single().status)
        val idlePane = pane("idle")
        assertEquals(Status.NEEDS_YOU, markScreenNeedsYou(listOf(idlePane), mapOf(idlePane.id to permission)).single().status)
    }

    @Test fun allowForSessionPermissionBecomesQuestionCard() {
        val prompt = detectPrompt(sessionPermission, blocked = true, agent = "junie")
        assertNotNull(prompt)
        assertEquals("Allow running this command?", prompt!!.question)
        assertEquals(listOf("Allow once", "Allow for session", "Deny", "Or reject with a reason"), prompt.choices.map { it.label })
        assertEquals(listOf("1", "2", "3", "4"), prompt.choices.map { it.keys })
        assertEquals("1", prompt.selected)
        val working = pane("working")
        assertEquals(Status.NEEDS_YOU, markScreenNeedsYou(listOf(working), mapOf(working.id to sessionPermission)).single().status)
    }

    @Test fun keysAndCommands() {
        assertEquals(listOf("esc"), stopKeys("junie"))
        assertNotNull(SessionControls.forAgent("junie"))
        assertTrue(SlashCommands.forAgent("junie").isNotEmpty())
        assertFalse(Backgrounding.supported("junie"))
    }

    @Test fun workingThatLeavesNoEscRowShowsIdleAfterTwoReads() {
        // A cancelled or chat-type turn can leave herdr at working with no Junie working row.
        val pane = pane("working").copy(id = "w2:pNativeStuck")
        val first = markScreenNeedsYou(listOf(pane), mapOf(pane.id to result)).single()
        assertEquals(Status.WORKING, first.status)
        val second = markScreenNeedsYou(listOf(pane), mapOf(pane.id to result)).single()
        assertEquals(Status.IDLE, second.status)
        // A working row resets the count.
        markScreenNeedsYou(listOf(pane), mapOf(pane.id to thinking)).single()
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(pane), mapOf(pane.id to result)).single().status)
    }

    @Test fun dialogBetweenSpinnerFreeReadsResetsTheMissCount() {
        // Round 2 M1: a dialog observed between two spinner-free WORKING reads
        // must clear the count, or the second read falsely shows Idle.
        val pane = pane("working").copy(id = "w2:pNativeDialog")
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(pane), mapOf(pane.id to result)).single().status)
        assertEquals(Status.NEEDS_YOU, markScreenNeedsYou(listOf(pane), mapOf(pane.id to permission)).single().status)
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(pane), mapOf(pane.id to result)).single().status)
    }

    @Test fun occupantChangeOnReusedPaneIdResetsTheMissCount() {
        // Round 4 L1: a reused pane id under a new occupant must start its miss count clean.
        val oldOccupant = pane("working").copy(id = "w2:pNativeReuse", terminalId = "term-1", sessionId = "sess-1")
        val newOccupant = oldOccupant.copy(terminalId = "term-2", sessionId = "sess-2")
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(oldOccupant), mapOf(oldOccupant.id to result)).single().status)
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(newOccupant), mapOf(newOccupant.id to result)).single().status)
        assertEquals(Status.IDLE, markScreenNeedsYou(listOf(newOccupant), mapOf(newOccupant.id to result)).single().status)
    }

    @Test fun footerModelReadsTheChipFromTheTailItIsGiven() {
        // The drawer reads a 12-line tail, not the whole screen: the chip is there when the footer is.
        val toolTail = tool.lines().takeLast(12).joinToString("\n")
        assertEquals("Junie Lite JetBrains AI", footerModel("junie", toolTail))
        val idleTail = idle.lines().takeLast(12).joinToString("\n")
        assertEquals("Junie Lite JetBrains AI", footerModel("junie", idleTail))
        // A tail with no footer (the permission dialog) gives no chip, not a stale one.
        val permissionTail = permission.lines().takeLast(12).joinToString("\n")
        assertNull(footerModel("junie", permissionTail))
    }

    @Test fun drawerModelComesFromTheFooter() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val pane = Pane("1", "w1:t1", "w1", "junie", Status.IDLE, "", "/fixture/junie", tabLabel = "junie", sessionId = "s1", terminalId = "t1")
            state(vm, "servers", listOf(server))
            state(vm, "current", server)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane))
            record(vm, pane, idle.lines().takeLast(12).joinToString("\n"), 1)
            assertEquals("Junie Lite JetBrains AI", vm.modelFor(server.id, "1"))
        } finally {
            vm.clearForTest()
        }
    }

    private fun record(vm: AppViewModel, p: Pane, screen: String, sequence: Long) {
        val m = AppViewModel::class.java.getDeclaredMethod("recordModelFooter", String::class.java, Pane::class.java,
            String::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
        m.invoke(vm, server.id, p, screen, sequence)
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }

    @Test fun herdrJsonWithAgentParses() {
        val pane = pane()
        assertEquals("junie", pane.agent)
        assertEquals("Junie", pane.agentName)
    }
}
