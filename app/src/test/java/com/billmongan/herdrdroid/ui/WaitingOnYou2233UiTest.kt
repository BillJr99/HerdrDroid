package com.billmongan.herdrdroid.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.AskItem
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.StuckMessage
import com.billmongan.herdrdroid.questions.Undo
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.33: the "Waiting on you" list as it is drawn and tapped. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp")
class WaitingOnYou2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val now = 100_000_000L
    private val events = mutableListOf<String>()

    private fun ask(id: String, minutes: Long = 4, undo: Undo = Undo.YES, cut: Boolean = false, command: String = "touch $id.txt") =
        AskRow("desk", "Desk", AskItem(id, "ab".repeat(32), (now - minutes * 60_000) / 1000, 0, "worker-$id", "w1:t1", "claude", "builder", "/work/demo",
            command, cut, "Makes the file $id.", "The rules ask first.", undo), 0)

    private fun question(id: String, minutes: Long) = QuestionEntry(
        QuestionSource("laptop", "Laptop", true, Pane(id, "tab-$id", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = "t-$id")),
        EntryState.READY, now - minutes * 60_000, prompt = Prompt("Which one for $id?", listOf(Choice("Red", "1", false), Choice("Blue", "2", false)), selected = "1"), target = Any())

    @Composable
    private fun List_(asks: List<AskRow> = emptyList(), questions: List<QuestionEntry> = emptyList(), messages: List<StuckMessage> = emptyList()) =
        QuestionsList(questions, now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { e, _, c -> events += "${e.source.pane.id}:${c.label}" },
            onKey = { _, _, _ -> }, onType = { _, _, _ -> }, onReconnect = { events += "reconnect:$it" },
            asks = asks, askCard = { androidx.compose.material3.Text("card ${it.item.id}") },
            messages = messages, onMessageOpen = { events += "chat:${it.paneId}" })

    private fun top(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().top

    /** Six questions on three computers. Late reads arrive with earlier timestamps during each tap. */
    @Test fun theVisibleAnswerStaysPutAndTakesFiftyTapsDuringThirtySecondsOfReads() {
        val first = question("first", 2)
        val rest = (1..5).map { n ->
            val row = question("other$n", n + 3L)
            row.copy(prompt = row.prompt!!.copy(choices = listOf(Choice("Other$n", "1", false))), source = row.source.copy(serverId = "desk${n % 2}", serverLabel = "Desk ${n % 2}"))
        }
        var rows by mutableStateOf(listOf(first, rest.last().copy(since = now)))
        var sending by mutableStateOf(false)
        rule.setContent {
            QuestionsList(rows, now, sending = { sending && it.key == first.key }, onOpen = {}, onPress = { _, _ -> },
                onChoice = { e, _, c -> events += "${e.source.pane.id}:${c.label}"; sending = true },
                onKey = { _, _, _ -> }, onType = { _, _, _ -> })
        }
        val red = rule.onNode(hasText("Red", substring = true) and hasClickAction())
        val start = red.getUnclippedBoundsInRoot().top
        repeat(50) { n ->
            red.performTouchInput { down(center) }
            rule.runOnIdle {
                val highlight = if (n % 2 == 0) "2" else "1"
                rows = listOf(first.copy(readAt = now + n, prompt = first.prompt!!.copy(selected = highlight))) + rest.take(1 + n % 5)
            }
            rule.waitForIdle()
            assertEquals(start, red.getUnclippedBoundsInRoot().top)
            red.performTouchInput { up() }
            rule.mainClock.advanceTimeBy(96)
            rule.onNodeWithText("Sending…").assertIsDisplayed()
            rule.runOnIdle { sending = false }
            rule.mainClock.advanceTimeBy(504)
        }
        assertEquals(List(50) { "first:Red" }, events)
    }

    /** 2.3.0: three requests of two servers and the questions of a third, no paging. */
    @Test fun everyQuestionOfEveryServerIsThereAtOnceTheOldestFirst() {
        rule.setContent { List_(listOf(ask("new", 1), ask("old", 90), ask("mid", 30).copy(serverId = "shed", serverLabel = "Shed")), listOf(question("late", 2), question("early", 3)),
            listOf(StuckMessage("q1", "desk", "Desk", "p7", "Claude", "a message", now - 60_000, null))) }
        val tops = listOf("Which one for early?", "Which one for late?", "card old", "card mid", "card new").map(::top)
        assertEquals(tops.sorted(), tops)
    }

    /** An agent that is done and whose message asks: its question, the way to its chat, and Dismiss. Never an approval. */
    @Test fun aQuestionInAMessageIsARowOfItsOwn() {
        val q = checkNotNull(TextQuestion.of("The beds are dug. Want me to plant the beans now?"))
        val w = com.billmongan.herdrdroid.ProseWait("desk", "Desk", Pane("p1", "t1", "w1", "claude", Status.DONE, "", "/garden", tabLabel = "beds", terminalId = "t"), q, "1", now - 240_000)
        rule.setContent { QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
            asks = listOf(ask("old", 90)), askCard = { androidx.compose.material3.Text("the card") }, prose = listOf(w), onProseOpen = { events += "chat" }, onProseDismiss = { events += "dismiss" }) }
        rule.onNodeWithText("beds").assertIsDisplayed()
        rule.onNodeWithText("Desk · waiting 4m").assertIsDisplayed()
        assertTrue(top("Want me to plant the beans now?") < top("the card"))
        rule.onNodeWithTag("prose-open").performClick()
        rule.onNodeWithTag("prose-dismiss").performClick()
        rule.runOnIdle { assertEquals(listOf("chat", "dismiss"), events) }
    }

    /** 2.3.0 */
    @Test fun aQuestionTheAgentMovedOnFromSaysSo() {
        val q = checkNotNull(TextQuestion.of("The beds are dug. Want me to plant the beans now?"))
        val w = com.billmongan.herdrdroid.ProseWait("desk", "Desk", Pane("p1", "t1", "w1", "claude", Status.WORKING, "", "/garden", tabLabel = "beds", terminalId = "t"), q, "1", now - 720_000,
            moved = true, working = true)
        rule.setContent { QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
            prose = listOf(w), onProseSend = { _, a -> events += a }) }
        rule.onNodeWithText("Asked 12m ago; working again").assertIsDisplayed()
        rule.onNodeWithText("Yes").performClick()
        rule.runOnIdle { assertEquals(listOf("Yes"), events) }
    }

    @Test fun anEmptyListSaysSo() {
        rule.setContent { List_() }
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
    }

    @Test fun aStuckMessageOpensItsChat() {
        rule.setContent { List_(messages = listOf(StuckMessage("q1", "desk", "Desk", "p7", "Claude", "please run the tests", now - 120_000, null))) }
        rule.onNodeWithText("Desk · waiting 2m").assertExists()
        rule.onNodeWithText("“please run the tests”").assertIsDisplayed()
        rule.onNodeWithTag("stuck-send").assertDoesNotExist()
        rule.onNodeWithTag("stuck-open").performClick()
        rule.runOnIdle { assertEquals(listOf("chat:p7"), events) }
    }

    @Test fun theBarIsThereOnlyWhileSomethingWaits() {
        var count by mutableStateOf(0)
        rule.setContent { WaitingBar(count) { events += "bar" } }
        rule.onNodeWithTag("waiting-bar").assertDoesNotExist()
        count = 3
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Waiting on you, 3. Open the list").performClick()
        rule.runOnIdle { assertEquals(listOf("bar"), events) }
    }

    // ---- the whole screen ----

    private fun screen(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    /** A card takes a tap only once it stands still. */
    private fun rest() { rule.mainClock.advanceTimeBy(600); rule.waitForIdle() }
    private fun tap(tag: String, at: Int = 0) { rule.onAllNodesWithTag(tag)[at].performScrollTo(); rest(); rule.onAllNodesWithTag(tag)[at].performClick(); rest() }
    private fun title(text: String) = rule.onNodeWithTag("ask-title").assertTextEquals(text)
    private fun results() = rule.onAllNodesWithTag("ask-result", useUnmergedTree = true)
    private fun picture(name: String) = rule.onRoot().captureRoboImage("build/reports/tests/queue-cards/$name.png", roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))

    /** 2.3.0: that something went through is no button to tap; what did not is dismissed as before. On the page itself, for the notice takes no height of its own. */
    @Test fun aNoticeThatItWentIsInViewAndHasNothingToTap() = screen {
        a.ask("Q-1")
        rule.runOnUiThread { read(); vm.notice = "Sent 1 to Claude: Yes" }
        rule.setContent { HerdrTheme(dark = false) { QuestionsScreen(vm) } }
        fun buttons(n: Int) = rule.onAllNodes(androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("over-chat"))).assertCountEquals(n)
        rule.onNodeWithText("Sent 1 to Claude: Yes").assertIsDisplayed()
        val b = rule.onNodeWithText("Sent 1 to Claude: Yes").getUnclippedBoundsInRoot()
        val page = rule.onRoot().getUnclippedBoundsInRoot()
        assertTrue("$b in $page", b.bottom - b.top >= 12.dp && b.top >= page.top && b.bottom <= page.bottom && b.left >= page.left && b.right <= page.right)
        buttons(0)
        picture("list-notice")
        for (bad in listOf("Sent /model, but the screen didn't confirm it.", "Nothing was sent.")) {
            rule.runOnIdle { vm.notice = bad }; rule.waitForIdle()
            buttons(1)
        }
    }

    @Test fun eachRequestSaysWhoWhereHowLongWhatAndWhy() = screen {
        a.ask("Q-1", undo = "no", age = 240); b.ask("Q-2", age = 30)
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        rule.onAllNodesWithTag("ask-question").assertCountEquals(2)
        rule.onNodeWithText("fixture-a · waiting 4m").assertIsDisplayed()
        rule.onAllNodesWithTag("ask-summary")[0].assertTextEquals("Makes Q-1.")
        rule.onAllNodesWithTag("ask-undo")[0].assertTextEquals("This can't be undone.")
        rule.onAllNodesWithText("Why it asks: The rules ask first.").assertCountEquals(2)
        rule.onAllNodesWithTag("ask-command")[0].assertTextEquals("touch Q-1.txt")
        rule.onNodeWithContentDescription("Approve for worker on fixture-a", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Deny for worker on fixture-b", substring = true).assertIsDisplayed()
        rule.onAllNodesWithTag("ask-summary")[1].assertTextEquals("Makes Q-2.")
    }

    @Test fun disabledApprovalExplainsThePendingAnswerAndRecovers() = screen {
        a.ask("Q-1")
        rule.runOnUiThread { read() }
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        rule.runOnUiThread {
            vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                vm.waiting.deciding(listOf(row("Q-1"))) { finish.await() }
            }
            assertTrue(vm.waiting.busy(row("Q-1")))
        }
        rule.setContent { HerdrTheme(dark = false) { QuestionsScreen(vm) } }
        try {
            rule.onNodeWithTag("ask-approve").assertIsNotEnabled()
            rule.onNodeWithText("Sending your answer.").performScrollTo().assertIsDisplayed()
        } finally {
            finish.complete(Unit)
        }
        rest()
        rule.onNodeWithTag("ask-approve").assertIsEnabled()
        rule.onNodeWithText("Sending your answer.").assertDoesNotExist()
    }

    /** The questions page from end to end, on two servers that each want a code of their own: a yes and a no on the first, a wrong code, the right one. */
    @Test fun twoServersAYesANoAWrongCodeAndACodeForEach() = screen {
        a.ask("Q-1", undo = "no", age = 600); a.ask("Q-2", age = 500); b.ask("Q-3", age = 30); a.decideExit = 5; b.decideExit = 5; b.code = "654321"
        rule.runOnUiThread { read() }
        rule.setContent { HerdrTheme(dark = false) { QuestionsScreen(vm) } }
        picture("list-all")
        tap("ask-approve")
        rule.onNodeWithTag("ask-why").assertDoesNotExist()
        assertEquals("one tap tried it", 1, a.decided.size)
        rule.onNodeWithTag("code-field").assertExists()
        tap("ask-deny", 1); tap("ask-approve", 2)
        title("Code for fixture-a")
        rule.onNodeWithTag("code-for").assertTextEquals("Type the 6 digits from your authenticator app. They send your 2 answers to fixture-a. Then comes fixture-b, with a code of its own.")
        picture("list-code")
        rule.onNodeWithTag("code-field").performTextInput("999999"); rest()
        assertTrue(vm.waiting.batch.codeNote.orEmpty().endsWith("Your answers are kept."))
        rule.onNodeWithTag("code-note").assertIsDisplayed()
        assertEquals("nothing went to the other server", emptyList<String>(), b.stdin)
        rule.onNodeWithTag("code-field").performTextInput("123456"); rest()
        rule.onNodeWithText("Code for fixture-b").assertExists()
        rule.onNodeWithTag("code-note").assertDoesNotExist()
        rule.onNodeWithTag("code-field").performTextInput("654321"); rest()
        assertEquals(listOf("999999\n", "123456\n") to listOf("654321\n"), a.stdin to b.stdin)
        assertEquals("by its id and the digest that was read", listOf("answer", "-", "yes", "Q-1:" + a.items.getValue("Q-1").getString("digest"), "no", "Q-2:" + a.items.getValue("Q-2").getString("digest")), a.answers.last())
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
        results().assertCountEquals(3)
        for (text in listOf("Approved: Q-1, worker. Made up.", "Denied: Q-2, worker. Made up.", "Approved: Q-3, worker. Made up.")) rule.onNodeWithText(text).assertExists()
        picture("list-results")
        // 2.3.0: it goes by itself.
        rule.runOnUiThread { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6)) }
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
    }

    // Tall, for Robolectric's clock never gives a lazy list the time to prepare its next item, so one that scrolls is never at rest.
    // That all is in reach on a short phone is in QueueCards2233UiTest, where the same form scrolls by itself.
    @Test @Config(qualifiers = "w320dp-h4000dp") fun theFormAndTheCodeFitANarrowPhoneWithLargeText() = screen {
        a.ask("Q-1", undo = "unknown"); a.ask("Q-2"); a.decideExit = 5
        rule.runOnUiThread { read() }
        rule.setContent {
            HerdrTheme(dark = true) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { QuestionsScreen(vm) } }
        }
        fun fits(tag: String) {
            val b = rule.onAllNodesWithTag(tag)[0].performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
        }
        picture("list-narrow-large")
        for (tag in listOf("ask-approve", "ask-deny", "ask-later")) fits(tag)
        tap("ask-approve"); tap("ask-deny", 1)
        assertEquals("the second one is not even tried", 1, a.decided.size)
        fits("code-field"); fits("code-back")
        picture("list-code-narrow-large")
    }

    /** A long command that nobody opens, and a request that changes before the code: the code sends the first, and the other is asked again. */
    @Test fun aRequestThatChangedBeforeTheCodeStopsOnlyItselfAndIsAskedAgain() = screen {
        val long = (1..20).joinToString("\n") { "echo $it" }
        a.ask("Q-1", command = long, age = 600); a.ask("Q-2", command = "touch old.txt", age = 500); b.ask("Q-3", age = 30)
        a.decideExit = 5
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        tap("ask-approve")
        assertEquals("one tap, with a long command nobody opened", 1, a.decided.size)
        tap("ask-deny", 2); tap("ask-approve", 1)
        assertEquals("the server without a code has its answer", listOf("Q-3" to "deny"), b.decided.map { it[0] to it[1] })
        a.ask("Q-2", command = "touch new.txt", age = 500)
        rule.onNodeWithTag("code-field").performTextInput("123456"); rest()
        fun sent(id: String) = listOf("answer", "-", "yes", "$id:" + a.items.getValue(id).getString("digest"))
        assertEquals("by its id and the digest that was read", listOf(sent("Q-1")), a.answers)
        rule.onNodeWithTag("ask-note").assertTextEquals(com.billmongan.herdrdroid.COMMAND_CHANGED)
        rule.onNodeWithTag("ask-command").assertTextEquals("touch new.txt")
        a.code = "654321"
        tap("ask-approve")
        rule.onNodeWithTag("code-field").performTextInput("654321"); rest()
        assertEquals("each code once", listOf("123456\n", "654321\n"), a.stdin)
        assertEquals(listOf(sent("Q-1"), sent("Q-2")), a.answers)
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
    }

    /** The choices belong to the requests: made on the questions page, they are in the chat too. The code is nowhere. */
    @Test fun leavingHalfWayKeepsTheChoicesAndNotTheCode() = screen {
        a.ask("Q-1", age = 90); a.ask("Q-2"); a.decideExit = 5
        rule.runOnUiThread { read() }
        var inList by mutableStateOf(true)
        rule.setContent { if (inList) QuestionsScreen(vm) else androidx.compose.foundation.layout.Column { PaneAskCards(vm, "p1", a.pane(), questionOpen = false) } }
        tap("ask-approve"); tap("ask-later", 1)
        rule.onNodeWithTag("code-field").performTextInput("123"); rest()
        rule.runOnIdle { inList = false }; rest()
        rule.onNodeWithTag("code-field").assertDoesNotExist()
        assertEquals("Not now is asked again", com.billmongan.herdrdroid.questions.AskPick.YES to null, vm.waiting.batch.pickOf(row("Q-1")) to vm.waiting.batch.pickOf(row("Q-2")))
        rule.onAllNodesWithTag("ask-question").assertCountEquals(2)
        tap("ask-approve"); tap("ask-deny", 1)
        rule.onNodeWithText("1", substring = false).assertDoesNotExist()
        rule.onNodeWithTag("code-field").performTextInput("123456"); rest()
        assertEquals(listOf("123456\n"), a.stdin)
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
        rule.runOnIdle { inList = true }; rest()
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
    }

    @Test fun aServerWithAQueueAndNoPluginOffersItAndInstallsAfterOneQuestion() = screen {
        a.ask("Q-1"); a.plugins.listWorks = true
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("ask-offer-install").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-offer-install").performClick()
        assertEquals(emptyList<String>(), a.plugins.ran)
        rule.onNodeWithTag("plugin-confirm").performClick()
        // Reading the bundled files happens off the main thread.
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        assertEquals("Installed and checked. Turned on: Tell agents how you answer.", vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.text)
        rule.onNodeWithTag("ask-offer-install").assertDoesNotExist()
    }

    @Test fun backFromAChatOpenedInTheListReturnsToTheList() = screen {
        lateinit var back: androidx.activity.OnBackPressedDispatcher
        state("chatServerId", a.server.id)
        rule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            BackToWaiting(vm, vm.screen)
        }
        rule.runOnUiThread { vm.openFromWaiting(a.server.id, "p1") }
        rule.waitForIdle()
        assertEquals(Screen.Agent("p1"), vm.screen)
        rule.runOnUiThread { back.onBackPressed() }
        assertEquals(Screen.Questions, vm.screen)
        rule.waitForIdle()
        // Opened from anywhere else, Back is not the list's.
        rule.runOnUiThread { vm.openPane("p1") }
        rule.waitForIdle()
        assertEquals(null, vm.waiting.place.opened)
    }

    @Test @Config(qualifiers = "w360dp-h640dp") fun theListIsFoundWhereItWasLeft() {
        val place = com.billmongan.herdrdroid.questions.WaitingPlace()
        val rows = (1..24).map { StuckMessage("r$it", "desk", "Desk", "p$it", "Claude", "message r$it.", now - (100L - it) * 60_000, null) }
        var here by mutableStateOf(true)
        rule.setContent {
            if (here) QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> }, onType = { _, _, _ -> }, messages = rows, place = place)
        }
        // To the row in one step (the header is row 0): after a scroll by distance, Robolectric's look-ahead never comes to rest.
        rule.onNodeWithTag("questions-list").performScrollToIndex(20)
        rule.waitForIdle()
        here = false
        rule.waitForIdle()
        here = true
        rule.waitForIdle()
        rule.onNodeWithText("“message r20.”").assertExists()
        rule.onNodeWithText("“message r1.”").assertDoesNotExist()
    }
}
