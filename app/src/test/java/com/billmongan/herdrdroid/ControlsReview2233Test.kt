package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.PaneControls
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.agentListOn
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.detectUnnumberedMenu
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.herdr.stripAnsi
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33, from the review of the busy-pane changes: approve-all modes, other servers, permissions and lost replies. */
@RunWith(AndroidJUnit4::class)
class ControlsReview2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>()).also { it.menuWaitPollMs = 300 }
    private val rig = ControlRig(vm)
    private val w = "w1:p1"

    @After fun close() = rig.close()

    private val rows = listOf("⏵⏵ bypass permissions on", "⏵⏵ auto mode on", "⏸ manual mode on", "⏵⏵ accept edits on", "⏸ plan mode on")
    private fun frames(from: String, working: Boolean = true): List<String> {
        val at = rows.indexOfFirst { from in it }
        return (1..rows.size).map { claudeFrame(rows[(at + it) % rows.size], working) }
    }
    private fun claude(from: String, status: Status) =
        rig.open("claude", status, claudeFrame(rows.single { from in it }, status == Status.WORKING), frames(from, status == Status.WORKING))
    private fun mode() = PaneControls.modes("claude")!!.read(rig.fake.screen)

    // ---- Bypass --------------------------------------------------------------------------------

    @Test fun aWayPastBypassWaitsForTheTurnAndSaysWhy() {
        for ((from, to) in listOf("plan mode" to "auto", "accept edits" to "default")) {
            claude(from, Status.WORKING)
            vm.switchMode(w, to)
            rig.settle(20)
            assertEquals("$from: no key while it works", 0, rig.keys())
            assertTrue(vm.menuWaitWhy(w).orEmpty(), vm.menuWaitWhy(w).orEmpty().contains("approves everything"))
            assertNull(vm.error, vm.error)
            vm.cancelControlWait(vm.controlRows(w).single().key)
        }
    }

    @Test fun itGoesByItselfWhenTheTurnIsOver() {
        claude("plan mode", Status.IDLE)
        rig.status(Status.WORKING)
        val idle = rig.fake.screen
        rig.fake.screen = claudeFrame("⏸ plan mode on")
        vm.switchMode(w, "auto")
        rig.settle(10)
        assertEquals(0, rig.keys())
        rig.fake.screen = idle
        rig.status(Status.IDLE)
        rig.settle(60)
        assertEquals("${vm.error} ${vm.menuWaitWhy(w)}", 2, rig.keys())
        assertEquals("auto", mode())
        assertNull(vm.error, vm.error)
    }

    @Test fun leavingBypassAndTheBypassYouConfirmedGoAtOnce() {
        claude("bypass", Status.WORKING)
        vm.switchMode(w, "plan")
        rig.settle(60)
        assertEquals("${vm.error}", 4, rig.keys())
        assertEquals("plan", mode())
        claude("plan mode", Status.WORKING)
        vm.switchMode(w, "bypass")
        rig.settle(20)
        assertEquals("${vm.error}", 1, rig.keys())
        assertEquals("bypass", mode())
    }

    @Test fun whichWaysCanPassAnApproveAllMode() {
        val claude = PaneControls.modes("claude")!!
        fun passes(from: String, to: String) = PaneControls.mayPassApproveAll(claude, from, to)
        for (to in listOf("default", "accept edits", "auto")) assertTrue(to, passes("plan", to))
        for (from in listOf("auto", "default", "accept edits")) assertFalse(from, passes(from, "plan"))
        for (to in listOf("default", "accept edits", "plan", "auto")) assertFalse(to, passes("bypass", to))
        assertFalse(passes("plan", "bypass"))
        assertTrue(PaneControls.mayPassApproveAll(PaneControls.modes("vibe")!!, "accept edits", "default"))
        for (a in listOf("agy", "opencode")) assertFalse(a, PaneControls.mayPassApproveAll(PaneControls.modes(a)!!, "plan", "default"))
    }

    /** Between the app's look and the key, the mode is changed at the computer. */
    private fun movedTo(to: String, target: String) {
        rig.open("claude", Status.WORKING, claudeFrame(rows.single { "manual mode" in it }), frames(to))
        var moved = false
        rig.fake.hold = Pair({ c: String ->
            if (!moved && "'pane' 'list'" in c) { moved = true; rig.fake.screen = claudeFrame(rows.single { to in it }) }
            false
        }, CompletableDeferred())
        vm.switchMode(w, target)
        rig.settle(30)
        assertTrue(moved)
        assertNull(vm.error, vm.error)
    }

    @Test fun aModeChangedAtTheComputerMeanwhileGetsNoKeyThatWasForAnother() {
        movedTo("plan mode", "plan")
        assertEquals("already there", 0, rig.keys())
        assertEquals("plan", mode())
    }

    @Test fun theWayIsWorkedOutAgainFromTheModeItIsInNow() {
        movedTo("plan mode", "accept edits")
        assertEquals("the way now passes Bypass", 0, rig.keys())
        assertTrue(vm.menuWaitWhy(w).orEmpty(), vm.menuWaitWhy(w).orEmpty().contains("approves everything"))
        vm.cancelControlWait(vm.controlRows(w).single().key)
        movedTo("accept edits", "plan")
        assertEquals(1, rig.keys())
        assertEquals("plan", mode())
    }

    // ---- Another server ------------------------------------------------------------------------

    @Test fun aChangeHeldAfterTheServerChangedNeverGoesToTheOtherOne() {
        claude("auto mode", Status.WORKING)
        val read = CompletableDeferred<Unit>()
        rig.fake.hold = Pair({ c: String -> "'--source'" in c }, read)
        vm.switchMode(w, "plan")
        rig.idle()
        val other = rig.otherServer()
        read.completeExceptionally(IllegalStateException("read failed"))
        rig.settle(40)
        assertTrue("${other.commands}", other.commands.none { "'send-keys'" in it })
        assertEquals(0, rig.keys())
        rig.fake.hold = null
        rig.back()
        rig.settle(60)
        assertEquals("${vm.error} ${vm.menuWaitWhy(w)}", 3, rig.keys())
        assertTrue("${other.commands}", other.commands.none { "'send-keys'" in it })
    }

    @Test fun aConfirmedStopNeverGoesToTheOtherServer() {
        rig.open("kiro", Status.WORKING, box("kiro"))
        vm.runCommand(w, "/model sample")
        rig.settle(1)
        vm.askControlNow(vm.controlRows(w).single(), w)
        val read = CompletableDeferred<Unit>()
        rig.fake.hold = Pair({ c: String -> "'pane' 'list'" in c }, read)
        vm.confirmControlNow()
        rig.idle()
        val other = rig.otherServer()
        read.complete(Unit)
        rig.settle(4)
        assertTrue("${other.commands}", other.commands.none { "'send-keys'" in it })
        assertEquals(0, rig.keys())
    }

    /** The reply to a mode key is lost, and another server is opened before the mode is read again. */
    private fun lostThenAway(then: String) {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ accept edits on"))
        rig.fake.keyReplyLost = true
        vm.notice = null
        vm.switchMode(w, "plan")
        for (i in 0 until 20) if (rig.keys() == 0) rig.settle(1)
        assertEquals(1, rig.keys())
        rig.otherServer()
        rig.fake.screen = then
        rig.settle(40)
        assertNull(vm.error, vm.error)
        assertNull(vm.notice, vm.notice)
        assertTrue("${vm.sendNotices}", vm.sendNotices.none { it.serverId == "fixture-d" })
    }

    @Test fun anUnconfirmedModeIsSaidOfItsOwnServer() {
        lostThenAway(claudeFrame("⏵⏵ accept edits on"))
        assertTrue("${vm.sendNotices}", vm.sendNotices.single { it.serverId == rig.server.id }.text.contains("mode is not confirmed"))
    }

    @Test fun aConfirmedModeIsNotSaidOfTheServerOpenNow() = lostThenAway(claudeFrame("⏸ plan mode on"))

    @Test fun aListInAReplacementSessionIsNotClosed() {
        rig.open("claude", Status.WORKING, "  Select model\n\n  ❯ 1. Sample one\n    2. Sample two\n\n  Enter to confirm · Esc to exit")
        var reads = 0
        rig.fake.hold = Pair({ c: String -> if ("'--source'" in c && ++reads == 2) rig.fake.terminal = "t2"; false }, CompletableDeferred())
        vm.closeAgentMenu(w)
        rig.settle(12)
        assertTrue("$reads", reads >= 2)
        assertTrue("${rig.writes()}", rig.writes().isEmpty())
    }

    /**
     * [act] on the first server, whose [n]th command that [at] matches is held; the other server is opened meanwhile and the
     * command goes on (or [fail]s). Nothing of the first is said on the other: its text, or null, is what its own pane keeps.
     */
    private fun awayDuring(n: Int = 1, fail: Boolean = false, at: (String) -> Boolean, act: () -> Unit): String? {
        val read = CompletableDeferred<Unit>()
        var seen = 0
        rig.fake.hold = Pair({ c: String -> at(c) && ++seen == n }, read)
        vm.error = null
        vm.notice = null
        vm.sendNotices = emptyList()
        act()
        for (i in 0 until 60) if (seen < n) rig.settle(1)
        assertTrue("held: $seen", seen >= n)
        rig.idle()
        rig.otherServer()
        if (fail) read.completeExceptionally(IllegalStateException("the reply was lost")) else read.complete(Unit)
        rig.settle(8)
        assertNull(vm.error, vm.error)
        assertNull(vm.notice, vm.notice)
        assertTrue("${vm.sendNotices}", vm.sendNotices.none { it.serverId == "fixture-d" })
        return vm.sendNotices.singleOrNull { it.serverId == rig.server.id }?.text
    }

    @Test fun aModeResultIsNotSaidOfAServerOpenedDuringTheLastRead() {
        for (to in listOf("⏸ plan mode on", "⏵⏵ accept edits on")) for (fail in listOf(false, true)) {
            rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ accept edits on"), listOf(claudeFrame(to)))
            // Once the key went, the pane list is read only to see whose mode it was.
            val said = awayDuring(fail = fail, at = { "'pane' 'list'" in it && rig.keys() == 1 }) { vm.switchMode(w, "plan") }
            if ("plan" in to) assertNull(said) else assertTrue(said.orEmpty(), said.orEmpty().contains("Mode not changed to Plan"))
        }
    }

    @Test fun aThinkingFailureIsNotSaidOfAServerOpenedWhileTheListIsClosed() {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ auto mode on"))
        // After the command: the look for text left in the box, then the look for a list.
        awayDuring(n = 2, at = { "'--source'" in it && "'--lines' '60'" in it && rig.prompts().isNotEmpty() }) { vm.setThinking(w, "high") }
    }

    @Test fun aLostCommandIsSaidOfItsOwnServer() {
        rig.open("claude", Status.IDLE, claudeFrame("⏵⏵ auto mode on", working = false))
        val said = awayDuring(fail = true, at = { "'agent' 'prompt'" in it }) { vm.runCommand(w, "/model sample") }
        assertTrue(said.orEmpty(), said.orEmpty().contains("couldn't confirm it went in"))
    }

    @Test fun aStopThatDidNotGoIsSaidOfItsOwnServer() {
        rig.open("kiro", Status.WORKING, box("kiro"))
        vm.runCommand(w, "/model sample")
        rig.settle(1)
        vm.askControlNow(vm.controlRows(w).single(), w)
        val said = awayDuring(at = { "'pane' 'list'" in it }) { vm.confirmControlNow() }
        assertTrue(said.orEmpty(), said.orEmpty().contains("Not stopped"))
    }

    @Test fun aSessionSwitchThatFailedIsSaidOfItsOwnServer() {
        rig.open("hermes", Status.IDLE, "")
        val s = com.billmongan.herdrdroid.herdr.PastSession("20261222_000000_abcdef", "/fixture/state.db", 1, "Sample", 1)
        val said = awayDuring(fail = true, at = { "__sessions__" in it }) { vm.resumeHermesWhenReady(w, s) }
        assertNotNull(said)
    }

    // ---- Permissions ---------------------------------------------------------------------------

    private val permission = "  Bash command\n\n    ls sample\n\n  Do you want to proceed?\n  ❯ 1. Yes\n    2. No\n\n  Esc to cancel"

    @Test fun anOlderListOnTheScreenNeverMakesAPermissionAList() {
        val list = "  Select model\n\n  ❯ 1. Sample one\n    2. Sample two\n\n  Enter to confirm · Esc to exit"
        assertNotNull(agentListOn(list, "claude"))
        for (old in listOf("  Select model\n", "$list\n\n", "  Switch model\n\n● Done.\n\n")) {
            assertNull(old, agentListOn(old + permission, "claude"))
            rig.open("claude", Status.WORKING, old + permission)
            vm.closeAgentMenu(w)
            rig.settle(12)
            assertTrue("${rig.writes()}", rig.writes().isEmpty())
        }
    }

    /** No question mark, a heading of its own, and an older list's heading close above. */
    @Test fun aPermissionWithoutAQuestionMarkIsNeverAList() {
        val menus = mutableSetOf<String>()
        for ((agent, mark) in listOf("claude" to "❯", "codex" to "›", "muse" to "⟩", "kiro" to "❯"))
            for ((a, b) in listOf("1. Yes" to "2. No", "1. Run once" to "2. Skip", "Run it" to "Skip it", "Allow" to "Deny", "Sample" to "Other"))
                for (between in listOf("", "● Done.\n\n")) for (head in listOf("Allow this command", "Sample command")) {
                    val text = "  Select model\n\n$between  $head\n\n  $mark $a\n    $b\n\n  Esc to cancel"
                    if ((detectPrompt(text, true, agent)?.choices?.size ?: 0) >= 2 || detectUnnumberedMenu(text) != null) menus += agent
                    assertNull("$agent: $text", agentListOn(text, agent))
                }
        assertEquals("these do read as menus", setOf("claude", "codex", "muse", "kiro"), menus)
        rig.open("claude", Status.WORKING, "  Select model\n\n  Allow this command\n\n  ❯ 1. Run once\n    2. Skip\n\n  Esc to cancel")
        vm.closeAgentMenu(w)
        rig.settle(12)
        assertTrue("${rig.writes()}", rig.writes().isEmpty())
    }

    /** Every real list with a heading that reads as a menu is still closed; Hermes's first page has no such heading. */
    @Test fun theAgentsRealListsAreStillKnown() {
        val heading = Regex("""(?im)^[\s│]*(select|choose|switch) model\b|^\s*model name:""")
        val read = listOf("claude", "codex", "muse", "agy", "kiro", "pi", "vibe", "hermes").associateWith { a ->
            forPhone(stripAnsi(checkNotNull(javaClass.getResource("/screens/$a/live-2026-12-04-2215/$a-model-picker.ansi")).readText().replace("\r", "")))
        }
        val menus = read.filter { (a, t) -> heading.containsMatchIn(t) &&
            ((detectPrompt(t, true, a)?.choices?.size ?: 0) >= 2 || detectUnnumberedMenu(t) != null) }.keys
        assertTrue("$menus", menus.containsAll(listOf("claude", "codex", "muse", "agy", "pi")))
        assertEquals(menus.toList(), read.filter { (a, t) -> agentListOn(t, a) != null }.keys.toList())
    }

    /** Codex keeps its box usable under a question: a command that still stands there gets no second Enter. */
    @Test fun theSecondEnterNeverGoesWhileAQuestionIsOpen() {
        val asks = checkNotNull(javaClass.getResource("/screens/codex/derived-2.2.15-queued-question/queued.txt")).readText().trimEnd().lines()
        val at = asks.indexOfLast { it.startsWith("›") }
        val typed = asks.toMutableList().also { it[at] = "› /model sample" }.joinToString("\n")
        assertEquals("/model sample", inputLineOf(typed, "codex", menuWrite = true))
        assertNotNull(detectPrompt(forPhone(typed), false, "codex"))
        rig.open("codex", Status.WORKING, box("codex"))
        rig.fake.onPrompt = { rig.fake.screen = typed }
        vm.runCommand(w, "/model sample")
        rig.settle(12)
        assertEquals("${rig.writes()}", 1, rig.prompts().size)
        assertEquals("${rig.writes()}", 0, rig.keys())
    }

    // ---- Remove, lost replies, deadline --------------------------------------------------------

    @Test fun aChangeThatRunsHasNoRemove() {
        rig.open("kiro", Status.WORKING, box("kiro"))
        vm.runCommand(w, "/model sample")
        rig.settle(2)
        assertEquals(1, vm.controlRows(w).size)
        val read = CompletableDeferred<Unit>()
        rig.fake.hold = Pair({ c: String -> "'pane' 'list'" in c }, read)
        rig.status(Status.IDLE)
        rig.settle(3)
        assertEquals("nothing went yet", 0, rig.prompts().size)
        assertTrue("${vm.controlRows(w)}", vm.controlRows(w).isEmpty())
        read.complete(Unit)
        rig.settle(12)
        assertEquals("${vm.error}", 1, rig.prompts().size)
    }

    @Test fun aKeyWhoseReplyWasLostLeavesTheModeUnconfirmed() {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ auto mode on"))
        rig.fake.keyReplyLost = true
        vm.switchMode(w, "plan")
        rig.settle(40)
        assertEquals(1, rig.keys())
        assertTrue(vm.error.orEmpty(), vm.error.orEmpty().contains("mode is not confirmed"))
        assertFalse(vm.error.orEmpty(), vm.error.orEmpty().contains("It is in"))
    }

    @Test fun backgroundEndsAfterTwoMinutesWithoutALink() {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ auto mode on"))
        rig.state("link", Link.RECONNECTING)
        vm.backgroundCommand(w, checkNotNull(vm.pane(w)), "sample task")
        rig.idle()
        assertNull(vm.notice)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(123))
        rig.idle()
        assertEquals(KEY_NOT_CONNECTED, vm.notice)
        vm.notice = null
        rig.state("link", Link.CONNECTED)
        rig.settle(20)
        assertEquals(0, rig.keys())
        assertNull(vm.notice)
    }

    private fun box(agent: String) =
        checkNotNull(javaClass.getResource("/screens/$agent/live-2026-11-20-composer/empty.ansi")).readText().replace("\r", "")
}
