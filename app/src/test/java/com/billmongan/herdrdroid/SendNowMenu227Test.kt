package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.PendingMessageRow
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 2.2.7: the long-press Send now on a queued message, and only there. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class SendNowMenu227Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private class Quiet(private val agent: String = "claude", private val agentStatus: String = "working") : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var screen = ""
        /** When set, a pane read waits for it, so a test can tap twice while the read is pending. */
        @Volatile var readGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        val reads = java.util.concurrent.atomic.AtomicInteger()
        /** The pane list keeps the working Claude pane listed, so a refresh never drops it. */
        private val pane = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"$agentStatus","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if ("send-" in command || "'agent' 'prompt'" in command || "'pane' 'run'" in command) writes += command
            if (command.endsWith("'pane' 'get' 'p1'")) return ExecResult(0, """{"result":{"pane":$pane}}""", "")
            if ("'pane' 'read' 'p1'" in command) { reads.incrementAndGet(); readGate?.await(); return ExecResult(0, screen, "") }
            return ExecResult(0, "", "")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("checkpoint.py" in command) return ExecResult(1, "", "") // 2.3.1: no checkpoint here
            if (command.endsWith(" - probe")) {
                return ExecResult(3, """{"ok":false,"phase":"probe","why":"no launcher"}""", "")
            }
            writes += "$command ${input.decodeToString()}"
            return ExecResult(0, "", "")
        }
    }

    private fun withClaudeScreen(
        setup: (AppViewModel, Pane) -> Unit,
        agent: String = "claude",
        status: Status = Status.WORKING,
        jsonStatus: String = "working",
        test: (AppViewModel, Quiet, (Link) -> Unit) -> Unit,
    ) {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        val claude = Pane("p1", "tab", "w1", agent, status, "", "/fixture", terminalId = "t1")
        // Notices from Send now show here, so a refusal is visible in the failure message.
        val commands = Quiet(agent, jsonStatus)
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name: String) = field("$name\$delegate").get(vm) as MutableState<T>
        try {
            rule.runOnUiThread {
                field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, commands))
                state<Server?>("current").value = server
                state<Link>("link").value = Link.CONNECTED
                state<List<Pane>>("panes").value = listOf(claude)
                // No background sweeps: they would go past the fake to a real connection and drop the link.
                field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
                field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
                // Nor the chat log read, which goes past the fake too (to a real connection that fails).
                field("readers").set(vm, emptySet<String>())
                // Composition can start real work and context reads that drop the link before
                // Resend is tapped. Watching permits SSH polling even in the background.
                state<Boolean>("foreground").value = false
                state<Boolean>("watching").value = false
                // A read that gets past the fake marks the link lost; no real reconnect may follow it.
                vm.holdReconnectForTest()
                vm.openPane("p1")
                setup(vm, claude)
            }
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            test(vm, commands) { link -> rule.runOnUiThread { state<Link>("link").value = link } }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun savedWatchingDoesNotEnablePollingInTheSendFixture() {
        val prefs = AppPrefs(ApplicationProvider.getApplicationContext<Application>())
        val previous = prefs.watching
        try {
            prefs.watching = true
            withClaudeScreen(setup = { vm, _ ->
                assertEquals(Link.CONNECTED, vm.link)
                assertFalse(vm.canPoll)
            }) { _, _, _ -> }
        } finally {
            prefs.watching = previous
        }
    }

    @Test fun aQueuedMessageOffersSendNowWhichAsksForceSendForAWorkingClaude() =
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "a queued hello") }) { vm, commands, link ->
            link(Link.CONNECTED)
            rule.onNodeWithText("Waiting").assertExists()
            rule.onNodeWithText("Send immediately").assertDoesNotExist()
            rule.onNodeWithText("Send now").assertDoesNotExist()
            rule.onNodeWithText("a queued hello").performTouchInput { longClick() }
            // The optional background step is explained in the confirmation.
            rule.onAllNodesWithText("Send immediately").assertCountEquals(1)
            rule.onNodeWithText("Share").assertExists()
            rule.onNodeWithText("Copy").assertExists()
            // Some reads (agent versions, quotas) still go past the fake to a connection that is
            // refused and mark the link lost; the dialog only needs the link up when Send now is tapped.
            link(Link.CONNECTED)
            rule.onNode(hasText("Send immediately") and hasAnyAncestor(isPopup())).performClick()
            // Claude is working and its screen shows no background hint: the Force Send question.
            rule.onNodeWithText("Force send?").assertExists()
            rule.onNodeWithText("Moves the running command to the background if possible, then sends.", substring = true).assertExists()
            rule.onNodeWithText("Send anyway").assertExists()
            rule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle {
                assertNull(vm.sendNowConfirm)
                assertEquals(listOf("a queued hello"), vm.queued.map { it.text })
                assertTrue(commands.writes.isEmpty())
            }
        }

    private fun checkChatBackgroundLabel(agent: String) =
        withClaudeScreen(
            setup = { vm, _ -> vm.enqueue("p1", "$agent queued hello") },
            agent = agent,
        ) { vm, _, _ ->
            rule.onNodeWithText("$agent queued hello").performTouchInput { longClick() }
            rule.onNodeWithText("Send immediately (background running tasks)").assertExists()
            rule.runOnIdle { assertEquals("$agent queued hello", vm.queued.single().text) }
        }

    @Test fun workingGrokOffersBackgroundSendInChat() = checkChatBackgroundLabel("grok")

    @Test fun workingAntigravityOffersBackgroundSendInChat() = checkChatBackgroundLabel("agy")

    /**
     * Chat offers the guarded send even when a busy Omp pane cannot accept input.
     * Synthetic working screen (no captured Omp working fixture is suitable for this path).
     */
    @Test fun workingOmpQueuedRowWaitsSafelyWithNoGuardedWrite() =
        withClaudeScreen(
            setup = { vm, _ -> vm.enqueue("p1", "omp queued hello") },
            agent = "omp",
        ) { vm, commands, _ ->
                rule.onNodeWithText("Waiting").assertExists()
                rule.onNodeWithText("Send immediately").assertDoesNotExist()
                rule.onNodeWithText("omp queued hello").performTouchInput { longClick() }
                rule.onNodeWithText("Copy").assertExists()
                rule.onNodeWithText("Share").assertExists()
                rule.onNodeWithText("Send immediately (background running tasks)").assertDoesNotExist()
                rule.onAllNodesWithText("Send immediately").assertCountEquals(1)
                rule.runOnIdle {
                    assertEquals("stays queued, no Force Send dialog", listOf("omp queued hello"), vm.queued.map { it.text })
                    assertNull(vm.sendNowConfirm)
                    assertTrue("no guarded write may go out: ${commands.writes}", commands.writes.isEmpty())
                }
        }


    /**
     * R245: Terminal view of a busy agent that takes no input while working (pi): the queued row's
     * long-press menu leaves Send immediately out, and the message stays queued with its state.
     */
    @Test fun terminalViewOfAWorkingPiOmitsSendImmediatelyAndKeepsTheRow() =
        withClaudeScreen(
            setup = { vm, _ -> vm.enqueue("p1", "pi queued hello") },
            agent = "pi",
        ) { vm, commands, _ ->
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
            rule.waitForIdle()
            // Opening Terminal calls tmpStatus through refreshTmpClose before the menu opens.
            val beforeMenu = commands.writes.toList()
            rule.onNodeWithText("pi queued hello").performTouchInput { longClick() }
            rule.onNodeWithText("Copy").assertExists()
            rule.onNodeWithText("Send immediately", substring = true).assertDoesNotExist()
            rule.onNodeWithText("Force send immediately").assertDoesNotExist()
            rule.onNodeWithText("Queued: sends when ready").assertExists()
            rule.runOnIdle {
                assertEquals(listOf("pi queued hello"), vm.queued.map { it.text })
                assertEquals(beforeMenu, commands.writes.toList())
                assertTrue(commands.writes.none { "pi queued hello" in it })
            }
        }

    /**
     * R245: Terminal view of a working pi whose queued row has waited past its window keeps the send
     * entry and calls it "Send now", and tapping it retries the connection instead of typing.
     */
    @Test fun terminalViewKeepsSendNowForAnOverdueRow() =
        withClaudeScreen(
            setup = { vm, _ ->
                vm.enqueue("p1", "pi overdue hello")
                val id = vm.queued.single().id
                vm.updateQueued(id) { it.copy(recovering = true, sendingSince = System.currentTimeMillis() - 200_000L) }
            },
            agent = "pi",
        ) { vm, commands, link ->
            link(Link.OFFLINE)
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
            rule.waitForIdle()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            rule.onNodeWithText("pi overdue hello").performTouchInput { longClick() }
            rule.onNodeWithText("Copy").assertExists()
            rule.onNodeWithText("Send immediately").assertDoesNotExist()
            rule.onNodeWithText("Send now").assertExists()
            rule.onNodeWithText("Send now").performClick()
            rule.runOnIdle {
                assertEquals(listOf("pi overdue hello"), vm.queued.map { it.text })
                assertTrue(commands.writes.none { "pi overdue hello" in it })
            }
        }

    /** Control: in Terminal view a working agent that takes input still offers Send immediately. */
    @Test fun terminalViewOfAWorkingClaudeStillOffersSendImmediately() =
        withClaudeScreen(
            setup = { vm, _ -> vm.enqueue("p1", "claude queued hello") },
        ) { vm, commands, _ ->
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
            rule.waitForIdle()
            val beforeMenu = commands.writes.toList()
            rule.onNodeWithText("claude queued hello").performTouchInput { longClick() }
            rule.onNodeWithText("Send immediately").assertExists()
            rule.runOnIdle {
                assertEquals(listOf("claude queued hello"), vm.queued.map { it.text })
                assertEquals(beforeMenu, commands.writes.toList())
                assertTrue(commands.writes.none { "claude queued hello" in it })
            }
        }

    private fun terminalMenu(text: String) {
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.onNodeWithText(text).performTouchInput { longClick() }
        rule.onNodeWithText("Copy").assertExists()
    }

    @Test fun terminalViewKeepsConfirmationForAnUncertainPiDelivery() =
        withClaudeScreen(agent = "pi", setup = { vm, _ ->
            vm.enqueue("p1", "check before retry")
            vm.updateQueued(vm.queued.single().id) { it.copy(mayHaveSent = true) }
        }) { vm, commands, _ ->
            terminalMenu("check before retry")
            rule.onNodeWithText("Send immediately").performClick()
            rule.runOnIdle {
                val row = vm.queued.single()
                assertTrue(row.stuck)
                assertEquals(row.id, vm.resendConfirm?.id)
                assertTrue(commands.writes.none { "check before retry" in it })
            }
        }

    @Test fun terminalViewKeepsRetryForAFailedPiDelivery() =
        withClaudeScreen(agent = "pi", setup = { vm, _ ->
            vm.enqueue("p1", "retry this row")
            vm.updateQueued(vm.queued.single().id) { it.copy(needsTap = true) }
        }) { vm, _, _ ->
            terminalMenu("retry this row")
            rule.onNodeWithText("Send immediately").assertExists()
            rule.runOnIdle { assertTrue(vm.queued.single().stuck) }
        }

    @Test fun terminalViewKeepsSendForAnUnknownPiStatus() =
        withClaudeScreen(agent = "pi", status = Status.UNKNOWN, jsonStatus = "unknown",
            setup = { vm, _ -> vm.enqueue("p1", "unknown status") }) { _, _, _ ->
            terminalMenu("unknown status")
            rule.onNodeWithText("Send immediately").assertExists()
        }

    @Test fun terminalViewKeepsTheBackgroundActionForWorkingGrok() =
        withClaudeScreen(agent = "grok", setup = { vm, _ -> vm.enqueue("p1", "background first") }) { _, _, _ ->
            terminalMenu("background first")
            rule.onNodeWithText("Send immediately (background running tasks)").assertExists()
        }

    @Test fun queuedRowSendNowIsEnabledWhileTheLinkIsDown() =
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "queued while offline") }) { vm, commands, link ->
            link(Link.OFFLINE)
            forceSendIsEnabledAndExplains("queued while offline", "Send immediately")
            rule.onNodeWithText("Send immediately").assertIsEnabled()
            rule.runOnIdle { assertEquals(listOf("queued while offline"), vm.queued.map { it.text }) }
        }

    @Test fun queuedRowSendNowIsEnabledWhenThePaneNeedsYou() =
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "queued at a prompt") }, status = Status.NEEDS_YOU, jsonStatus = "blocked") { vm, commands, _ ->
            forceSendIsEnabledAndExplains("queued at a prompt", "Send immediately")
            rule.onNodeWithText("Send immediately").assertIsEnabled()
            rule.onNodeWithText("Send immediately").performClick()
            // Tapping explains why it did not go; it never just stays grey, and nothing is typed.
            rule.runOnIdle {
                assertNotNull(vm.queued.single().note)
                assertNull(vm.notice)
                assertEquals(listOf("queued at a prompt"), vm.queued.map { it.text })
                assertTrue(commands.writes.isEmpty())
            }
        }

    /** 2.2.19 (the user): Terminal view sent it; Chat held a blocked status on an idle pane. A fresh read shows an empty composer, so Send now goes. */
    @Test fun sendNowGoesWhenTheBlockedStatusIsStaleOnAnIdleComposer() {
        val idle = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")).readText().trimEnd()
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "stale blocked hello") }, status = Status.NEEDS_YOU, jsonStatus = "blocked") { vm, commands, _ ->
            commands.screen = idle
            forceSendIsEnabledAndExplains("stale blocked hello", "Send immediately")
            rule.onNodeWithText("Send immediately").performClick()
            rule.waitUntil(5000) { commands.writes.isNotEmpty() }
            rule.runOnIdle { assertTrue(commands.writes.any { "stale blocked hello" in it }) }
        }
    }

    /** 2.2.19 review M1: two taps while the fresh read is pending send once; a removed row is not sent. */
    @Test fun twoSendNowTapsWhileTheFreshReadIsPendingSendOnce() {
        val idle = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")).readText().trimEnd()
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "double tap hello") }, status = Status.NEEDS_YOU, jsonStatus = "blocked") { vm, commands, _ ->
            commands.screen = idle
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            commands.readGate = gate
            rule.waitForIdle()
            val before = commands.reads.get()
            rule.runOnUiThread { vm.sendQueuedNow(vm.queued.single()) }
            rule.waitUntil(5000) { commands.reads.get() == before + 1 }
            rule.runOnUiThread { vm.sendQueuedNow(vm.queued.single()) }
            Thread.sleep(300)
            rule.waitForIdle()
            assertEquals("the second tap starts no send of its own", before + 1, commands.reads.get())
            commands.readGate = null
            gate.complete(Unit)
            rule.waitUntil(5000) { commands.writes.isNotEmpty() }
            Thread.sleep(500)
            rule.runOnIdle { assertEquals(commands.writes.toString(), 1, commands.writes.count { "double tap hello" in it }) }
        }
    }

    @Test fun aRowRemovedWhileTheFreshReadIsPendingIsNotSent() {
        val idle = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")).readText().trimEnd()
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "removed hello") }, status = Status.NEEDS_YOU, jsonStatus = "blocked") { vm, commands, _ ->
            commands.screen = idle
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            commands.readGate = gate
            rule.runOnUiThread { vm.sendQueuedNow(vm.queued.single()) }
            rule.runOnUiThread { vm.cancelQueued(vm.queued.single()) }
            gate.complete(Unit)
            Thread.sleep(800)
            rule.runOnIdle { assertTrue(commands.writes.toString(), commands.writes.none { "removed hello" in it }) }
        }
    }

    @Test fun unconfirmedDeliveryOffersResendButReconnectRowsDoNot() =
        withClaudeScreen(setup = { vm, claude ->
            val unconfirmed = AppViewModel.PendingSend(
                1, claude.id, "message to check", System.currentTimeMillis(), 0,
                undelivered = true, serverId = "fixture", recipient = claude,
            )
            val waiting = unconfirmed.copy(id = 2, text = "waiting message", awaitingLink = true)
            val pending = AppViewModel::class.java.getDeclaredField("pendingSends\$delegate")
            pending.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (pending.get(vm) as MutableState<List<AppViewModel.PendingSend>>).value = listOf(unconfirmed, waiting)
        }) { vm, commands, link ->
            rule.onNodeWithText("Delivery not confirmed").assertExists()
            rule.onNodeWithText("Sending").assertExists()
            rule.onNodeWithText("Resend").assertDoesNotExist()
            link(Link.CONNECTED)
            forceSendIsEnabledAndExplains("message to check", "Resend")
            rule.onNodeWithText("Resend").performClick()
            rule.onNodeWithText("Send it again?").assertExists()
            rule.onNodeWithText("Send again").assertExists()
            rule.runOnIdle {
                assertEquals(1L, checkNotNull(vm.pendingResend).id)
                assertTrue(commands.writes.isEmpty())
            }
            rule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
            rule.onNodeWithText("Send it again?").assertDoesNotExist()
            rule.runOnIdle {
                assertNull(vm.pendingResend)
                assertEquals(listOf(1L, 2L), vm.pendingSends.map { it.id })
                assertTrue(commands.writes.isEmpty())
            }

            commands.screen = "❯ \n"
            link(Link.CONNECTED)
            forceSendIsEnabledAndExplains("message to check", "Resend")
            rule.onNodeWithText("Resend").performClick()
            link(Link.CONNECTED)
            rule.onNodeWithText("Send again").performClick()
            rule.waitUntil(5_000) { commands.writes.isNotEmpty() }
            rule.runOnIdle {
                assertNull(vm.pendingResend)
                val write = commands.writes.single()
                assertTrue(write, "'agent' 'prompt' 'p1' 'message to check'" in write)
                assertTrue(write, com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK in write)
                assertFalse(write, "waiting message" in write)
                assertTrue(vm.pendingSends.any { it.id == 2L && it.awaitingLink })
            }
        }

    /** Rows move when one leaves: a press held on a row is that row's or nobody's, never the one now under the finger. */
    @Test fun aPressHeldWhileItsRowLeavesActsOnNoOtherRow() =
        withClaudeScreen(setup = { vm, _ -> vm.enqueue("p1", "first row"); vm.enqueue("p1", "second row") }) { vm, commands, _ ->
            rule.onNodeWithText("first row").performTouchInput { longClick() }
            val remove = rule.onNode(hasText("Remove") and hasAnyAncestor(isPopup()))
            remove.performTouchInput { down(center) }
            rule.runOnUiThread { vm.cancelQueued(vm.queued.first()) }
            rule.waitForIdle()
            // Removing the row disposes its popup window and cancels the touch before finger-up.
            remove.assertDoesNotExist()
            rule.onNodeWithText("second row").assertExists()
            rule.runOnIdle {
                assertEquals(listOf("second row"), vm.queued.map { it.text })
                assertTrue(commands.writes.toString(), commands.writes.isEmpty())
            }
        }

    @Test fun anUnsentMessagesMenuHasNoSendNow() {
        rule.setContent {
            PendingMessageRow(title = "Waiting for the input line", text = "A pending message", onRemove = {},
                onSend = {})
        }
        rule.onNodeWithText("A pending message").performTouchInput { longClick() }
        rule.onNodeWithText("Force send immediately").assertExists()
        rule.onNodeWithText("Send now").assertDoesNotExist()
        rule.onNodeWithText("Send now").assertDoesNotExist()
    }

    // -- 2.2.19 (the user, 2026-12-17: "Force send immediately is still greyed out please fix in 2.2.19") --
    // "Force send immediately" on a held message ("Waiting for the input line") is never grey:
    // a tap that cannot send says why and keeps the message.

    private fun held(claude: Pane, vm: AppViewModel, text: String, awaitingLink: Boolean = false) {
        val p = AppViewModel.PendingSend(5, claude.id, text, System.currentTimeMillis(), 0, waiting = !awaitingLink,
            awaitingLink = awaitingLink, serverId = "fixture", recipient = claude, held = "Held: a draft in the pane")
        val pending = AppViewModel::class.java.getDeclaredField("pendingSends\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (pending.get(vm) as MutableState<List<AppViewModel.PendingSend>>).value = listOf(p)
    }

    private fun forceSendIsEnabledAndExplains(text: String, label: String = "Force send immediately") {
        rule.onNodeWithText(text).performTouchInput { longClick() }
        rule.onNode(hasText(label) and hasAnyAncestor(isPopup())).assertIsEnabled()
    }

    @Test fun forceSendIsEnabledWhileTheLinkIsDown() =
        withClaudeScreen(setup = { vm, claude -> held(claude, vm, "held offline") }) { vm, commands, link ->
            link(Link.OFFLINE)
            forceSendIsEnabledAndExplains("held offline")
            rule.onNode(hasText("Force send immediately") and hasAnyAncestor(isPopup())).performClick()
            rule.onNodeWithText("Queued, waiting to connect").assertExists()
            rule.runOnIdle {
                assertNull("2.2.20: it waits for the connection, not refused", vm.pendingSends.single().said)
                assertNull(vm.notice)
                assertEquals(listOf("held offline"), vm.pendingSends.map { it.text })
                assertTrue(commands.writes.isEmpty())
            }
        }

    @Test fun forceSendIsEnabledOnAReconnectingRow() =
        withClaudeScreen(setup = { vm, claude -> held(claude, vm, "held reconnecting", awaitingLink = true) }) { vm, commands, link ->
            link(Link.RECONNECTING)
            forceSendIsEnabledAndExplains("held reconnecting", "Send immediately")
        }

    @Test fun forceSendIsEnabledWhenThePaneNeedsYou() =
        withClaudeScreen(setup = { vm, claude -> held(claude, vm, "held at a prompt") }, status = Status.NEEDS_YOU, jsonStatus = "blocked") { vm, commands, _ ->
            rule.onNodeWithText("Force send immediately").assertDoesNotExist()
            forceSendIsEnabledAndExplains("held at a prompt")
        }

    @Test fun forceSendIsEnabledWhenTheStateIsUnknown() =
        withClaudeScreen(setup = { vm, claude -> held(claude, vm, "held unknown") }, status = Status.UNKNOWN, jsonStatus = "unknown") { _, _, _ ->
            forceSendIsEnabledAndExplains("held unknown")
        }

    @Test fun forceSendIsEnabledForAWorkingAgentThatTakesNoInputAndSaysWhy() =
        withClaudeScreen(setup = { vm, claude -> held(claude, vm, "held omp") }, agent = "omp") { vm, commands, link ->
            forceSendIsEnabledAndExplains("held omp")
            link(Link.CONNECTED)
            rule.onNodeWithText("Force send immediately").performClick()
            rule.runOnIdle {
                assertNotNull(vm.pendingSends.single().said)
                assertNull(vm.notice)
                assertEquals(listOf("held omp"), vm.pendingSends.map { it.text })
                assertTrue(commands.writes.isEmpty())
            }
        }

    /** A stale blocked status on an idle composer: the tap reads the pane fresh and the message goes. */
    @Test fun forceSendGoesWhenTheBlockedStatusIsStale() {
        val idle = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")).readText().trimEnd()
        withClaudeScreen(setup = { vm, claude -> held(claude, vm, "held stale blocked") }, status = Status.NEEDS_YOU, jsonStatus = "blocked") { vm, commands, link ->
            commands.screen = idle
            link(Link.CONNECTED)
            forceSendIsEnabledAndExplains("held stale blocked")
            rule.onNodeWithText("Force send immediately").performClick()
            rule.waitUntil(5000) { commands.writes.isNotEmpty() }
            rule.runOnIdle { assertTrue(commands.writes.toString(), commands.writes.any { "held stale blocked" in it }) }
        }
    }

    @Test fun aQuestionKeepsImmediateSendEnabledForAFreshCheckInTheAgentQueue() {
        var tapped = 0
        rule.setContent {
            com.billmongan.herdrdroid.ui.UserBubble("after the card", 14f, sending = true, onQuote = {},
                onSendNow = { tapped++ }, questionOpen = true)
        }
        rule.onNodeWithText("after the card").performTouchInput { longClick() }
        rule.onNodeWithText("Send immediately").assertIsEnabled()
        rule.onNodeWithText("Answer the question first").assertExists()
        rule.onNodeWithText("Send immediately").performClick()
        rule.runOnIdle { assertEquals(1, tapped) }
    }

    /** Other holds still let the user ask for a fresh check. */
    @Test fun aGreyedMessagesSendImmediatelyIsNeverDisabled() {
        var tapped = 0
        rule.setContent {
            com.billmongan.herdrdroid.ui.UserBubble("queued by the host", 14f, sending = true, onQuote = {},
                onSendNow = { tapped++ }, sendNowOff = "Not connected.")
        }
        rule.onNodeWithText("queued by the host").performTouchInput { longClick() }
        rule.onNodeWithText("Send immediately").assertIsEnabled()
        rule.onNodeWithText("Not connected.").assertExists()
        rule.onNodeWithText("Send immediately").performClick()
        rule.runOnIdle { assertEquals(1, tapped) }
    }

    /** A message being sent again says so on its own Send immediately; another greyed message does not. */
    @Test fun aMessageBeingSentAgainSaysSoUnderSendImmediately() {
        rule.setContent {
            com.billmongan.herdrdroid.ui.TranscriptChat(
                rows = emptyList(), working = true, workingLabel = "", agentName = "Claude",
                pending = listOf("first one" to 1L, "second one" to 2L), more = false, size = 14f,
                family = androidx.compose.ui.text.font.FontFamily.Default,
                state = androidx.compose.foundation.lazy.rememberLazyListState(),
                actions = com.billmongan.herdrdroid.ui.ChatActions(onQuote = {}, onSendPendingNow = { _, _ -> },
                    sendPendingNowBusy = { t, _ -> if (t == "first one") "Being sent again." else null }),
            )
        }
        rule.onNodeWithText("second one").performTouchInput { longClick() }
        rule.onNodeWithText("Being sent again.").assertDoesNotExist()
        rule.onNodeWithText("Send immediately").performClick()
        rule.onNodeWithText("first one").performTouchInput { longClick() }
        rule.onNodeWithText("Being sent again.").assertExists()
        rule.onNodeWithText("Send immediately").assertIsEnabled()
    }
}
