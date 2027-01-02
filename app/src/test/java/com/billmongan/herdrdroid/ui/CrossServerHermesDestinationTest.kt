package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.*

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import com.billmongan.herdrdroid.Link
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.ssh.*
import com.billmongan.herdrdroid.store.Server
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.1.4 (the user: "Claude on another host doesn't think it can see hermes here via cross server
 * herdrdroid"). Claude is the source on one server; server1 runs Hermes with the row herdr really
 * gives it: a `local-` agent session, an idle status, and a cwd that differs from foreground_cwd.
 * 2.1.5: a frame naming Hermes resolves to it. 2.2.0: Yes on the phone's dialog (or Approve on the
 * card) sends it; nobody types the code.
 */
@RunWith(AndroidJUnit4::class)
class CrossServerHermesDestinationTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var vm: AppViewModel
    private val source = Source()
    private val server1 = Server1()
    private val exact = "Hermes, please check tonight's cron run."
    private val code = "H3RM2S"

    // This class renders Compose, so it lives in ui with the suite's other Compose classes. In the
    // root package it ran before GrokRcReviewFixesTest, OpenCodeAlert212Test and the other view
    // model tests there; Compose started that early left every later Compose test unable to go
    // idle (AppNotIdleException from PanePrefetchTest on). The view model is made inside the rule,
    // on the UI thread, as ComposeUiTest makes its own.
    @Before fun open() {
        rule.runOnUiThread {
            vm = AppViewModel(app)
            // Only the proposal path here; the 2.1.4 notice has its own tests.
            vm.changeCrossServerNotice(false)
            vm.onForeground()
            field(vm, "herdr").set(vm, source.client)
            state(vm, "servers", listOf(source.server, server1.server))
            state(vm, "current", source.server)
            state(vm, "panes", listOf(source.pane))
            vm.screen = Screen.Agent("p1")
            val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
            // The watcher's panes come from the real herdr parse of server1's pane and tab lists.
            val watched = runBlocking { server1.client.panes() }
            state(fleet, "states", mapOf(server1.server.id to FleetState(server1.server, watched, null, 0)))
            field(fleet, "clients").set(fleet, mutableMapOf(server1.server.id to (server1.ssh to server1.client)))
            field(vm, "fleet").set(vm, fleet)
        }
    }

    @After fun close() {
        rule.runOnUiThread { vm.clearForTest() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun automaticDeliveryNeverShowsTheBlueCard() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        val original = runBlocking { frame("Hermes on server1") }
        vm.crossServerCards = listOf(original.copy(state = AppViewModel.CrossServerState.SENDING))
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText(exact).assertDoesNotExist()
        rule.runOnIdle { vm.crossServerCards = listOf(original.copy(state = AppViewModel.CrossServerState.SENT)) }
        rule.onNodeWithText(exact).assertDoesNotExist()
        rule.onNodeWithText("Close").assertDoesNotExist()
    }

    @Test fun deliveredUsesTheQuietNoticeAndFailureDoesNot() {
        assertTrue(wentThrough("Delivered to Helper (pane p1)."))
        assertTrue(!wentThrough("Delivery failed."))
        assertTrue(!wentThrough("Delivery uncertain."))
    }

    @Test fun anUnreadableQueueShowsNoClaimAboutTheAgent() {
        val frame = com.billmongan.herdrdroid.herdr.CrossServerFrame(code, "Helper", exact)
        rule.setContent { androidx.compose.foundation.layout.Column { RelayReceipt(frame, "Helper", queued = null) } }
        rule.onNodeWithText("Sent to Helper, not confirmed yet").assertIsDisplayed()
        rule.onNodeWithText("Queued for Helper, it is working").assertDoesNotExist()
        rule.onNodeWithText("Message sent to Helper").assertDoesNotExist()
        assertTrue(server1.writes.isEmpty())
    }

    @Test fun receiptExpandsWithoutSending() {
        val frame = com.billmongan.herdrdroid.herdr.CrossServerFrame(code, "Helper", exact)
        rule.setContent { androidx.compose.foundation.layout.Column { RelayReceipt(frame, "Helper") } }
        rule.onNodeWithText(exact).assertDoesNotExist()
        rule.onNodeWithText("Message sent to Helper").performClick()
        rule.onNodeWithText(exact).assertIsDisplayed()
        rule.onNodeWithText("Message sent to Helper").performClick()
        rule.onNodeWithText(exact).assertDoesNotExist()
        assertTrue(server1.writes.isEmpty())
    }

    @Test fun permissionsHoldsAndDeliveryProblemsStayVisible() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        val card = runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        val cases = listOf(card, card.copy(hold = AppViewModel.RelayHold.SECRET),
            card.copy(hold = AppViewModel.RelayHold.NOT_STANDALONE), card.copy(hold = AppViewModel.RelayHold.FLOOD),
            card.copy(refusal = com.billmongan.herdrdroid.herdr.RelayRefusal.WORKING),
            card.copy(refusal = com.billmongan.herdrdroid.herdr.RelayRefusal.UNREACHABLE),
            card.copy(state = AppViewModel.CrossServerState.REFUSED),
            card.copy(state = AppViewModel.CrossServerState.FAILED, note = "Delivery uncertain."),
            card.copy(state = AppViewModel.CrossServerState.DRAFT))
        for (proposal in cases) {
            rule.runOnIdle { vm.crossServerCards = listOf(proposal) }
            rule.onNodeWithContentDescription("Cross-server message card").assertExists()
        }
        assertTrue(server1.writes.isEmpty())
    }

    @Test fun realHermesRowIsAnIdentifiableIdleAgent() = runBlocking {
        val hermes = server1.client.panes().single { it.id == "w2:p9" }
        assertEquals("hermes", hermes.agent)
        assertEquals("hermes", hermes.tabLabel)
        assertEquals(Status.IDLE, hermes.status)
        assertEquals("/home/user/agents/hermes", hermes.cwd)
        assertTrue(checkNotNull(hermes.sessionId).startsWith("local-"))
        assertTrue(hasStableOccupant(hermes))
    }

    @Test fun aFrameNamingHermesResolvesToHermesOnTheOtherServer() = runBlocking {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        val card = frame("Hermes on server1")
        val chosen = checkNotNull(card.choice)
        assertEquals(server1.server.id, chosen.server.id)
        assertEquals("w2:p9", chosen.pane.id)
        assertTrue(vm.crossServerChoices(card).isEmpty())
        // A working agent is still reachable by name; only sending waits for it to be idle.
        val names = vm.crossServerReachable(card).map { vm.agentFacingName(it) }
        assertTrue(names.toString(), "Hermes on server1" in names && "Claude on server1" in names)
        assertTrue(names.none { it.contains("127.0.0.1") || it.contains(":1") || it.contains(":2") })
        assertTrue(source.writes.isEmpty() && server1.writes.isEmpty())
    }

    /** Grok's RC review 4: agents call an unnamed server "server 2", with no account, host or port. */
    @Test fun anUnnamedServerIsNamedOnlyByItsPlaceForAgents() = runBlocking {
        unnameServer1()
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        val card = frame("Hermes on server 2")
        assertEquals("w2:p9", checkNotNull(card.choice).pane.id)
        for (name in vm.crossServerReachable(card).map { vm.agentFacingName(it) }) {
            assertFalse(name, name.contains("fixture") || name.contains("127.0.0.1") || name.contains(":2") || name.contains("@"))
        }
    }

    /** The card is seen only by the phone user: it keeps the full label of an unnamed server. */
    @Test fun theCardKeepsTheFullLabelOfAnUnnamedServer() {
        unnameServer1()
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        runBlocking { frame("Somebody") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Hermes on fixture@127.0.0.1 · 127.0.0.1:2 · w2:p9").performScrollTo().assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }

    /** 2.2.0: the frame opens a Yes/No dialog with the whole message; Yes delivers it to Hermes once, nothing typed anywhere. */
    @Test fun theDialogShowsTheWholeMessageAndYesSendsItOnce() {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithContentDescription("Approve cross-server message").assertIsDisplayed()
        rule.onNodeWithText("Send this message to another server?").assertIsDisplayed()
        rule.onAllNodesWithText("From: Claude on laptop").assertCountEquals(2)
        rule.onAllNodesWithText("To: Hermes on server1").assertCountEquals(2)
        rule.onAllNodesWithText(exact).assertCountEquals(2)
        rule.onNodeWithText("Yes, send").assertIsDisplayed()
        rule.onNodeWithText("No").assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        server1.beforeWrite = gate
        rule.onNodeWithText("Yes, send").performClick()
        try {
            rule.onNodeWithContentDescription("Approve cross-server message").assertDoesNotExist()
            rule.onNodeWithText(exact).assertDoesNotExist()
            assertTrue(server1.writes.isEmpty())
        } finally {
            gate.complete(Unit)
        }
        rule.waitUntil(5_000) { vm.crossServerCardsFor("p1").single().state == AppViewModel.CrossServerState.SENT }
        rule.onNodeWithContentDescription("Approve cross-server message").assertDoesNotExist()
        rule.onNodeWithText(RelayResult.SENT.feedback).assertDoesNotExist()
        rule.onNodeWithText("Close").assertDoesNotExist()
        assertEquals(1, server1.writes.size)
        assertTrue(server1.writes.single().contains("'agent' 'prompt' 'w2:p9'"))
        assertFalse(server1.writes.single().contains(code))
        assertTrue(source.writes.isEmpty())
    }

    @Test fun noOnTheDialogCancelsAndSendsNothing() {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("No").performClick()
        rule.onNodeWithContentDescription("Approve cross-server message").assertDoesNotExist()
        rule.onNodeWithText("Cancelled. Nothing was sent.").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { assertEquals(AppViewModel.CrossServerState.CANCELLED, vm.crossServerCardsFor("p1").single().state) }
        assertTrue(server1.writes.isEmpty() && source.writes.isEmpty())
    }

    @Test fun disconnectedSourceExplainsThePauseAndRecoversWithoutSending() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        val card = runBlocking { frame("Hermes on server1") }
        val approval = checkNotNull(vm.crossServerApprovalOf(card))
        vm.deferCrossServerDialog(card)
        rule.setContent { CrossServerPanel(vm, "p1") }
        for (link in listOf(Link.OFFLINE, Link.RECONNECTING)) {
            rule.runOnIdle {
                state(vm, "link", link)
                assertFalse(vm.approveCrossServer(approval))
            }
            rule.onNodeWithText("Approve").assertIsNotEnabled()
            rule.onNodeWithText("Waiting for the source server to reconnect.").performScrollTo().assertIsDisplayed()
        }
        rule.runOnIdle { state(vm, "link", Link.CONNECTED) }
        rule.onNodeWithText("Approve").assertIsEnabled()
        rule.onNodeWithText("Waiting for the source server to reconnect.").assertDoesNotExist()
        assertTrue(server1.writes.isEmpty())
    }

    @Test fun refusedDeliveryRestoresRetryWithoutOpeningTheDialogAgain() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        val original = runBlocking { frame("Hermes on server1") }
        vm.crossServerCards = listOf(original.copy(tapped = true,
            refusal = com.billmongan.herdrdroid.herdr.RelayRefusal.WORKING))
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Retry").performScrollTo().assertIsEnabled()
        rule.onNodeWithContentDescription("Approve cross-server message").assertDoesNotExist()
        assertTrue(server1.writes.isEmpty())
    }

    @Test fun offlineDestinationStillAcceptsApprovalAndHidesTheCard() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        state(field(vm, "fleet").get(vm), "states", emptyMap<String, FleetState>())
        runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Approve").performScrollTo().assertIsEnabled().performClick()
        rule.onNodeWithText(exact).assertDoesNotExist()
        rule.onNodeWithText("Approved. Waiting for server1.").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Cancelled. Nothing was sent.").performScrollTo().assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }

    /** Back leaves the proposal on its card; Approve there sends it once. */
    @Test fun approveOnTheCardSendsOnceAfterTheDialogIsPutAside() {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.runOnIdle { vm.deferCrossServerDialog(vm.crossServerCardsFor("p1").single()) }
        rule.onNodeWithContentDescription("Approve cross-server message").assertDoesNotExist()
        rule.onNodeWithText("Cancel").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Approve").performScrollTo().performClick()
        rule.onNodeWithText(exact).assertDoesNotExist()
        rule.waitUntil(5_000) { vm.crossServerCardsFor("p1").single().state == AppViewModel.CrossServerState.SENT }
        assertEquals(1, server1.writes.size)
        assertTrue(source.writes.isEmpty())
    }

    @Test fun cancelOnTheCardSendsNothing() {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.runOnIdle { vm.deferCrossServerDialog(vm.crossServerCardsFor("p1").single()) }
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.onNodeWithText("Cancelled. Nothing was sent.").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { assertNull(vm.crossServerApprovalOf(vm.crossServerCardsFor("p1").single())) }
        assertTrue(server1.writes.isEmpty() && source.writes.isEmpty())
    }

    /**
     * 2.2.0 step 1: in a window about 470 dp tall (a phone with the keyboard up; this is
     * Robolectric's default) a tall card left the message box no height at all: its Send button
     * measured 0 by 0 in 2.1.5. The cards now take a share of the window and the box always fits.
     */
    @Test fun theMessageBoxStillFitsUnderATallCardInAShortWindow() {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        val long = (1..14).joinToString("\n") { "Line $it of a longer cross-server message for Hermes." }
        runBlocking { frame("Hermes on server1", long) }
        rule.runOnUiThread {
            vm.deferCrossServerDialog(vm.crossServerCardsFor("p1").single())
            // AgentScreen's own loops (the work list every 5 s, the chat log, the pane list and the
            // previews) read over SSH itself, past the fixture's herdr commands, so they dial the
            // fixture host. That failure is a lost link, which rightly clears the cross-server cards;
            // with an .invalid host this only passed while the name lookup was still pending (2.2.7,
            // GitHub CI). The layout under test needs no reads, so the screen opens with the app's
            // polls paused (its in-front flag off); cross-server messaging stays on, so the card stays.
            state(vm, "foreground", false)
        }
        rule.setContent { AgentScreen(vm, "p1", readScreen = { }) }
        rule.onNodeWithContentDescription("Cross-server message card").assertExists()
        val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val send = rule.onNodeWithContentDescription("Send").fetchSemanticsNode().boundsInRoot
        assertTrue("Send button $send in $window", send.height >= 30f && send.bottom <= window.bottom + 1f)
        rule.onNode(hasSetTextAction()).assertIsDisplayed()
    }

    @Test fun anUnmatchedDestinationOffersTheReachableAgentsToChooseFrom() {
        vm.changeAskBeforeAgentMessages(true) // 2.2.19: this covers the Yes/No path
        vm.changeAgentMessaging(true)
        runBlocking { frame("Somebody") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Choose a destination:").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Approve").assertIsNotEnabled()
        rule.onNodeWithText("Choose a destination to approve delivery.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Claude on server1 · 127.0.0.1:2 · w2:p5").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Approve cross-server message").assertDoesNotExist()
        rule.onNodeWithText("Hermes on server1 · 127.0.0.1:2 · w2:p9").performScrollTo().performClick()
        // The pick shows on the card and opens the Yes/No dialog for it; nothing is sent yet.
        rule.onAllNodesWithText("To: Hermes on server1").assertCountEquals(2)
        rule.onNodeWithContentDescription("Approve cross-server message").assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }

    /** Past its ten minutes the card says so, and Approve has nothing to send. */
    @Test fun anExpiredProposalSaysItExpiredAndStopsApprove() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        var now = 5_000_000L
        vm.crossServerClock = { now }
        runBlocking { frame("Hermes on server1") }
        now += 10 * 60_000L
        // No readPane after this: one would run the expiry sweep itself.
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Approve").assertIsNotEnabled()
        rule.onNodeWithText("This message expired.").performScrollTo().assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }

    /** The source chat scrolled away is no longer current; the card says where to go back to. */
    @Test fun aScrolledAwaySourcePointsBackToItsLatestMessage() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        runBlocking { frame("Hermes on server1") }
        state(vm, "panes", listOf(source.pane.copy(scrollOffset = 1)))
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Approve").assertIsNotEnabled()
        rule.onNodeWithText("Return to the original chat and scroll to the latest message.")
            .performScrollTo().assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }

    @Test fun aSingleMatchAwaitingResolutionCannotSend() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        // Stage the interval before the resolver selects the single matching agent.
        val pending = runBlocking { frame("Hermes on server1") }.copy(choice = null)
        vm.crossServerCards = listOf(pending)
        assertEquals(1, vm.crossServerMatches(pending).size)
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Approve").assertIsNotEnabled()
        rule.onNodeWithText("Checking the destination.").performScrollTo().assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }

    /** No reachable agent carries the requested name; the card asks the sender for the server name. */
    @Test fun noMatchingAgentAsksTheSenderForTheServerName() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        state(field(vm, "fleet").get(vm), "states", emptyMap<String, FleetState>())
        runBlocking { frame("Somebody") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Approve").assertIsNotEnabled()
        rule.onNodeWithText("Waiting for a matching agent. Ask the sender to include the server name.")
            .performScrollTo().assertIsDisplayed()
        assertTrue(server1.writes.isEmpty())
    }


    // ---- 2.2.20: what is under the finger stays there when the agent proposes or the list changes ----

    private val later = "M4N5P6"

    /** The agent proposes a second message, under [later], while the first one still waits. */
    private suspend fun secondFrame(text: String = "Second message.") {
        source.frame = "⏺ Here is the request:\n" + (fixtureMessageFrame(code, exact, "Hermes on server1") + "\n\n" +
            fixtureMessageFrame(later, text, "Hermes on server1")).prependIndent("  ")
        vm.readPane("p1")
        assertEquals(2, vm.crossServerCardsFor("p1").size)
    }

    @Test fun anOpenQuestionStaysOpenWhenANewerProposalArrives() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        runBlocking { frame("Hermes on server1") }
        rule.setContent { CrossServerPanel(vm, "p1") }
        rule.onNodeWithText("Proposal $code, expires", substring = true).assertExists()
        val yes = rule.onNodeWithText("Yes, send").fetchSemanticsNode().positionOnScreen
        rule.runOnUiThread { runBlocking { secondFrame() } }
        rule.waitForIdle()
        rule.onNodeWithText("Proposal $later, expires", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Proposal $code, expires", substring = true).assertExists()
        rule.onNodeWithText("1 more proposal is waiting on its card.").assertExists()
        assertEquals("Yes stays where it was", yes, rule.onNodeWithText("Yes, send").fetchSemanticsNode().positionOnScreen)
    }

    @Test fun aHeldApproveNeverSendsTheNextProposal() {
        vm.changeAskBeforeAgentMessages(true)
        vm.changeAgentMessaging(true)
        // As long as the first message, so that the next card's Approve lands right under the finger.
        runBlocking { frame("Hermes on server1"); secondFrame(exact.replace("cron", "sync")) }
        // Both questions put aside: the cards themselves are what the finger is on.
        vm.crossServerCardsFor("p1").forEach(vm::deferCrossServerDialog)
        rule.setContent { CrossServerPanel(vm, "p1") }
        val first = vm.crossServerCardsFor("p1").first()
        val at = rule.onAllNodesWithText("Approve")[0].fetchSemanticsNode().boundsInRoot.center
        rule.onRoot().performTouchInput { down(at) }
        rule.runOnUiThread { vm.cancelCrossServerCard(first); vm.closeCrossServerCard(first) }
        rule.waitForIdle()
        assertEquals("the next Approve is under the finger", at, rule.onNodeWithText("Approve").fetchSemanticsNode().boundsInRoot.center)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(AppViewModel.CrossServerState.PENDING, vm.crossServerCardsFor("p1").single().state)
        assertTrue(server1.writes.isEmpty())
    }

    private fun unnameServer1() {
        val unnamed = server1.server.copy(name = "")
        rule.runOnUiThread {
            val watched = runBlocking { server1.client.panes() }
            state(vm, "servers", listOf(source.server, unnamed))
            state(field(vm, "fleet").get(vm) as Fleet, "states", mapOf(unnamed.id to FleetState(unnamed, watched, null, 0)))
        }
    }

    private suspend fun frame(to: String, text: String = exact): AppViewModel.CrossServerCard {
        vm.readPane("p1")
        source.frame = "⏺ Here is the request:\n" + fixtureMessageFrame(code, text, to).prependIndent("  ")
        vm.readPane("p1")
        return vm.crossServerCardsFor("p1").single().also { assertEquals(text, it.text) }
    }

    /** Claude on the server the phone has open: the source of the proposal. */
    private class Source : Herdr.Commands {
        val server = Server(id = "laptop", name = "laptop", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        override var connection: Any? = Any()
        var frame = "Normal source output"
        val writes = mutableListOf<String>()
        val pane get() = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", scrollOffset = 0, terminalId = "claude-term")
        override suspend fun bulk(command: String): ExecResult = error("Unexpected bulk command")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ExecResult(0, """{"ok":true,"busy":{"p1":0}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"claude-term","scroll":{"offset_from_bottom":0}}}}""", "")
            "'--source' 'recent'" in command -> ExecResult(0, frame, "")
            "'--source' 'visible'" in command -> ExecResult(0, "❯ ", "")
            "'agent' 'prompt'" in command -> { writes += command; ExecResult(0, "", "") }
            else -> error("Unexpected source command: $command")
        }
    }

    /** server1, watched by Fleet, with the rows `herdr pane list` and `herdr tab list` give there. */
    private class Server1 : Herdr.Commands {
        val server = Server(id = "server1", name = "server1", host = "127.0.0.1", port = 2, user = "fixture", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        override var connection: Any? = Any()
        var beforeWrite: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        val writes = mutableListOf<String>()
        override suspend fun bulk(command: String): ExecResult =
            if ("'pane' 'list'" in command) ExecResult(0, """{"id":"cli:pane:list","result":{"panes":[$CLAUDE,$HERMES]}}
@@herdrdroid-tabs@@
{"id":"cli:tab:list","result":{"tabs":[{"tab_id":"w2:t2","label":"claude"},{"tab_id":"w2:t6","label":"hermes"}]}}""", "")
            else ExecResult(1, "", "not in this fixture")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ExecResult(0, """{"ok":true,"busy":{"w2:p9":0,"w2:p5":0}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.endsWith("'pane' 'get' 'w2:p9'") -> ExecResult(0, """{"id":"cli:pane:get","result":{"pane":$HERMES,"type":"pane_info"}}""", "")
            "'--source' 'visible'" in command -> ExecResult(0, "❯ ", "")
            "'agent' 'prompt'" in command -> { beforeWrite?.await(); writes += command; ExecResult(0, "", "") }
            else -> error("Unexpected server1 command: $command")
        }

        companion object {
            const val HERMES = """{"agent":"hermes","agent_session":{"agent":"hermes","kind":"id","source":"herdr:hermes","value":"local-0a90b0f4004e689564430e279fe241242bfcd4c6ec8b3d6403e31424e3e98b0f"},"agent_status":"idle","cwd":"/home/user","focused":false,"foreground_cwd":"/home/user/agents/hermes","pane_id":"w2:p9","revision":1,"scroll":{"max_offset_from_bottom":151,"offset_from_bottom":0,"viewport_rows":47},"tab_id":"w2:t6","terminal_id":"term_6603a9992f0f05","terminal_title":"user@server1: ~","terminal_title_stripped":"user@server1: ~","workspace_id":"w2"}"""
            const val CLAUDE = """{"agent":"claude","agent_session":{"agent":"claude","kind":"id","source":"herdr:claude","value":"9989db43-2c5c-42c9-b31c-eab9c4663226"},"agent_status":"working","cwd":"/home/user","focused":false,"foreground_cwd":"/home/user/agents/claude","pane_id":"w2:p5","revision":2,"scroll":{"max_offset_from_bottom":0,"offset_from_bottom":0,"viewport_rows":47},"tab_id":"w2:t2","terminal_id":"term_6603a9992d9361","terminal_title":"Server1","terminal_title_stripped":"Server1","workspace_id":"w2"}"""
        }
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }
}
