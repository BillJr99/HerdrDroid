package com.billmongan.herdrdroid

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.WaitingTileState
import com.billmongan.herdrdroid.notify.WidgetState
import com.billmongan.herdrdroid.plugins.ServerAdvice
import com.billmongan.herdrdroid.questions.AskItem
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.ShownCard
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.questions.Waiting
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.questions.shownAs
import com.billmongan.herdrdroid.questions.waitingOrder
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.QuestionsScreen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace
import java.io.File

/**
 * 2.3.7 (hd237-needs-you): tests closing the real gaps in "Waiting on you" (QuestionsScreen)
 * across two servers: dialog/request deduplication, private-pane recommendation blocking,
 * approval card tap-to-open chat, menu/widget/tile/notification count parity, and code-page flow.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1600dp")
class NeedsYou237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun setUp() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun hasTextShown(text: String): Boolean =
        rule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    private fun writeCoordinatorHint(side: AskSide, id: String, answer: String, by: String, reason: String) {
        val digest = side.items.getValue(id).getString("digest")
        val file = File(side.hints, "coordinator/$id.json").apply { parentFile?.mkdirs() }
        file.writeText(
            JSONObject()
                .put("v", 1)
                .put("id", id)
                .put("digest", digest)
                .put("answer", answer)
                .put("reason", reason)
                .put("by", by)
                .toString(2),
        )
    }

    /** Gap G3: same question seen both as a screen dialog and as an approval queue request (Q-...) counts once. */
    @Test fun g3SameQuestionAsDialogAndApprovalQueueRequestShowsOnce() {
        val pane = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/work/demo", tabLabel = "worker", terminalId = "t1")
        val cmd = "rm -rf /work/demo/old-cache"
        val item = AskItem(
            id = "Q-7a1b",
            digest = AskSide.digestOf("Q-7a1b$cmd"),
            created = 1_700_000_000L,
            expires = 1_700_086_400L,
            pane = "worker",
            tab = "tab",
            agent = "claude",
            host = "builder",
            cwd = "/work/demo",
            command = cmd,
            cut = false,
            summary = "Removes old cache.",
            reason = "Cleanup.",
            undo = Undo.NO,
        )
        val row = AskRow("srv-a", "Alpha", item, skew = 0L)
        val dialog = Prompt(
            question = "Approve tool call?",
            choices = listOf(Choice("Yes", "1", pressEnter = false), Choice("No", "2", pressEnter = false)),
            selected = "1",
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, cmd))),
        )
        val shown = ShownCard("srv-a", pane, dialog)
        assertTrue("the dialog asks for the command of the request", row.shownAs(shown))

        // Another question that only mentions the request, or quotes its command, never hides it.
        for (words in listOf("Q-7a1b waits in the approval queue.", "Queued as Q-7a1b: $cmd")) {
            val other = dialog.copy(question = "Go on with the rest?", parts = QuestionParts(emptyList(), listOf(QBlock(QKind.TEXT, words))))
            assertTrue(words, !row.shownAs(ShownCard("srv-a", pane, other)))
        }
        for (title in listOf("Should I document $cmd before continuing?", "$cmd --force", "Run:\n$cmd\n--force x"))
            assertTrue(title, !row.shownAs(ShownCard("srv-a", pane, dialog.copy(question = title, parts = null))))
        assertTrue("on rows of its own", row.shownAs(ShownCard("srv-a", pane, dialog.copy(question = "Run this?\n  rm -rf\n  /work/demo/old-cache", parts = null))))
    }

    /** Gap G4: recommendations are never shown for a private pane, neither on approval queue cards nor on dialog cards. */
    @Test fun g4PrivatePaneNeverShowsRecommendationInListOrChat() {
        val rig = AskRig()
        try {
            rig.coordinator("lead")
            val leadPane = rig.vm.panes.single { it.tabLabel == "lead" }
            val privatePane = rig.a.pane()
            rig.vm.savePrivateMarks(
                rig.a.server.id,
                ServerAdvice.PrivatePanes(names = emptyList(), panes = listOf(privatePane.id, leadPane.id), unreadable = "cached"),
            )

            // 1. Approval queue request from a private pane with a coordinator hint on disk must return null hint.
            rig.a.ask("Q-priv1", command = "", tab = "tab", summary = "Private action.")
            writeCoordinatorHint(rig.a, "Q-priv1", answer = "yes", by = "lead", reason = "Looks safe.")
            rig.a.ask("Q-priv2", command = "touch demo.txt", tab = "tab", summary = "Another private pane action.")
            writeCoordinatorHint(rig.a, "Q-priv2", answer = "yes", by = "lead", reason = "Looks safe.")
            rig.read()
            assertNull("blank-command private request must never show recommendation", rig.vm.waiting.hintOf(rig.row("Q-priv1")))
            assertNull("private-pane request must never show recommendation", rig.vm.waiting.hintOf(rig.row("Q-priv2")))

            // An agent can still suggest an answer locally, even with a coordinator file present.
            rig.a.suggest("Q-priv2", answer = "no", by = "worker")
            rig.read()
            val own = checkNotNull(rig.vm.waiting.hintOf(rig.row("Q-priv2")))
            assertEquals("worker", own.by)
            assertFalse(own.coordinator)
            assertFalse(own.approve)

            // 2. Dialog card on a private pane (even coordinator's own "(Recommended)" choice) must return null advice.
            val prompt = Prompt(
                question = "Proceed with private notes?",
                choices = listOf(Choice("Yes (Recommended)", "1", pressEnter = false), Choice("No", "2", pressEnter = false)),
                selected = "1",
            )
            assertNull(
                "private pane dialog must never show recommendation",
                rig.vm.questionAdvice(rig.a.server.id, leadPane.id, prompt),
            )
        } finally {
            rig.close()
        }
    }

    /** Gap G7: approval queue card header in Waiting on you shows agent, server, age, and tapping it opens that pane's chat. */
    @Test fun g7ApprovalQueueCardHeaderShowsNameServerAgeAndTapOpensChat() {
        val rig = AskRig(AskSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            rig.a.ask("Q-open1", tab = "tab", summary = "Deploy staging.")
            rig.read()
            rule.setContent { QuestionsScreen(rig.vm) }
            rule.waitForIdle()

            assertTrue("agent name shown on approval card", hasTextShown("worker"))
            assertTrue("server name shown on approval card", hasTextShown("Server-Alpha"))
            assertTrue("wait age shown on approval card", hasTextShown("waiting"))

            val header = rule.onNode(hasContentDescription("Open worker on Server-Alpha") and hasClickAction(), useUnmergedTree = true)
            header.assertExists("Approval card header must be tappable to open the agent's chat")
            header.performClick()
            rule.waitForIdle()
            assertEquals("tapping approval card header opens that pane's chat", Screen.Agent("p1"), rig.vm.screen)
        } finally {
            rig.close()
        }
    }

    /** Gap G9: menu badge, home-screen widget, quick-settings tile, and waiting summary notification all equal the list count. */
    @Test fun g9MenuWidgetTileAndNotificationCountsEqualTheList() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        val rig = AskRig(AskSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            val blockedA = rig.a.pane().copy(status = Status.NEEDS_YOU)
            val idleA2 = Pane("p2", "tab2", "w1", "codex", Status.IDLE, "", "/work", tabLabel = "builder", terminalId = "t-a2")
            val idleB = rig.b.pane()
            rig.state("panes", listOf(blockedA, idleA2))
            rig.seed(error = null)

            // 1 NEEDS_YOU dialog on Server-Alpha + 1 Q-... on Server-Alpha (idle p2) + 1 Q-... on Server-Beta = 3 waiting.
            rig.a.ask("Q-cnt1", tab = "tab2", summary = "Run migration.")
            rig.b.ask("Q-cnt2", tab = "tab", summary = "Clear cache.")
            rig.read()

            // Simulate user leaving Waiting on you (aggregator resets to empty while hidden).
            rig.vm.questionsFeed.hide()
            rig.vm.widgetSeen(rig.a.server.id, listOf(blockedA, idleA2), complete = true)
            rig.vm.widgetSeen(rig.b.server.id, listOf(idleB), complete = true)
            rig.vm.refreshWaitingSummaryAndTile()
            rig.idle()

            val menuCount = rig.vm.openQuestionCount()
            assertEquals("menu count must include NEEDS_YOU plus both servers' Q-... requests", 3, menuCount)

            val widgetCount = WidgetState.read(AppPrefs(app).widgetState).waiting
            assertEquals("widget count must equal menu/list count", menuCount, widgetCount)

            assertEquals("quick-settings tile count must equal menu/list count", menuCount, WaitingTileState.count)

            val nm = checkNotNull(app.getSystemService(NotificationManager::class.java))
            val summary = nm.activeNotifications.firstOrNull { it.id == Notify.WAITING_NOTIFICATION_ID }?.notification
            assertNotNull("waiting summary notification must be posted", summary)
            val title = summary!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            assertEquals("notification title count must equal menu/list count", "$menuCount waiting", title)
        } finally {
            Notify.clearWaiting(app)
            rig.close()
        }
    }

    /**
     * Two-server Compose test (brief requirement): shows items from two servers oldest first,
     * shows coordinator recommendation, opens the code page for a needs-a-code request, and removes
     * a row answered elsewhere on the next refresh.
     */
    @Test fun twoServersComposeListShowsRecommendationsCodePageAndDropsAnsweredElsewhere() {
        val rig = AskRig(AdviceSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            rig.coordinator("lead")
            rig.a.ask("Q-a1", command = "touch alpha.txt", age = 300, tab = "tab", summary = "Create alpha marker.")
            writeCoordinatorHint(rig.a, "Q-a1", answer = "yes", by = "lead", reason = "Creates one empty file.")
            rig.a.exits["Q-a1"] = 5 // needs a 6-digit code
            rig.b.ask("Q-b1", command = "touch beta.txt", age = 60, tab = "tab", summary = "Create beta marker.")
            rig.read()

            rule.setContent { QuestionsScreen(rig.vm) }
            rule.waitForIdle()

            // Both servers and both requests are shown, with coordinator recommendation on Q-a1.
            assertTrue("Server-Alpha row shown", hasTextShown("Create alpha marker."))
            assertTrue("Server-Beta row shown", hasTextShown("Create beta marker."))
            assertTrue("Server-Alpha label shown", hasTextShown("Server-Alpha"))
            assertTrue("Server-Beta label shown", hasTextShown("Server-Beta"))
            assertTrue("Coordinator recommendation shown", hasTextShown("Coordinator recommends"))

            // Tapping Approve on Q-a1 (needs a code) opens the code page as in chat.
            rule.onAllNodesWithTag("ask-approve", useUnmergedTree = true)[0].performClick()
            rig.idle()
            rule.waitForIdle()
            rule.onNodeWithTag("code-field", useUnmergedTree = true).assertExists("Needs-a-code request must open the code page")
            assertTrue("Code page names Server-Alpha", hasTextShown("Code for Server-Alpha"))

            // When Q-b1 is answered elsewhere, the next refresh removes its row from the list.
            rig.b.end("Q-b1", "approved", "telegram")
            rig.read()
            rule.waitForIdle()
            assertFalse("Request answered elsewhere must leave the list", hasTextShown("Create beta marker."))
        } finally {
            rig.close()
        }
    }

    @Test fun olderRequestOpensSecondTab() = checkTwoTabs("builder", "p2")

    @Test fun newerRequestOpensFirstTab() = checkTwoTabs("worker", "p1")

    private fun checkTwoTabs(label: String, paneId: String) {
        val rig = AskRig(AskSide("Server-Alpha"))
        try {
            val other = Pane("p2", "tab2", "w1", "codex", Status.IDLE, "", "/work",
                tabLabel = "builder", terminalId = "t-a2")
            rig.state("panes", listOf(rig.a.pane(), other))
            // Older request on the second tab, newer on the first: both must list, oldest first.
            rig.a.ask("Q-new", tab = "tab", summary = "Deploy staging.", age = 60)
            rig.a.ask("Q-old", tab = "tab2", summary = "Clear cache.", age = 300, agent = "codex")
            rig.read()
            rule.setContent { QuestionsScreen(rig.vm) }
            rule.waitForIdle()

            assertTrue("older second-tab request shown", hasTextShown("Clear cache."))
            assertTrue("newer first-tab request shown", hasTextShown("Deploy staging."))
            val oldTop = rule.onNode(hasText("Clear cache.", substring = true), useUnmergedTree = true)
                .getUnclippedBoundsInRoot().top
            val newTop = rule.onNode(hasText("Deploy staging.", substring = true), useUnmergedTree = true)
                .getUnclippedBoundsInRoot().top
            assertTrue("oldest request lists first", oldTop < newTop)

            rule.onNode(
                hasContentDescription("Open $label on Server-Alpha") and hasClickAction(),
                useUnmergedTree = true,
            ).performClick()
            rule.waitForIdle()
            assertEquals(Screen.Agent(paneId), rig.vm.screen)
        } finally {
            rig.close()
        }
    }
}
