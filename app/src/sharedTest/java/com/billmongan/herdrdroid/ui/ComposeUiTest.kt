package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.idleMainLooperRule
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.CodexQueuedQuestion
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.transcript.rowsOf
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI tests. They run on the JVM under Robolectric with the unit tests, and the same file
 * runs on an emulator in CI (src/sharedTest is in both source sets).
 */
@RunWith(AndroidJUnit4::class)
class ComposeUiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = idleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** View models a test made without its own teardown; each is cleared after the test (2.2.8). */
    private val made = mutableListOf<AppViewModel>()

    @After fun clearViewModels() {
        if (made.isNotEmpty()) rule.runOnUiThread { made.forEach { it.clearForTest() } }
    }

    /** 2.1.5/2.2.0: the cross-server card shows source, destination and message, offers a choice when asked, and Approve and Cancel; it never asks for a typed code. */
    @Test fun crossServerCardShowsTheMessageAndOffersChoicesApproveAndCancel() {
        val text = "Review the build.\nKeep  both spaces."
        val choices = listOf("Claude on Other server · h:22 · w1:p1", "Codex on Another server · h:22 · w1:p2")
        val picked = mutableListOf<String>()
        var cancelled = 0
        var approved = 0
        var state by mutableStateOf(AppViewModel.CrossServerState.PENDING)
        var note by mutableStateOf<String?>(null)
        var destination by mutableStateOf<String?>(null)
        rule.setContent {
            Box(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                CrossServerCardView("Claude on Source server", "Codex", destination, text, "K7P3QX", state, note,
                    if (state == AppViewModel.CrossServerState.PENDING) choices else emptyList(),
                    onChoose = { picked += it }, onApprove = if (destination != null) ({ approved++ }) else null,
                    onCancel = { cancelled++ }, onClose = {})
            }
        }
        rule.onNodeWithText("Cross-server message").assertIsDisplayed()
        rule.onNodeWithText(text).assertIsDisplayed()
        rule.onNodeWithText("From: Claude on Source server").assertIsDisplayed()
        rule.onNodeWithText("To: not chosen", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("type", substring = true, ignoreCase = true).assertCountEquals(0)
        // No destination yet: Approve is there but does nothing.
        rule.onNodeWithText("Approve").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText(choices[1]).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf(choices[1]), picked); destination = "Codex on Another server" }
        rule.onNodeWithText("To: Codex on Another server").assertIsDisplayed()
        rule.onNodeWithText("Approve").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, approved) }
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, cancelled) }
        rule.runOnIdle { state = AppViewModel.CrossServerState.SENT; note = "Message sent." }
        rule.onNodeWithText("Message sent.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Close").performScrollTo().assertIsDisplayed()
        rule.onAllNodesWithText("Cancel").assertCountEquals(0)
        rule.onAllNodesWithText("Approve").assertCountEquals(0)
        rule.onAllNodesWithText(choices[0]).assertCountEquals(0)
    }

    /** 2.2.2: a fresh card keeps Approve and Cancel, with no Retry or Force Send. */
    @Test fun aFreshCrossServerCardKeepsApproveAndCancel() {
        rule.setContent {
            Box(Modifier.width(320.dp)) {
                CrossServerCardView("Claude on Source server", "Codex", "Codex on Other server", "Hello.", "K7P3QX",
                    AppViewModel.CrossServerState.PENDING, null, emptyList(), onChoose = {}, onApprove = {},
                    onCancel = {}, onClose = {}, onForce = {})
            }
        }
        rule.onNodeWithText("Approve").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.onAllNodesWithText("Retry").assertCountEquals(0)
        rule.onAllNodesWithText("Force Send").assertCountEquals(0)
    }

    /** 2.2.2: pending again after a busy refusal: Retry, Force Send and Cancel, on a narrow phone. */
    @Test fun aRefusedBusyCrossServerCardShowsRetryForceSendAndCancel() {
        val taps = mutableListOf<String>()
        rule.setContent {
            Box(Modifier.width(320.dp)) {
                CrossServerCardView("Claude on Source server", "Codex", "Codex on Other server", "Hello.", "K7P3QX",
                    AppViewModel.CrossServerState.PENDING, "Not sent: it is not idle.", emptyList(), onChoose = {},
                    onApprove = { taps += "retry" }, onCancel = { taps += "cancel" }, onClose = {},
                    retry = true, onForce = { taps += "force" })
            }
        }
        rule.onAllNodesWithText("Approve").assertCountEquals(0)
        rule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        rule.onNodeWithText("Force Send").assertIsDisplayed().performClick()
        rule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf("retry", "force", "cancel"), taps) }
    }

    /** 2.2.2: any other refusal shows Retry and Cancel only. */
    @Test fun aCrossServerCardRefusedForAnotherReasonHasNoForceSend() {
        rule.setContent {
            Box(Modifier.width(320.dp)) {
                CrossServerCardView("Claude on Source server", "Codex", "Codex on Other server", "Hello.", "K7P3QX",
                    AppViewModel.CrossServerState.PENDING, "Not sent: a question is open in it.", emptyList(), onChoose = {},
                    onApprove = {}, onCancel = {}, onClose = {}, retry = true, onForce = null)
            }
        }
        rule.onNodeWithText("Retry").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.onAllNodesWithText("Force Send").assertCountEquals(0)
        rule.onAllNodesWithText("Approve").assertCountEquals(0)
    }

    /** 2.2.2: Force Send asks first, naming the busy agent and its server; only Send anyway forces. */
    @Test fun crossServerForceDialogAsksBeforeSending() {
        val answers = mutableListOf<String>()
        rule.setContent {
            CrossServerForceDialog("CLAUDE2", "laptop", onSend = { answers += "send" }, onCancel = { answers += "cancel" })
        }
        rule.onNodeWithText("CLAUDE2 on laptop is busy. Send anyway? It will be typed in while it works, and Claude will take the message after its current step.").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Send anyway").performClick()
        rule.runOnIdle { assertEquals(listOf("cancel", "send"), answers) }
    }

    /** 2.2.0: the Yes/No dialog shows the source, the destination and server, and the whole message, scrolling a long one. */
    @Test fun crossServerApprovalDialogShowsEverythingAndAnswersYesNoOrLater() {
        val long = (1..40).joinToString("\n") { "Line $it of the proposed message." }
        val answers = mutableListOf<String>()
        rule.setContent {
            CrossServerApprovalDialog("Claude on Source server", "Hermes on Other server", long, "K7P3QX", waiting = 1,
                onYes = { answers += "yes" }, onNo = { answers += "no" }, onLater = { answers += "later" })
        }
        rule.onNodeWithText("Send this message to another server?").assertIsDisplayed()
        rule.onNodeWithText("From: Claude on Source server").assertIsDisplayed()
        rule.onNodeWithText("To: Hermes on Other server").assertIsDisplayed()
        rule.onNodeWithText("1 more proposal is waiting on its card.").assertIsDisplayed()
        rule.onAllNodesWithText("type", substring = true, ignoreCase = true).assertCountEquals(0)
        // The whole message is there, the last line reachable by scrolling inside the dialog.
        rule.onNodeWithText(long).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("No").performClick()
        rule.onNodeWithText("Yes, send").performClick()
        rule.runOnIdle { assertEquals(listOf("no", "yes"), answers) }
    }

    /** 2.1.1 acceptance D2: four FixtureB panes were eligible and the review showed three (six here, past the old 160 dp box). */
    @Test fun agentProposalListsEveryEligibleDestinationAtFullHeight() {
        val destinations = listOf(
            "Codex · 1 on FixtureB · 10.0.2.2:2202 · w1:p1",
            "Codex · ph-b3 on FixtureB · 10.0.2.2:2202 · w1:p3",
            "Hermes · ph-b4 on FixtureB · 10.0.2.2:2202 · w1:p4",
            "Codex · sib-b2 on FixtureB · 10.0.2.2:2202 · w1:p2",
            "Claude · cl-b5 on FixtureC · 10.0.2.2:2203 · w1:p1",
            "Grok · gk-b6 on FixtureC · 10.0.2.2:2203 · w1:p2",
        )
        val picked = mutableListOf<String>()
        rule.setContent {
            Box(Modifier.height(800.dp).width(360.dp)) { DestinationChoices(destinations, enabled = true) { picked += it } }
        }
        // No inner scroll box: every row is on screen without scrolling.
        destinations.forEach { rule.onNodeWithText(it).assertIsDisplayed() }
        rule.onNodeWithText(destinations[5]).performClick()
        rule.runOnIdle { assertEquals(listOf(destinations[5]), picked) }
    }

    @Test fun agentMessagingSettingsDefaultOffAndPersistExplicitChoice() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val prefs = app.getSharedPreferences("app", android.content.Context.MODE_PRIVATE)
        val before = prefs.all["agentMessagingEnabled"]
        prefs.edit().remove("agentMessagingEnabled").commit()
        val vm = rule.runOnUiThread { AppViewModel(app) }
        try {
            rule.setContent { PluginsScreen(vm, Screen.Servers) }
            rule.onNodeWithTag("plugin-fold-messaging").performScrollTo().performClick()
            val toggle = rule.onNodeWithText("Agent cross-server messaging")
            toggle.performScrollTo().assertIsDisplayed().assertIsOff()
            toggle.performClick().assertIsOn()
            rule.runOnIdle { assertTrue(prefs.getBoolean("agentMessagingEnabled", false)) }
            toggle.performClick().assertIsOff()
            rule.runOnIdle { assertEquals(false, prefs.getBoolean("agentMessagingEnabled", true)) }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
            val editor = prefs.edit()
            if (before is Boolean) editor.putBoolean("agentMessagingEnabled", before)
            else editor.remove("agentMessagingEnabled")
            editor.commit()
        }
    }

    private fun localDateTime(at: Long): String {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val date = java.util.Date(at)
        return "${android.text.format.DateFormat.getMediumDateFormat(context).format(date)} · " +
            android.text.format.DateFormat.getTimeFormat(context).format(date)
    }

    @Test fun directPromptShowsDestinationAndPreservesDraftOnRefusal() {
        val sends = mutableListOf<String>()
        var sent = 0
        rule.setContent {
            PromptRelayDialog("Codex on Lab Box", checking = false, available = true, onDismiss = {},
                onSend = { text ->
                    sends += text
                    if (sends.size == 1) com.billmongan.herdrdroid.herdr.RelayResult.REFUSED
                    else com.billmongan.herdrdroid.herdr.RelayResult.SENT
                }, onSent = { sent++ })
        }
        rule.onNodeWithText("Send prompt to Codex on Lab Box").assertIsDisplayed()
        rule.onNodeWithText("Send prompt").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("Check the build")
        rule.runOnIdle { assertTrue(sends.isEmpty()) }
        rule.onNodeWithText("Send prompt").performClick()
        rule.onNodeWithText("Not sent.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Check the build").assertIsDisplayed()
        rule.onNodeWithText("Send prompt").performClick()
        rule.runOnIdle {
            assertEquals(listOf("Check the build", "Check the build"), sends)
            assertEquals(1, sent)
        }
    }

    @Test fun questionHistoryShowsTheCapturedDateAndTime() {
        val at = 1_730_504_100_000L
        rule.setContent {
            QuestionView(com.billmongan.herdrdroid.transcript.QuestionItem("q", listOf(
                com.billmongan.herdrdroid.transcript.QPart(question = "Use these settings?"),
            ), at = at), 12.5f)
        }
        rule.onNodeWithText("Use these settings?", substring = true).assertIsDisplayed()
        rule.onNodeWithText(localDateTime(at)).assertIsDisplayed()
    }

    @Test fun transcriptShowsRecordedTimesWithoutAddingOneToUntimedHistory() {
        val at = 1_730_504_100_000L
        val replyAt = at + 60_000L
        val queuedAt = replyAt + 60_000L
        val rows = rowsOf(listOf(UserItem("u", "Message"), TextItem("a", "Reply"), UserItem("old", "Untimed history")))
        rule.setContent {
            TranscriptChat(rows, false, "", "Claude", listOf("Pending message" to queuedAt), false,
                12.5f, FontFamily.Default, ChatActions(onQuote = {}),
                state = rememberLazyListState(), itemTimes = mapOf("u" to at, "a" to replyAt))
        }
        val chatList = rule.onNode(hasScrollToIndexAction())
        chatList.performScrollToIndex(1)
        rule.onNodeWithText(localDateTime(at)).assertIsDisplayed()
        rule.onNodeWithText(localDateTime(replyAt)).assertIsDisplayed()
        rule.onNodeWithText("Untimed history").assertIsDisplayed()
        rule.onAllNodesWithText(" · ", substring = true).assertCountEquals(3)
        chatList.performScrollToIndex(4)
        rule.onNodeWithText(localDateTime(queuedAt)).assertIsDisplayed()
    }

    /** 2.1.4 (the user: "make sure all panes do in chat"): the screen view shows Grok's own times, and first-seen ones. */
    @Test fun screenChatShowsGroksTimeAndAFirstSeenTime() {
        val pad = { t: String, c: String -> "     $t" + " ".repeat(maxOf(3, 115 - t.length - c.length)) + c }
        val grokScreen = listOf("", pad("❯ From claude: check the build", "9:08 AM"), "", pad("The build passed.", "9:10 AM"), "").joinToString("\n")
        val now = System.currentTimeMillis()
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                ChatView(grokScreen, null, 12.5f, ReadingFont.SANS, grok = true, agent = "grok", hostTz = -300)
            }
        }
        val asked = checkNotNull(com.billmongan.herdrdroid.herdr.GrokClock.toEpoch("9:08 AM", now, -300))
        val replied = checkNotNull(com.billmongan.herdrdroid.herdr.GrokClock.toEpoch("9:10 AM", now, -300))
        rule.onNodeWithText("The build passed.").assertIsDisplayed()
        rule.onNodeWithText(localDateTime(asked)).assertIsDisplayed()
        rule.onNodeWithText(localDateTime(replied)).assertIsDisplayed()
        rule.onAllNodesWithText("9:10 AM", substring = true).assertCountEquals(0)
    }

    @Test fun screenChatShowsTheTimeTheAppFirstSawAMessage() {
        val at = 1_730_504_100_000L
        val rule60 = "─".repeat(60)
        val screen = listOf(rule60, "> From claude: ping", "", "  ack-agy", "", rule60, ">", rule60,
            "? for shortcuts" + " ".repeat(40) + "Orchestrator (Neon)").joinToString("\n")
        val segs = com.billmongan.herdrdroid.herdr.Reflow.parse(screen, antigravity = true, agent = "agy")
        val msgs = com.billmongan.herdrdroid.herdr.ScreenTimes.messages(segs)
        val times = msgs.associate { it.key to at }
        var seen: List<com.billmongan.herdrdroid.herdr.ScreenTimes.Msg>? = null
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                ChatView(screen, null, 12.5f, ReadingFont.SANS, antigravity = true, agent = "agy", times = times, onSeen = { seen = it })
            }
        }
        rule.onNodeWithText("ack-agy").assertIsDisplayed()
        rule.onAllNodesWithText(localDateTime(at)).assertCountEquals(msgs.size)
        rule.runOnIdle { assertEquals(msgs, seen) }
    }

    private fun pane(status: Status, agent: String = "claude") =
        Pane("w1:p1", "w1:t1", "w1", agent, status, "", "/home/user/agents/claude")

    @Test fun usageDismissButtonDispatchesOnlyAnExplicitTapAndDisablesWhilePending() {
        val pending = androidx.compose.runtime.mutableStateOf(false)
        var clicks = 0
        rule.setContent { UsageOverlayBanner(pending.value) { clicks++; pending.value = true } }
        rule.onNodeWithText("Usage panel is open").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, clicks) }
        rule.onNodeWithText("Dismiss usage").performClick()
        rule.onNodeWithText("Dismissing…").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(1, clicks) }
    }

    /** 2.1.4: a /btw exchange in the chat: the label, the question, the answer as Markdown, no panel chrome. */
    @Test fun btwChatItemShowsTheQuestionAndTheAnswerWithoutThePanel() {
        val q = com.billmongan.herdrdroid.transcript.QuestionItem(
            key = "btw:1:a", state = com.billmongan.herdrdroid.transcript.QState.ANSWERED, agent = "Claude", at = 0L, btw = true,
            parts = listOf(com.billmongan.herdrdroid.transcript.QPart(question = "/btw what is a side question?",
                answer = "A side question is answered without tools.\n\n- It runs while Claude keeps working.")))
        rule.setContent { BtwView(q, 15f) }
        rule.onNodeWithText("btw").assertIsDisplayed()
        rule.onNodeWithText("Side question to Claude").assertIsDisplayed()
        rule.onNodeWithText("what is a side question?").assertIsDisplayed()
        rule.onNodeWithText("A side question is answered without tools.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("It runs while Claude keeps working.", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("Esc to close", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("/btw", substring = true).assertCountEquals(0)
    }

    @Test fun btwBannerClosesOnlyOnATap() {
        var clicks = 0
        rule.setContent { UsageOverlayBanner(false, btw = true) { clicks++ } }
        rule.onNodeWithText("Side question (/btw) is open; its answer is in the chat").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, clicks) }
        rule.onNodeWithText("Close").performClick()
        rule.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun sendQueuesAndOnlyArrowOpensSteerMenuWithoutTakingComposerFocus() {
        var sent = 0
        var steered = 0
        rule.setContent {
            ChatComposer(value = "sample", onValueChange = {}, placeholder = "Message", canSend = true,
                onSend = { sent++ }, working = true, onSteer = { steered++ })
        }
        val composer = rule.onNode(hasSetTextAction())
        composer.assertIsNotFocused()
        rule.onNodeWithText("Send").performClick()
        composer.assertIsNotFocused()
        rule.onNodeWithText("Steer (send immediately)").assertDoesNotExist()
        rule.runOnIdle { assertEquals(1, sent) }

        composer.performClick().assertIsFocused()
        rule.onNodeWithContentDescription("Send options").performClick()
        composer.assertIsFocused()
        rule.onNodeWithText("Steer (send immediately)").performClick()
        composer.assertIsFocused()
        rule.runOnIdle {
            assertEquals(1, steered)
            assertEquals(1, sent)
        }
        rule.onNodeWithText("Send").performClick()
        composer.assertIsFocused()
        rule.runOnIdle { assertEquals(2, sent) }
    }

    @Test fun sessionDrawerReturnsToTopWhenReopened() {
        val open = androidx.compose.runtime.mutableStateOf(true)
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = com.billmongan.herdrdroid.AppViewModel(app).also { made += it }
        rule.setContent {
            Box(Modifier.height(240.dp)) { SessionDrawer(vm, opening = open.value) }
        }
        val list = rule.onNode(hasScrollToIndexAction())
        fun position(): Float {
            val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            return rule.runOnIdle { range.value() }
        }

        list.performScrollToIndex(2)
        assertTrue(position() > 0f)
        rule.runOnIdle { open.value = false }
        assertTrue(position() > 0f)
        rule.runOnIdle { open.value = true }
        assertEquals(0f, position(), 0f)
    }

    @Test fun removingOneOfflineMessageDropsOnlyItsQueuedSend() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = com.billmongan.herdrdroid.AppViewModel(app).also { made += it }
        val target = pane(Status.WORKING)
        // A server is open with no client yet (the link is down): taps queue for it. With no server
        // open at all a tap is dropped instead (2.1.1, Grok's RC review M1).
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm)
            as androidx.compose.runtime.MutableState<Any?>).value =
            com.billmongan.herdrdroid.store.Server(id = "offline", name = "Offline", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                vm.removableSendsFor(target.id).forEach { pending ->
                    PendingMessageRow(
                        title = "Waiting to reconnect",
                        text = pending.text,
                        onRemove = { vm.dismissPending(pending.id) },
                        onSend = null,
                    )
                }
            }
        }
        rule.runOnIdle {
            vm.sendMessage(target, "First message")
            vm.sendMessage(target, "Second message")
        }
        rule.onNodeWithText("Remove").assertDoesNotExist()
        rule.onNodeWithText("First message").performTouchInput { longClick() }
        rule.onNodeWithText("Remove").performClick()
        rule.onNodeWithText("First message").assertDoesNotExist()
        rule.onNodeWithText("Second message").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(1, vm.queuedCount)
            assertEquals(listOf("Second message"), vm.removableSendsFor(target.id).map { it.text })
        }
        // With a server open its checks keep running; @After stops them so later tests can go idle.
    }

    @Test fun unsentMessageLongPressOffersForceSendAndRemove() {
        var forced = 0
        var removed = 0
        rule.setContent {
            PendingMessageRow(
                title = "Waiting for the input line",
                text = "A pending message",
                onRemove = { removed++ },
                onSend = { forced++ },
            )
        }
        val message = rule.onNodeWithText("A pending message")
        message.performTouchInput { longClick() }
        rule.onNodeWithText("Force send immediately").performClick()
        rule.runOnIdle { assertEquals(1, forced) }
        message.performTouchInput { longClick() }
        rule.onNodeWithText("Remove").performClick()
        rule.runOnIdle { assertEquals(1, removed) }
    }

    @Test fun heldMessageShowsForceAndRemoveOnANarrowPhone() {
        rule.setContent {
            Box(Modifier.width(240.dp)) {
                PendingMessageRow(
                    title = "Waiting for the input line",
                    text = "A held message",
                    onRemove = {},
                    onSend = {},
                )
            }
        }
        rule.onNodeWithText("Force send immediately").assertDoesNotExist()
        rule.onNodeWithText("Remove").assertDoesNotExist()
        rule.onNodeWithText("A held message").performTouchInput { longClick() }
        rule.onNodeWithText("Force send immediately").assertIsDisplayed()
        rule.onNodeWithText("Remove").assertIsDisplayed()
    }

    @Test fun paneWaitingForAnAnswerBlocksImmediateQueueDelivery() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = com.billmongan.herdrdroid.AppViewModel(app).also { made += it }
        assertTrue(vm.hasPendingQuestion(pane(Status.NEEDS_YOU)))
        assertEquals(false, vm.hasPendingQuestion(pane(Status.IDLE)))
        val openChoice = """
            ┃ Web Search
            ┃ Allow OpenCode to search the web?
            ┃ 1. Allow search via Example
            ┃ 2. Choose another provider
            ┃ 3. Disable web search
            ┃ ↑↓ select  enter submit  esc dismiss
        """.trimIndent()
        assertTrue(vm.blocksNormalSend(pane(Status.IDLE, "opencode"), openChoice))
    }

    @Test fun questionChoiceDisablesAnswersUntilSendingEnds() {
        val sending = androidx.compose.runtime.mutableStateOf(false)
        var sent = 0
        val question = Prompt("Which color?", listOf(Choice("Blue", "1", true), Choice("Green", "2", true)))
        rule.setContent {
            PromptCard(question, "Claude", onChoice = {
                sent++
                sending.value = true
            }, onKey = {}, onTypeAnswer = {}, sending = sending.value)
        }
        rule.onNodeWithText("Blue").performClick()
        rule.onNodeWithText("Checking").assertIsDisplayed()
        rule.onNodeWithText("Blue").assertIsNotEnabled()
        rule.onNodeWithText("Green").assertIsNotEnabled()
        rule.runOnIdle {
            assertEquals(1, sent)
            sending.value = false
        }
        rule.onNodeWithText("Green").assertIsDisplayed().assertIsEnabled()
        rule.runOnIdle { assertEquals(1, sent) }
    }

    @Test fun statusPillsShowEachState() {
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                Status.entries.forEach { StatusPill(it) }
            }
        }
        listOf("Needs you", "Working", "Done", "Idle", "Shell").forEach { rule.onNodeWithText(it).assertIsDisplayed() }
    }

    @Test fun quotaChipsShowEveryLimitWithItsPercentAndReset() {
        val r = QuotaReading(0, listOf(
            QuotaItem("Current session", 12.0, "3pm"),
            QuotaItem("Current week (all models)", 24.0, "Nov 19, 7:59am"),
        ))
        rule.setContent { QuotaChips(r) }
        rule.onNodeWithText("24%").assertIsDisplayed()
        rule.onNodeWithText("12%").assertIsDisplayed()
        val reset = requireNotNull(com.billmongan.herdrdroid.herdr.holdReset("Nov 19, 7:59am", java.time.ZonedDateTime.now(), clock24 = false))
        rule.onNodeWithText(reset).assertIsDisplayed()
    }

    @Test fun paneCardShowsTitleModelAndUsageAndOpens() {
        var opened = 0
        val q = QuotaReading(0, listOf(QuotaItem("Current week (all models)", 24.0, null)))
        rule.setContent {
            PaneCard(pane(Status.WORKING), preview = "", model = "Opus 5.5 · high", quota = q, checking = false) { opened++ }
        }
        rule.onNodeWithText("Working").assertIsDisplayed()
        rule.onNodeWithText("Opus 5.5 · high").assertIsDisplayed()
        rule.onNodeWithText("24%").assertIsDisplayed()
        rule.onNodeWithText("Opus 5.5 · high").performClick()
        assertEquals(1, opened)
    }

    /**
     * 1.2.8: the question sits in the conversation, scrolling with it; the orange card holds only
     * the answers (the user: "the question boxes show too much text").
     */
    @Test fun questionInTheChatAnswersInTheCard() {
        val long = "Which of these should the deploy use? " + "It decides where the build runs and what it costs. ".repeat(6)
        val p = Prompt(long.trim(), listOf(Choice("Staging", "1", false), Choice("Production", "2", false), Choice("Skip it", "3", false)), selected = "1")
        val picked = mutableListOf<String>()
        rule.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                PromptQuestion(p, agent = "Claude")
                PromptCard(p, agent = "Claude", onChoice = { picked += it.keys }, onKey = {}, onTypeAnswer = {})
            }
        }
        // The question appears once, as the agent's message (1.2.9: heading, then the explanation),
        // and the card says only "Your answer".
        rule.onAllNodesWithText("Which of these should the deploy use?").assertCountEquals(1)
        rule.onAllNodesWithText(long.substringAfter("? ").trim()).assertCountEquals(1)
        rule.onNodeWithText("Claude asks").assertExists()
        rule.onNodeWithText("Your answer").assertExists()
        rule.onNodeWithText("Production").performScrollTo().performClick()
        assertEquals(listOf("2"), picked)
    }

    @Test fun claudeCheckboxActionsAreAnswerRowsAndReviewRequiresAnotherTap() {
        val step = androidx.compose.runtime.mutableIntStateOf(0)
        val input = mutableListOf<String>()
        fun parse(frame: String) = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(frame, true, "claude"))
        val frame = """
            ←  ☐ Runners  ☐ Reports  ✔ Submit  →
            Which test runners should demo-box use?
            ❯ 1. [ ] pytest
              2. [ ] tox
                Next

            Enter to select · Tab/Arrow keys to navigate · Esc to cancel
        """.trimIndent()
        val select = parse(frame)
        val last = parse(frame.replace("[ ] tox\n    Next", "[ ] tox\n    Submit"))
        val review = parse("""
            ←  ☒ Runners  ✔ Submit  →
            Review your answers

            Ready to submit your answers?
            ❯ 1. Submit answers
              2. Cancel
        """.trimIndent())
        rule.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                val p = listOf(select, last, review)[step.intValue]
                PromptCard(p, agent = "Claude", onChoice = {
                    input += checkNotNull(com.billmongan.herdrdroid.herdr.menuKeys(p, it))
                    if (it.label == "Next" || it.label == "Submit") step.intValue++
                }, onKey = { error("Expected an answer row, not a raw key") }, onTypeAnswer = {})
            }
        }
        fun uncheckedChoice(label: String) = rule.onNode(
            hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Unchecked")
        )
        uncheckedChoice("pytest").performScrollTo().performClick()
        assertEquals(listOf("space"), input)
        rule.onNodeWithText("Review answers").assertDoesNotExist()
        val tox = uncheckedChoice("tox").performScrollTo()
        val next = rule.onNodeWithText("Next").performScrollTo()
        assertTrue(tox.fetchSemanticsNode().positionInRoot.y < next.fetchSemanticsNode().positionInRoot.y)
        next.assertIsDisplayed().performClick()
        assertEquals(listOf("space", "down", "down", "enter"), input)
        rule.onNodeWithText("Submit").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("space", "down", "down", "enter", "down", "down", "enter"), input)
        rule.onNodeWithText("Submit answers").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("space", "down", "down", "enter", "down", "down", "enter", "enter"), input)
    }

    /** 1.2.9: Claude's tab bar becomes "Question 1 of 4" and chips; a command gets its own block. */
    @Test fun multiQuestionStepsAndCommandBlock() {
        val p = Prompt("Close listing 537? Both were repaired.", listOf(Choice("Close it", "1", false), Choice("Keep it", "2", false)), selected = "1",
            parts = com.billmongan.herdrdroid.herdr.questionParts(listOf(
                com.billmongan.herdrdroid.herdr.QLine("←  ☒ Close 537  ☐ Stop hook  ☐ Revise 329  ☐ Markup line  ✔ Submit  →"),
                com.billmongan.herdrdroid.herdr.QLine("Close listing 537? Both were repaired.", gapBefore = true),
                com.billmongan.herdrdroid.herdr.QLine("$ git status", gapBefore = true))))
        rule.setContent { PromptQuestion(p, agent = "Claude") }
        rule.onNodeWithText("Question 2 of 4").assertExists()
        rule.onNodeWithText("✓ Close 537").assertExists()
        rule.onNodeWithText("Stop hook").assertExists()
        rule.onNodeWithText("Submit").assertExists()
        rule.onNodeWithText("Close listing 537?").assertExists()
        rule.onNodeWithText("Both were repaired.").assertExists()
        rule.onNodeWithText("git status").assertExists()
        rule.onNodeWithText("←", substring = true).assertDoesNotExist()
        rule.onNodeWithText("☐", substring = true).assertDoesNotExist()
    }

    /**
     * 1.4.8 (the user: "the show terminal button doesn't actually do anything", "only broken if there's a
     * question card"): with a card open, Show terminal switches to the terminal and the card becomes a
     * bar that leads back. Muse's card and Claude's.
     */
    @Test fun showTerminalWithMusesCardOpen() = showTerminal("Muse",
        Prompt("Would you like to run the following command?", listOf(Choice("Allow this stage once (y)", "1", false), Choice("Abort the entire command (esc)", "2", false)), selected = "1"))

    @Test fun showTerminalWithClaudesCardOpen() = showTerminal("Claude",
        Prompt("Do you want to proceed?", listOf(Choice("Yes", "1", false), Choice("No, and tell Claude what to do differently (esc)", "2", false)), selected = "1"))

    private fun showTerminal(agent: String, p: Prompt) {
        val first = p.choices.first().label
        val full = androidx.compose.runtime.mutableStateOf(false)
        val shown = androidx.compose.runtime.mutableStateOf("")
        rule.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                if (full.value) TerminalView(shown.value, if (shown.value.isEmpty()) "timed out" else null, 12.5f)
                CardsInChat(full.value, "p1", androidx.compose.runtime.saveable.rememberSaveableStateHolder()) {
                    PromptCard(p, agent = agent, onChoice = {}, onKey = {}, onTypeAnswer = {}, onShowTerminal = { full.value = true })
                }
            }
        }
        for (screen in listOf("demo screen line one\n⟩ 1. $first", "")) {
            shown.value = screen
            rule.waitForIdle()
            rule.onNodeWithText(first).assertExists()
            rule.onNodeWithText("Show terminal").performScrollTo().performClick()
            rule.waitForIdle()
            assertTrue(full.value)
            rule.onNodeWithText("Terminal").assertExists()
            if (screen.isEmpty()) rule.onNodeWithText("Nothing has been read from this pane yet (timed out). The app keeps trying.").assertExists()
            else rule.onNodeWithText(screen).assertExists()
            // 2.2.19: the terminal shows the question, so the card and any word of it waiting are gone.
            rule.onNodeWithText(first).assertDoesNotExist()
            rule.onNodeWithText("is waiting", substring = true).assertDoesNotExist()
            full.value = false
            rule.waitForIdle()
            rule.onNodeWithText(first).assertExists()
            rule.onNodeWithText("Terminal").assertDoesNotExist()
        }
    }

    // 2.1.2 (the user, 2026-11-21): OpenCode 2.3.2's shell permission, with its "ctrl+f fullscreen" hint,
    // renders its answer buttons, not the terminal-only review note.
    @Test fun openCode232PermissionCardShowsItsButtons() {
        val frame = listOf(
            "  ┃",
            "  ┃  △ Permission required",
            "  ┃",
            "  ┃  \$ echo hi > ~/scratch/x",
            "  ┃",
            "  ┃",
            "  ┃   Allow once   Always allow   Reject     ctrl+f fullscreen  ⇆ select  enter confirm",
            "  ┃",
        ).joinToString("\n")
        val p = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(frame, blocked = false, agent = "opencode-work")).forCard()
        rule.setContent { PromptCard(p, agent = "OpenCode", onChoice = {}, onKey = {}, onTypeAnswer = {}) }
        rule.onNodeWithText("Allow once").assertExists()
        rule.onNodeWithText("Reject").assertExists()
        // 2.1.2 (the user): every button the dialog shows, Always allow included, with its caution.
        rule.onNodeWithText("Always allow").assertExists()
        rule.onNodeWithText("Caution", substring = true).assertExists()
        rule.onNodeWithText("This preview is incomplete", substring = true).assertDoesNotExist()
    }

    // 2.1.2 (the user, 2026-11-21: "Opencode was showing a question card that said it could not be
    // read before"): OpenCode 2.3.2's own question dialog (the "question" tool) is a real card.
    @Test fun codexTextOnlyCardWaitsForTheEchoBeforeEnter() {
        val empty = """
            ? Which host should I use?

            • Working (1m 17s • esc to interrupt)

            • Queued follow-up inputs


              Which host should I use?

              Type your answer

              enter submit   ^] skip   shift+→ main prompt
        """.trimIndent()
        val card = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(empty, true, "codex")).forCard()
        val typed = mutableListOf<Choice>()
        rule.setContent {
            PromptCard(card, agent = "Codex", onChoice = { error("Unexpected pick") },
                onKey = { error("Unexpected key") }, onTypeAnswer = {}, onTypedChoice = { typed += it })
        }
        rule.onNodeWithText("opens an answer field in Chat").performClick()
        val choice = rule.runOnIdle { typed.single() }
        assertEquals(CodexQueuedQuestion.OTHER_KEYS, choice.keys)
        val before = CardGuard("pane", "empty")
        val after = CardGuard("pane", "echo")
        val sent = mutableListOf<Pair<CardInput, CardGuard>>()
        val io = CodexQueuedQuestion.io(send = { input, guard -> sent += input to guard }, look = {
            if (sent.isEmpty()) empty to before else empty.replace("Type your answer", "build-host") to after
        })
        val refusal = kotlinx.coroutines.runBlocking {
            CodexQueuedQuestion.answer(card, choice, "build-host", before, io)
        }
        assertEquals(null, refusal)
        assertEquals(listOf(CardInput.Text("build-host", enter = false) to before,
            CardInput.Keys(listOf("enter")) to after), sent)
    }

    @Test fun openCode232QuestionCardShowsItsOptionsAndOwnAnswerRow() {
        val frame = listOf(
            "  ┃",
            "  ┃  Questions",
            "  ┃",
            "  ┃  Which database should the demo use?",
            "  ┃",
            "  ┃  1. SQLite (Recommended)",
            "  ┃     A local file, nothing to run",
            "  ┃  2. Postgres",
            "  ┃     A server database",
            "  ┃  3. Type your own answer",
            "  ┃",
            "  ┃  ↑↓ select  enter submit  esc dismiss",
            "  ┃",
        ).joinToString("\n")
        val p = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(frame, blocked = false, agent = "opencode")).forCard()
        val picked = mutableListOf<String>()
        val typed = mutableListOf<String>()
        rule.setContent { PromptCard(p, agent = "OpenCode", onChoice = { picked += it.keys }, onKey = {}, onTypeAnswer = {}, onTypedChoice = { typed += it.keys }) }
        rule.onNodeWithText("SQLite (Recommended)").assertExists()
        rule.onNodeWithText("Postgres").performClick()
        rule.onNodeWithText("Type your own answer").performClick()
        rule.onNodeWithText("This preview is incomplete", substring = true).assertDoesNotExist()
        rule.onNodeWithText("couldn't read", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Type a different answer").assertDoesNotExist()
        rule.onNodeWithText("Ctrl+C").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(listOf("2"), picked)
            assertEquals(listOf("3"), typed)
        }
    }

    @Test fun cardAloneHasNoQuestionBody() {
        val p = Prompt("Do you want to proceed with this very particular question?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1")
        rule.setContent { PromptCard(p, agent = "Codex", onChoice = {}, onKey = {}, onTypeAnswer = {}) }
        rule.onNodeWithText("Do you want to proceed with this very particular question?").assertDoesNotExist()
        rule.onNodeWithText("Yes").assertExists()
    }

    /**
     * 1.2.8 (the user: "it snap scrolls when I try to scroll up to read back to the bottom"): once you
     * scroll up, steady new output and a question card at the end must not move the chat.
     */
    @Test fun scrolledUpChatHoldsWhileOutputContinues() {
        val items = androidx.compose.runtime.mutableStateOf((1..40).flatMap { listOf(UserItem("u$it", "Question $it"), TextItem("t$it", "Answer $it")) })
        lateinit var state: androidx.compose.foundation.lazy.LazyListState
        val p = Prompt("Run this command?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1")
        rule.setContent {
            state = rememberLazyListState()
            Box(Modifier.width(380.dp).height(640.dp)) {
                TranscriptChat(
                    rows = rowsOf(items.value), working = true, workingLabel = "Working", agentName = "Claude",
                    pending = emptyList(), more = false, size = 12.5f, family = FontFamily.Default,
                    actions = ChatActions(onQuote = {}),
                    footer = {
                        androidx.compose.foundation.layout.Column {
                            PromptQuestion(p, agent = "Claude")
                            PromptCard(p, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
                        }
                    },
                    state = state, modifier = Modifier.fillMaxSize(),
                )
            }
        }
        rule.waitForIdle()
        // Scroll up twice, as a reader would.
        rule.onRoot().performTouchInput { swipeDown(durationMillis = 300) }
        rule.waitForIdle()
        rule.onRoot().performTouchInput { swipeDown(durationMillis = 300) }
        rule.waitForIdle()
        val held = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
        // Output keeps arriving: ten updates, each with a new exchange.
        for (n in 41..50) {
            items.value = items.value + listOf(UserItem("u$n", "Question $n"), TextItem("t$n", "Answer $n"))
            rule.waitForIdle()
            assertEquals("the chat moved on update $n", held, state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset)
        }
        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed()
    }

    @Test fun pullingDownRefreshes() {
        var refreshed = 0
        rule.setContent {
            PullRefresh({ refreshed++ }, Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) { items(30) { Text("Row $it", Modifier.height(40.dp)) } }
            }
        }
        rule.onRoot().performTouchInput { swipeDown(startY = top + 5f, endY = bottom - 5f, durationMillis = 600) }
        rule.waitForIdle()
        assertTrue("pull to refresh ran", refreshed >= 1)
    }

    @Test fun openingAChatLandsAtTheBottom() {
        val items = (1..60).flatMap { listOf(UserItem("u$it", "Question $it"), TextItem("t$it", "Answer $it")) }
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                TranscriptChat(
                    rows = rowsOf(items), working = false, workingLabel = "", agentName = "Claude",
                    pending = emptyList(), more = false, size = 12.5f, family = FontFamily.Default,
                    actions = ChatActions(onQuote = {}),
                    state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Answer 60").assertIsDisplayed()
        rule.onNodeWithText("Question 1").assertDoesNotExist()
    }

    @Test fun chatStaysAtTheBottomWhenMoreArrives() {
        val items = androidx.compose.runtime.mutableStateOf((1..30).flatMap { listOf(UserItem("u$it", "Question $it"), TextItem("t$it", "Answer $it")) })
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                TranscriptChat(
                    rows = rowsOf(items.value), working = false, workingLabel = "", agentName = "Claude",
                    pending = emptyList(), more = false, size = 12.5f, family = FontFamily.Default,
                    actions = ChatActions(onQuote = {}),
                    state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                )
            }
        }
        rule.waitForIdle()
        // A fresh read adds a long stretch at once, as after the cached chat on opening.
        items.value = items.value + (31..70).flatMap { listOf(UserItem("u$it", "Question $it"), TextItem("t$it", "Answer $it\n" + "more text\n".repeat(4))) }
        rule.waitForIdle()
        rule.onNodeWithText("Answer 70", substring = true).assertIsDisplayed()
    }

    /**
     * The jump-to-latest pill ("↓ N new" / "↓ Latest") shows only away from the bottom, and its
     * count clears as soon as the list is back at the bottom (the user, 2026-11-13: "it says 4 new or
     * latest with a down arrow even though I am at the bottom").
     */
    @Test fun latestPillOnlyAwayFromTheBottom() {
        val items = androidx.compose.runtime.mutableStateOf((1..40).flatMap { listOf(UserItem("u$it", "Question $it"), TextItem("t$it", "Answer $it")) })
        lateinit var state: androidx.compose.foundation.lazy.LazyListState
        rule.setContent {
            state = rememberLazyListState()
            Box(Modifier.width(380.dp).height(640.dp)) {
                TranscriptChat(
                    rows = rowsOf(items.value), working = false, workingLabel = "", agentName = "Claude",
                    pending = emptyList(), more = false, size = 12.5f, family = FontFamily.Default,
                    actions = ChatActions(onQuote = {}),
                    state = state, modifier = Modifier.fillMaxSize(),
                )
            }
        }
        val pill = "Jump to the latest"
        rule.waitForIdle()
        rule.onNodeWithContentDescription(pill).assertDoesNotExist()
        // New messages while at the bottom: still no pill.
        items.value = items.value + listOf(UserItem("u41", "Question 41"), TextItem("t41", "Answer 41"))
        rule.waitForIdle()
        rule.onNodeWithText("Answer 41").assertIsDisplayed()
        rule.onNodeWithContentDescription(pill).assertDoesNotExist()
        // Drag up: the pill shows; new messages are counted.
        rule.onRoot().performTouchInput { swipeDown(durationMillis = 300) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(pill).assertIsDisplayed()
        items.value = items.value + listOf(UserItem("u42", "Question 42"), TextItem("t42", "Answer 42"))
        rule.waitForIdle()
        rule.onNodeWithText("new", substring = true).assertIsDisplayed()
        // Back at the bottom: the pill goes and the count clears.
        rule.runOnIdle { kotlinx.coroutines.runBlocking { state.scrollToItem(state.layoutInfo.totalItemsCount - 1) } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(pill).assertDoesNotExist()
        // Up again: "Latest", not the old count.
        rule.onRoot().performTouchInput { swipeDown(durationMillis = 300) }
        rule.waitForIdle()
        rule.onNodeWithText("Latest", substring = true).assertIsDisplayed()
        rule.onNodeWithText("new", substring = true).assertDoesNotExist()
    }

    /** A short label leaves room: the reset time must not be cut with "…". */
    @Test fun quotaResetTimeIsNotCutWhenThereIsRoom() {
        // An unreadable reset is shown as written, so this one stays long.
        val long = "after the weekly cycle ends"
        val r = QuotaReading(0, listOf(QuotaItem("Session", 12.0, long)))
        rule.setContent { Box(Modifier.width(380.dp)) { QuotaChips(r) } }
        rule.onNodeWithText(long).assertIsDisplayed()
        assertTrue("reset time was cut", !overflows(long))
        assertTrue("label was cut", !overflows("Session"))
    }

    private fun overflows(text: String): Boolean {
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithText(text).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.first().hasVisualOverflow
    }

    @Test fun compactComposerKeepsItsToolsInOneMenu() {
        var picked = ""
        rule.setContent {
            Box(Modifier.width(380.dp)) {
                ChatComposer(
                    value = "", onValueChange = {}, placeholder = "Message Claude", canSend = false, onSend = {},
                    compact = true, menuItems = listOf("Saved messages" to { picked = "Saved messages" }, "Show keys" to { picked = "Keys" }),
                )
            }
        }
        rule.onNodeWithText("Saved messages").assertDoesNotExist()
        rule.onNodeWithText("🎙").assertIsDisplayed()
        rule.onNodeWithText("⋯").performClick()
        rule.onNodeWithText("Show keys").performClick()
        assertEquals("Keys", picked)
    }

    @Test fun incompleteApprovalCardOnlyOffersTheTerminal() {
        var opened = false
        val prompt = Prompt("Review the full command", emptyList(),
            region = listOf("1. Allow once"), terminalReview = true)
        rule.setContent {
            PromptCard(prompt, "Hermes", onChoice = { error("Sent a hidden choice") },
                onKey = { error("Synthesized a key") }, onTypeAnswer = { error("Opened a typed answer") },
                onShowTerminal = { opened = true })
        }
        listOf("1", "Enter", "Esc", "Ctrl+C", "Type a different answer").forEach {
            rule.onNodeWithText(it).assertDoesNotExist()
        }
        rule.onNodeWithText("Show terminal").performClick()
        rule.runOnIdle { assertTrue(opened) }
    }

    @Test fun hermesClarifyOffersPresetTapAndTerminalButNoGenericKeys() {
        val prompt = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt("""
            ask 1 question
            ▸ Which database?
              ▸ 1. SQLite
                2. Postgres
                3. Other (type your answer)
            0/1 answered · ↑/↓ select · Enter confirm and continue · Tab/Shift+Tab switch question · Esc/Ctrl+C cancel
        """.trimIndent(), false, "hermes"))
        val picked = mutableListOf<String>()
        var opened = false
        rule.setContent {
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                PromptCard(prompt, "Hermes", onChoice = { picked += it.keys },
                    onKey = { error("Generic key") }, onTypeAnswer = { error("Typed answer") },
                    onShowTerminal = { opened = true })
            }
        }
        listOf("Enter", "Esc", "Ctrl+C", "Type a different answer", "Other (type your answer)").forEach {
            rule.onNodeWithText(it).assertDoesNotExist()
        }
        rule.onNodeWithText("Postgres").performScrollTo().performClick()
        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf("2"), picked); assertTrue(opened) }
    }

    @Test fun voiceSettingsRequireOptInAndStartAndStopOnlyOnExplicitTap() {
        val enabled = androidx.compose.runtime.mutableStateOf(false)
        val active = androidx.compose.runtime.mutableStateOf(false)
        val appLockEnabled = true // These settings are only shown after the user unlocks.
        val route = androidx.compose.runtime.mutableStateOf(com.billmongan.herdrdroid.voice.VoiceRoute.PHONE)
        rule.setContent {
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                VoiceSettings(com.billmongan.herdrdroid.voice.VoiceUi(enabled.value, { enabled.value = it },
                    { active.value = true }, { active.value = false }, {}, route.value, { route.value = it }), active.value, appLockEnabled)
            }
        }
        rule.onNodeWithText("Start hands-free").assertIsNotEnabled()
        rule.onNodeWithText("Voice Control").performClick()
        rule.runOnIdle { assertTrue(!active.value) }
        rule.onNodeWithText("Start hands-free").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(active.value) }
        rule.onNodeWithText("Stop hands-free").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(!active.value) }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            rule.onNodeWithText("Bluetooth speakers and mic").performScrollTo().performClick()
            rule.runOnIdle { assertEquals(com.billmongan.herdrdroid.voice.VoiceRoute.BLUETOOTH, route.value) }
        }
        rule.onNodeWithText("Confirm message").performScrollTo().assertIsDisplayed()
    }

    @Test fun agentMenusKeepComposerAndDraftWithoutASeparateReadingView() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = rule.runOnUiThread { com.billmongan.herdrdroid.AppViewModel(app) }.also { made += it }
        rule.setContent { AgentScreen(vm, "fixture:pane") }
        rule.onNode(hasSetTextAction()).performTextInput("Synthetic draft")
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Reading mode").assertDoesNotExist()
        rule.onNodeWithText("Leave reading mode").assertDoesNotExist()
        // 2.1.5: the running pill replaces the "Running underneath" menu entry.
        rule.onNodeWithText("Running underneath").assertDoesNotExist()
        rule.onNodeWithText("Usage").performClick()
        rule.onNodeWithText("⋯").performClick()
        rule.onNodeWithText("Reading mode").assertDoesNotExist()
        rule.onNodeWithText("Saved messages").assertIsDisplayed()
        rule.onNodeWithText("Saved messages").performClick()
        rule.onNodeWithText("Synthetic draft").assertExists()
    }

    @Test fun runningPillOpensWhatIsRunningAndMenuHasNoEntry() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = rule.runOnUiThread { com.billmongan.herdrdroid.AppViewModel(app) }.also { made += it }
        val proc = com.billmongan.herdrdroid.herdr.ProcInfo(4242, 1, 1, "npm", "npm test", 30, 1.0, 2048)
        val sub = com.billmongan.herdrdroid.herdr.SubagentInfo("a1", "a1.jsonl", "Review", 0, true, 3)
        val work = com.billmongan.herdrdroid.herdr.WorkInfo(listOf(proc), listOf(sub), emptyList(), agentOwnedOnly = true)
        val shown = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            if (!shown.value) AgentScreen(vm, "fixture:pane")
            else runningPill(work, null, 0)?.let { RunningPillChip(vm, "fixture:pane", it) }
        }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Running underneath").assertDoesNotExist()
        rule.onNodeWithText("Usage").performClick()
        rule.runOnIdle { shown.value = true }
        val pill = rule.onNodeWithContentDescription("1 shell and 1 subagent running")
        pill.assertIsDisplayed()
        rule.onNodeWithText("1 shell, 1 subagent").assertIsDisplayed()
        val labels = pill.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label
        assertEquals("Show what's running", labels)
        pill.performClick()
        rule.runOnIdle { assertEquals(Screen.Work("fixture:pane"), vm.screen) }
    }

    @Test fun grokQueueDoesNotSupplyMissingQuestionOrChoices() {
        // A blocked status by itself doesn't supply a question. Deliberately make a queued
        // message look like a menu; the queued text is never a question source.
        grokChatWithQueue("│ ❯ │\nShift+Tab:mode")
        rule.onNodeWithText("Queued in Grok", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Grok asks").assertDoesNotExist()
        rule.onNodeWithText("Your answer").assertDoesNotExist()
        rule.onAllNodesWithText("2 (●) Second draft option", substring = true).assertCountEquals(1)
    }

    @Test fun grokQuestionAndChoicesAreTogetherBeforeTheQueue() {
        val keys = mutableListOf<String>()
        grokChatWithQueue("""
            ┃  ?  Which format should the report use?
            ┃  1 (●) Plain text
            ┃  2 (○) Markdown
            ┃
            1/2:answer  │  ←/→:question  │  z:type  │  Shift+X:dismiss  │  Esc:scrollback
        """.trimIndent()) { keys.addAll(it) }
        val question = rule.onNodeWithText("Which format should the report use?").assertExists()
        val choice = rule.onNodeWithText("Markdown").assertExists()
        val queuedFirst = rule.onNodeWithText("First queued message").assertExists()
        val queuedSecond = rule.onNodeWithText("Second draft option", substring = true).assertExists()
        fun top(node: androidx.compose.ui.test.SemanticsNodeInteraction) = node.fetchSemanticsNode().positionInRoot.y
        assertTrue(top(question) < top(choice))
        assertTrue("Grok's choices should not appear under the queued messages", top(choice) < top(queuedFirst))
        assertTrue(top(queuedFirst) < top(queuedSecond))
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        question.assertIsDisplayed()
        choice.assertIsDisplayed().performClick()
        assertEquals(listOf("down", "enter"), keys)
    }

    private fun grokChatWithQueue(screen: String, onKeys: (List<String>) -> Unit = {}) {
        val prompt = com.billmongan.herdrdroid.herdr.detectPrompt(screen, blocked = true, agent = "grok")
        rule.setContent {
            Box(Modifier.width(380.dp).height(700.dp)) {
                TranscriptChat(
                    rows = rowsOf(listOf(UserItem("delivered", "Write a report"))),
                    working = false, workingLabel = "", agentName = "Grok",
                    pending = listOf("First queued message" to 0L, "2 (●) Second draft option" to 0L),
                    more = false, size = 12.5f, family = FontFamily.Default,
                    actions = ChatActions(onQuote = {}, queuedNote = "Queued in Grok · not yet in the session log"),
                    footer = {
                        prompt?.let { p ->
                            PromptQuestion(p, agent = "Grok")
                            PromptCard(p, agent = "Grok", onChoice = { onKeys(requireNotNull(com.billmongan.herdrdroid.herdr.menuKeys(p, it))) },
                                onKey = {}, onTypeAnswer = {})
                        }
                    },
                    state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Test fun aReplyOpensFullScreen() {
        var opened: String? = null
        val items = listOf(UserItem("u1", "Question"), TextItem("t1", "The whole answer"))
        rule.setContent {
            // A narrow phone: open the reply menu by holding the message.
            Box(Modifier.width(360.dp).height(600.dp)) {
                TranscriptChat(
                    rows = rowsOf(items), working = false, workingLabel = "", agentName = "Claude",
                    pending = emptyList(), more = false, size = 12.5f, family = FontFamily.Default,
                    actions = ChatActions(onQuote = {}, onForward = {}, onOpen = { opened = it }, focusKey = "t1"),
                    state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                )
            }
        }
        rule.onNodeWithText("The whole answer").performTouchInput { longClick() }
        listOf("Copy", "Share", "Quote in reply", "Read aloud", "Select text").forEach {
            rule.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
        rule.onNodeWithText("Forward").assertDoesNotExist()
        rule.onNodeWithText("Open full screen").performScrollTo().performClick()
        assertEquals("The whole answer", opened)
    }

    /** Closing a working session asks twice; the folder is never mentioned as deleted. */
    @Test fun closingABusySessionAsksTwice() {
        val server = com.billmongan.herdrdroid.store.Server(name = "devbox2", host = "h", port = 22, user = "u", herdrPath = "herdr")
        val p = Pane("w1:p2", "w1:t2", "w1", "opencode", Status.WORKING, "", "/home/user/course", tabLabel = "course-tutorial")
        var closed = false
        rule.setContent {
            CloseSessionDialog(com.billmongan.herdrdroid.AppViewModel.Session(server, p, Status.WORKING, false, false), onDismiss = {}) { closed = true }
        }
        rule.onNodeWithText("Files in /home/user/course are not touched", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Close session").performClick()
        assertEquals(false, closed)
        rule.onNodeWithText("Close it anyway").performClick()
        assertEquals(true, closed)
    }

    @Test fun aSessionIsNamedByItsTabWhenThatSaysMore() {
        assertEquals("OpenCode · course-tutorial", sessionName(Pane("1", "t", "w", "opencode", Status.IDLE, "", "/x", tabLabel = "course-tutorial")))
        assertEquals("Claude", sessionName(Pane("1", "t", "w", "claude", Status.IDLE, "", "/x", tabLabel = "claude")))
    }
}
