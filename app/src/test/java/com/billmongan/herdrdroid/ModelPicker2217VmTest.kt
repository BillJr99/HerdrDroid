package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17 (the user, 2026-12-08: "It won't let me do models and model picker isn't in the three dot menu"): "/models" typed in
 * the chat reaches OpenCode, its list is read into the model dialog, and a pick is typed, checked, entered and read back.
 * Screens are the live OpenCode 2.4.3 captures (idle and the model list).
 */
@RunWith(AndroidJUnit4::class)
class ModelPicker2217VmTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(n: String) = stripAnsi(checkNotNull(javaClass.getResource("/screens/opencode/live-2026-12-04-2215/$n.ansi")).readText())
    private val idleAnsi = checkNotNull(javaClass.getResource("/screens/opencode/live-2026-12-04-2215/opencode-idle.ansi")).readText()
    private val idle = res("opencode-idle")
    private val picker = res("opencode-model-picker.visible")

    /** The list with [query] in its search row and only [rows] listed (a filtered list), laid out as OpenCode draws it. */
    private fun filtered(query: String, rows: List<String>): String {
        val lines = picker.lines()
        val head = lines.indexOfFirst { it.trimEnd().endsWith("esc") && it.contains("Search") }
        val foot = lines.indexOfFirst { it.contains("ctrl+a") }
        val pad = " ".repeat(41)
        val search = (pad + query).padEnd(100) + "esc"
        val body = rows.map { pad + it } + List(foot - head - 1 - rows.size) { "" }
        return (lines.take(head) + search + body + lines.drop(foot)).joinToString("\n")
    }

    private fun fixture(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("opencode", idle)
        try {
            f.vm.modelPollMs = 5
            f.status(Status.IDLE)
            f.recordPrompts = true
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // The slash command from the chat's message box reaches OpenCode (herdr's prompt: text, then Enter), once.
    @Test fun slashModelsFromTheChatReachesOpenCode() = fixture {
        afterSend = picker
        readSelectedPane()
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "/models", null, null, terminalView = false)
        assertEquals(ComposerRoute.SENT, route)
        drainWithTime { sent.any { it.startsWith("prompt:") } || vm.pendingSends.any { it.held != null } || vm.error != null }
        assertNull(vm.error, vm.error)
        assertEquals(sent.toString(), listOf("prompt:/models"), sent)
        assertTrue("not held: ${vm.pendingSends.map { it.held }}", vm.pendingSends.none { it.held != null })
    }

    // The model dialog's "Load the list": /models (herdr's prompt), then the rows the list shows.
    @Test fun theListIsLoadedFromOpenCode() {
        val fake = Fake(idleAnsi) { picker }
        val vm = AppViewModel(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>())
        try {
            vm.modelPollMs = 5
            fake.open(vm)
            vm.loadOpenCodeModels("w1:p1")
            repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(5); if (vm.modelChoices["w1:p1"] != null || vm.modelResult["w1:p1"] != null) return@repeat }
            assertEquals("${vm.modelResult} err=${vm.error} notice=${vm.notice} waiting=${vm.menuActionWaiting("w1:p1")} cmds=${fake.commands.map { it.take(90) }}", "Big Pickle OpenCode", vm.modelChoices["w1:p1"]?.firstOrNull())
            assertTrue(fake.writes().toString(), fake.writes().any { "'agent' 'prompt' 'w1:p1' '/models'" in it })
        } finally { vm.clearForTest(); shadowOf(Looper.getMainLooper()).idle() }
    }

    // Pick: type the name, the first row is exactly it, Enter, and the footer shows it.
    @Test fun aPickIsTypedCheckedEnteredAndReadBack() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        afterKeys = { k -> if (k == "enter") idle else null }
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        assertEquals(sent.toString(), listOf("text:$pick", "enter"), sent)
        assertEquals(vm.modelResult.toString(), "OpenCode is now on Big Pickle OpenCode.", vm.modelResult["p1"])
    }

    // A first row that is not the pick: Enter is never pressed; the list is closed and the note says so.
    @Test fun aWrongFirstMatchIsNeverEntered() = fixture {
        frame = picker
        afterText = filtered("deep", listOf("[llmproxy] Deep", "[llmproxy] Deep - Free"))
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", "[llmproxy] Deep - Free")
        drainWithTime { vm.modelResult["p1"] != null }
        assertFalse(sent.toString(), "enter" in sent)
        assertTrue(sent.toString(), "esc" in sent)
        assertTrue(vm.modelResult.toString(), vm.modelResult["p1"]!!.startsWith("Not changed"))
    }

    // Enter went but the footer still shows the old model: reported as not changed, never "changed".
    @Test fun aFooterThatDidNotChangeIsReportedHonestly() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        val other = idle.replace("Big Pickle OpenCode", "Other Model")
        afterKeys = { k -> if (k == "enter") other else null }
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        assertTrue(vm.modelResult.toString(), vm.modelResult["p1"]!!.startsWith("Not changed"))
        assertFalse(vm.modelResult["p1"]!!.contains("is now on"))
    }

    // Review H1: a pick that is not even sent (the name fails the model-name check) must not leave OpenCode's
    // modal list open with no way to close it; dismissing the dialog sends Esc even then.
    @Test fun aPickThatIsNotSentStillClosesTheListWhenTheDialogIsDismissed() = fixture {
        frame = picker
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", "not a, valid name")
        drainWithTime { vm.modelResult["p1"] != null }
        assertTrue(vm.modelResult.toString(), vm.modelResult["p1"]!!.startsWith("Not sent"))
        vm.closeOpenCodeModels("p1")
        repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(2); if ("esc" in sent) return@repeat }
        assertTrue(sent.toString(), "esc" in sent)
    }

    // Review M2: an error banner from earlier must not stop a pick; a step succeeds on its own record.
    @Test fun aStaleErrorBannerDoesNotStopAPick() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        afterKeys = { k -> if (k == "enter") idle else null }
        vm.error = "Couldn't send terminal input: an older problem."
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        assertEquals(vm.modelResult.toString(), "OpenCode is now on Big Pickle OpenCode.", vm.modelResult["p1"])
    }

    // Root cause of "it won't let me do models" (2.2.17): the list /models opens is a modal the app can't answer by
    // typing. herdr marks the pane blocked, so a search typed into the message box is held or queued, never typed
    // into the list. That is why the choice is made from the model dialog, which types, checks and presses Enter itself.
    @Test fun textTypedIntoTheOpenListFromTheMessageBoxIsNeverTypedIntoIt() = fixture {
        frame = picker
        status(Status.NEEDS_YOU)
        readSelectedPane()
        vm.sendComposerText(checkNotNull(vm.pane("p1")), "big pickle", null, null, terminalView = false)
        drainWithTime { sent.isNotEmpty() || vm.pendingSends.any { it.held != null } || vm.queued.isNotEmpty() || vm.error != null }
        assertTrue("held, not typed into the list: $sent", sent.isEmpty())
        assertTrue(vm.pendingSends.any { it.held != null } || vm.queued.isNotEmpty())
    }

    // A slow Enter whose acknowledgement never arrives in time is explicitly uncertain: it had started,
    // so it may still have gone through; no Esc is queued after the uncertainty, and the write itself
    // (already in flight, never replayed) still lands late in its own job.
    @Test fun aSlowEnterThatIsNotDeliveredInTimeIsReportedHonestly() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        afterKeys = { k -> if (k == "enter") idle else null }
        delayKeysMs = 5_000
        vm.modelStepTimeoutMs = 500
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        val note = checkNotNull(vm.modelResult["p1"])
        assertEquals(note, "Enter was not confirmed; it may still have gone through. Check the model in Terminal.", note)
        assertFalse(note, "Esc" in note)
        assertFalse(sent.toString(), "esc" in sent)
        assertFalse(sent.toString(), "enter" in sent)
        repeat(120) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            if ("enter" in sent) return@repeat
            Thread.sleep(1)
        }
        assertTrue(sent.toString(), "enter" in sent)
        assertFalse(sent.toString(), "esc" in sent)
    }

    // Review M2 follow-up: an Enter that was delivered but whose follow-up read is slow is not an input
    // that never went; the pick reads the model back and succeeds from the footer.
    @Test fun aDeliveredEnterWithASlowFollowUpReadStillReadsBack() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        afterKeys = { k -> if (k == "enter") { slowReads = 1; delayReadsMs = 5_000; idle } else null }
        vm.modelStepTimeoutMs = 500
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        assertEquals(vm.modelResult.toString(), "OpenCode is now on Big Pickle OpenCode.", vm.modelResult["p1"])
        assertTrue(sent.toString(), "enter" in sent)
    }

    // A paste whose acknowledgement is lost after the write reached the pane is uncertain, not refused:
    // Enter is never pressed, no Esc is queued, and the note does not claim any close state.
    @Test fun anUncertainPasteIsReportedWithoutQueueingEsc() = fixture {
        frame = picker
        afterText = filtered("big pickle", listOf("Big Pickle OpenCode"))
        failNextText = true
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", "Big Pickle OpenCode")
        drainWithTime { vm.modelResult["p1"] != null }
        assertFalse(sent.toString(), "enter" in sent)
        assertFalse(sent.toString(), "esc" in sent)
        assertEquals(vm.modelResult.toString(),
            "The search into OpenCode was not confirmed; it may still have been typed. Check the pane in Terminal.",
            vm.modelResult["p1"])
        assertTrue(sent.toString(), "text:Big Pickle OpenCode" in sent)
    }

    // A host occupant-check refusal happens before any input reaches the pane, so Enter is refused
    // (not uncertain) and OpenCode's list can still be closed with Esc.
    @Test fun aHostOccupantRefusalBeforeInputStillClosesTheList() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterTextFn = { filtered("big pickle", listOf(pick)).also { refuseNextOccupantCheck = true } }
        afterKeys = { k -> if (k == "esc") idle else null }
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        assertFalse(sent.toString(), "enter" in sent)
        assertTrue(sent.toString(), "esc" in sent)
        assertEquals(vm.modelResult.toString(), "Couldn't press Enter in OpenCode. Nothing was selected.", vm.modelResult["p1"])
    }

    // A step whose pre-write check outlives its timeout revokes the write before it is admitted:
    // the transport refuses it, so Enter provably never goes out, however long the test waits.
    @Test fun aTimeoutRevokesAnEnterThatHasNotStarted() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterTextFn = { filtered("big pickle", listOf(pick)).also { slowSendGets = 1; delayGetMs = 500 } }
        afterKeys = { k -> if (k == "esc") idle else null }
        vm.modelStepTimeoutMs = 100
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        assertTrue(vm.modelResult.toString(), vm.modelResult["p1"]!!.startsWith("Couldn't press Enter"))
        repeat(120) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(1)
        }
        assertFalse(sent.toString(), "enter" in sent)
        assertTrue(sent.toString(), "esc" in sent)
    }

    // A model step's send is ephemeral: when the link drops before the write, it is dropped, not
    // queued, so a reconnect never replays a late Enter (or Esc) into the pane.
    @Test fun aModelSendIsNeverReplayedAfterALinkDrop() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        dropLinkOnKeys = "enter"
        dropLinkAfterStart = false
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        val note = checkNotNull(vm.modelResult["p1"])
        assertTrue(note, note.startsWith("Couldn't press Enter"))
        assertTrue(note, "Esc could not be sent" in note)
        reconnected()
        repeat(60) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(1)
        }
        assertFalse(sent.toString(), "enter" in sent)
        assertFalse(sent.toString(), "esc" in sent)
        assertTrue("not replayed: ${vm.queued}", vm.queued.isEmpty())
    }

    // A link drop after the write started is uncertain (never replayed and no Esc queued behind it).
    @Test fun aPostStartLinkDropOnEnterIsUncertainWithoutQueueingEsc() = fixture {
        frame = picker
        val pick = "Big Pickle OpenCode"
        afterText = filtered("big pickle", listOf(pick))
        dropLinkOnKeys = "enter"
        dropLinkAfterStart = true
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", pick)
        drainWithTime { vm.modelResult["p1"] != null }
        val note = checkNotNull(vm.modelResult["p1"])
        assertEquals(note, "Enter was not confirmed; it may still have gone through. Check the model in Terminal.", note)
        assertFalse(sent.toString(), "esc" in sent)
        reconnected()
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(1)
        }
        assertFalse(sent.toString(), "esc" in sent)
        assertTrue("not replayed: ${vm.queued}", vm.queued.isEmpty())
    }

    // An Esc that had started when its step gave up is uncertain: the note says the list may still
    // be open, and the Esc itself still lands late in its own job.
    @Test fun anUncertainEscDoesNotClaimTheListClosed() = fixture {
        frame = picker
        afterText = filtered("deep", listOf("[llmproxy] Deep", "[llmproxy] Deep - Free"))
        delayKeysMs = 5_000
        vm.modelStepTimeoutMs = 500
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", "[llmproxy] Deep - Free")
        drainWithTime { vm.modelResult["p1"] != null }
        val note = checkNotNull(vm.modelResult["p1"])
        assertTrue(note, note.startsWith("Not changed"))
        assertTrue(note, "Esc was not confirmed, so OpenCode's list may still be open" in note)
        assertFalse(sent.toString(), "esc" in sent)
        repeat(120) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            if ("esc" in sent) return@repeat
            Thread.sleep(1)
        }
        assertTrue(sent.toString(), "esc" in sent)
    }

    // Review H1 follow-up: when the screen cannot be read after Esc, the note says the list may still be
    // shown, never that it was closed.
    @Test fun aListThatCannotBeReadAfterEscIsNotClaimedClosed() = fixture {
        frame = picker
        afterText = filtered("deep", listOf("[llmproxy] Deep", "[llmproxy] Deep - Free"))
        afterKeys = { k ->
            if (k == "esc") readFails = true
            null
        }
        readSelectedPane()
        vm.chooseOpenCodeModel("p1", "[llmproxy] Deep - Free")
        drainWithTime { vm.modelResult["p1"] != null }
        assertFalse(sent.toString(), "enter" in sent)
        val note = checkNotNull(vm.modelResult["p1"])
        assertTrue(note, note.startsWith("Not changed"))
        assertTrue(note, "may still be shown" in note)
        assertFalse(note, "The list was closed." in note)
    }

    private class Fake(@Volatile var screen: String, val afterPrompt: () -> String) : com.billmongan.herdrdroid.herdr.Herdr.Commands {
        private val ssh = com.billmongan.herdrdroid.ssh.HerdrSsh("127.0.0.1", 2, "fake", com.billmongan.herdrdroid.ssh.Credentials(null, null), null, { null })
        val client = com.billmongan.herdrdroid.herdr.Herdr(ssh, "/fixture/herdr", com.billmongan.herdrdroid.herdr.Backend.TUI, null, this)
        override var connection: Any? = Any()
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"opencode","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun writes() = commands.filter { "'agent' 'prompt'" in it || "'send-text'" in it || "'send-keys'" in it || "'pane' 'run'" in it }
        private val server = com.billmongan.herdrdroid.store.Server(id = "fixture-o", name = "FixtureO", host = "127.0.0.1", port = 1, user = "fixo", herdrPath = "/fixture/herdr")
        private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        private fun state(owner: Any, name: String, value: Any?) { (field(owner, "$name\$delegate").get(owner) as androidx.compose.runtime.MutableState<Any?>).value = value }
        fun open(vm: AppViewModel) {
            field(vm, "herdr").set(vm, client)
            state(vm, "servers", listOf(server)); state(vm, "current", server); state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(com.billmongan.herdrdroid.herdr.Pane("w1:p1", "w1:t1", "w1", "opencode", Status.IDLE, "", "/fixture", terminalId = "t1")))
            vm.screen = Screen.Agent("w1:p1")
            repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        }
        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)
        private fun lines(command: String) = Regex("""'--lines' '(\d+)'""").find(command)?.groupValues?.get(1)?.toInt() ?: 200
        private fun answer(command: String): com.billmongan.herdrdroid.ssh.ExecResult {
            commands += command
            return when {
                "'agent' 'prompt'" in command -> { screen = afterPrompt(); ok("") }
                "'pane' 'run'" in command || "'send-text'" in command || "'send-keys'" in command -> ok("")
                "'pane' 'list'" in command -> ok("""{"result":{"panes":[$paneJson]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"agent"}]}}""")
                "'pane' 'get' 'w1:p1'" in command -> ok("""{"result":{"pane":$paneJson}}""")
                "'--source' 'recent'" in command -> ok(screen.lines().takeLast(lines(command)).joinToString("\n"))
                "'--source' 'visible'" in command -> ok(screen)
                else -> com.billmongan.herdrdroid.ssh.ExecResult(1, "", "not in the fake: $command")
            }
        }
        private fun ok(out: String) = com.billmongan.herdrdroid.ssh.ExecResult(0, out, "")
    }
}
