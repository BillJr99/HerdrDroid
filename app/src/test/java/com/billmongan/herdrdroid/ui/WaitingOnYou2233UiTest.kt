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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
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
    private fun List_(asks: List<AskRow> = emptyList(), questions: List<QuestionEntry> = emptyList(), messages: List<StuckMessage> = emptyList(),
                      problems: List<AppViewModel.ServerProblem> = emptyList()) =
        QuestionsList(questions, now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { e, _, c -> events += "${e.source.pane.id}:${c.label}" },
            onKey = { _, _, _ -> }, onType = { _, _, _ -> }, serverProblems = problems, onReconnect = { events += "reconnect:$it" },
            asks = asks, askForm = if (asks.isEmpty()) null else { -> androidx.compose.material3.Text("the form") },
            messages = messages, onMessageOpen = { events += "chat:${it.paneId}" })

    private fun top(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().top

    @Test fun whatStopsAnAgentIsOnTopAndAllRequestsAreOneFormUnderIt() {
        rule.setContent { List_(listOf(ask("new", 1), ask("old", 90)), listOf(question("late", 2), question("early", 3)),
            listOf(StuckMessage("q1", "desk", "Desk", "p7", "Claude", "a message", now - 60_000, null))) }
        rule.onAllNodesWithText("the form").assertCountEquals(1)
        val tops = listOf("Which one for early?", "Which one for late?", "the form").map(::top)
        assertEquals(tops.sorted(), tops)
    }

    /** An agent that is done and whose message asks: its question, the way to its chat, and Dismiss. Never an approval. */
    @Test fun aQuestionInAMessageIsARowOfItsOwn() {
        val q = checkNotNull(TextQuestion.of("The beds are dug. Want me to plant the beans now?"))
        val w = com.billmongan.herdrdroid.ProseWait("desk", "Desk", Pane("p1", "t1", "w1", "claude", Status.DONE, "", "/garden", tabLabel = "beds", terminalId = "t"), q, "1", now - 240_000)
        rule.setContent { QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
            asks = listOf(ask("old", 90)), askForm = { androidx.compose.material3.Text("the form") }, prose = listOf(w), onProseOpen = { events += "chat" }, onProseDismiss = { events += "dismiss" }) }
        rule.onNodeWithText("Desk · waiting 4m").assertIsDisplayed()
        assertTrue(top("Want me to plant the beans now?") < top("the form"))
        rule.onNodeWithTag("prose-open").performClick()
        rule.onNodeWithTag("prose-dismiss").performClick()
        rule.runOnIdle { assertEquals(listOf("chat", "dismiss"), events) }
    }

    @Test fun anEmptyListSaysSoAndAnOfflineServerIsOneQuietLineUnderIt() {
        var problems by mutableStateOf(emptyList<AppViewModel.ServerProblem>())
        rule.setContent { List_(problems = problems) }
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
        problems = listOf(AppViewModel.ServerProblem("desk", "Desk", "Connection refused"))
        rule.waitForIdle()
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
        rule.onNodeWithText("Desk isn't connected").assertIsDisplayed()
        rule.onNodeWithTag("server-reconnect").performClick()
        rule.runOnIdle { assertEquals(listOf("reconnect:desk"), events) }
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
    private fun tap(tag: String) { rule.onNodeWithTag(tag).performScrollTo(); rest(); rule.onNodeWithTag(tag).performClick(); rest() }
    private fun title(text: String) = rule.onNodeWithTag("ask-title").assertTextEquals(text)
    private fun results() = rule.onAllNodesWithTag("ask-result", useUnmergedTree = true)
    private fun picture(name: String) = rule.onRoot().captureRoboImage("build/reports/tests/queue-cards/$name.png", roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))

    @Test fun oneRequestAtATimeSaysWhoWhereHowLongWhatAndWhy() = screen {
        a.ask("Q-1", undo = "no", age = 240); b.ask("Q-2", age = 30)
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        title("Question 1 of 2")
        rule.onNodeWithText("fixture-a · waiting 4m").assertIsDisplayed()
        rule.onNodeWithTag("ask-summary").assertTextEquals("Makes Q-1.")
        rule.onNodeWithTag("ask-undo").assertTextEquals("This can't be undone.")
        rule.onNodeWithText("Why it asks: The rules ask first.").assertIsDisplayed()
        rule.onNodeWithTag("ask-command").assertTextEquals("touch Q-1.txt")
        rule.onNodeWithContentDescription("Approve for Claude on fixture-a", substring = true).assertIsDisplayed()
        tap("ask-next")
        rule.onNodeWithContentDescription("Deny for Claude on fixture-b", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("ask-summary").assertTextEquals("Makes Q-2.")
    }

    /** The questions page from end to end, on two servers that each want a code of their own: a yes and a no on the first, a wrong code, the right one. */
    @Test fun twoServersAYesANoAWrongCodeAndACodeForEach() = screen {
        a.ask("Q-1", undo = "no", age = 600); a.ask("Q-2", age = 500); b.ask("Q-3", age = 30); a.decideExit = 5; b.decideExit = 5; b.code = "654321"
        rule.runOnUiThread { read() }
        rule.setContent { HerdrTheme(dark = false) { QuestionsScreen(vm) } }
        tap("ask-approve"); tap("ask-deny"); tap("ask-approve")
        title("Review your answers")
        rule.onNodeWithTag("ask-why", useUnmergedTree = true).assertTextEquals("It can't be undone.")
        assertEquals("a choice sends nothing", 0, a.decided.size + b.decided.size)
        rule.onNodeWithTag("code-field").assertDoesNotExist()
        picture("list-review")
        rule.onNodeWithText("Send 3 answers").assertExists()
        tap("ask-send")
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
        // 2.3.0: all of them went through, so there is nothing to close and it goes by itself.
        rule.onNodeWithTag("ask-results-close").assertDoesNotExist()
        rule.runOnUiThread { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6)) }
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
    }

    // Tall, for Robolectric's clock never gives a lazy list the time to prepare its next item, so one that scrolls is never at rest.
    // That all is in reach on a short phone is in QueueCards2233UiTest, where the same form scrolls by itself.
    @Test @Config(qualifiers = "w320dp-h2400dp") fun theFormAndTheCodeFitANarrowPhoneWithLargeText() = screen {
        a.ask("Q-1", undo = "unknown"); a.ask("Q-2"); a.decideExit = 5
        rule.runOnUiThread { read() }
        rule.setContent {
            HerdrTheme(dark = true) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { QuestionsScreen(vm) } }
        }
        fun fits(tag: String) {
            val b = rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
        }
        picture("list-narrow-large")
        for (tag in listOf("ask-approve", "ask-deny", "ask-later", "ask-next")) fits(tag)
        tap("ask-approve"); tap("ask-deny"); fits("ask-send"); tap("ask-send")
        assertEquals("the second one is not even tried", 1, a.decided.size)
        fits("code-field"); fits("code-back")
        picture("list-code-narrow-large")
    }

    /** A long command, and a list that changes before Send: nothing goes, and then all of it with one code. */
    @Test fun aListThatChangedBeforeSendStopsAllOfItAndThenGoesWithOneCode() = screen {
        val long = (1..20).joinToString("\n") { "echo $it" }
        a.ask("Q-1", command = long, age = 600); a.ask("Q-2", command = "touch old.txt", age = 500); b.ask("Q-3", age = 30)
        a.decideExit = 5
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        tap("ask-approve")
        title("Question 1 of 3")
        rule.onNodeWithTag("ask-command").assertTextEquals(long)
        assertTrue("Approve is under it", rule.onNodeWithTag("ask-approve").getUnclippedBoundsInRoot().top >= rule.onNodeWithTag("ask-details").getUnclippedBoundsInRoot().bottom)
        tap("ask-approve"); tap("ask-approve"); tap("ask-deny")
        // Between the choices and Send another request takes the second one's place.
        a.ask("Q-2", command = "touch new.txt", age = 500)
        tap("ask-send")
        assertEquals("nothing went to either server", emptyList<List<String>>(), a.decided + b.decided + a.answers)
        assertEquals(listOf(com.billmongan.herdrdroid.questions.ASK_HELD_BACK, com.billmongan.herdrdroid.questions.ASK_CHANGED, com.billmongan.herdrdroid.questions.ASK_HELD_BACK),
            vm.waiting.batch.results.map { it.text })
        tap("ask-results-close")
        title("Question 2 of 3")
        rule.onNodeWithTag("ask-command").assertTextEquals("touch new.txt")
        tap("ask-approve"); tap("ask-send")
        assertEquals("the server without a code has its answer", listOf("Q-3" to "deny"), b.decided.map { it[0] to it[1] })
        rule.onNodeWithTag("code-field").performTextInput("123456"); rest()
        assertEquals(listOf("123456\n"), a.stdin)
        assertEquals("by its id and the digest that was read", listOf("answer", "-", "yes") + listOf("Q-1", "Q-2").map { "$it:" + a.items.getValue(it).getString("digest") }, a.answers.single())
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
    }

    /** The choices belong to the requests: made on the questions page, they are in the chat too. The code is nowhere. */
    @Test fun leavingHalfWayKeepsTheChoicesAndNotTheCode() = screen {
        a.ask("Q-1", age = 90); a.ask("Q-2"); a.decideExit = 5
        rule.runOnUiThread { read() }
        var inList by mutableStateOf(true)
        rule.setContent { if (inList) QuestionsScreen(vm) else androidx.compose.foundation.layout.Column { PaneAskCards(vm, "p1", a.pane(), questionOpen = false) } }
        tap("ask-approve"); tap("ask-later"); tap("ask-send")
        rule.onNodeWithTag("code-field").performTextInput("123"); rest()
        rule.runOnIdle { inList = false }; rest()
        rule.onNodeWithTag("code-field").assertDoesNotExist()
        assertEquals("Not now is asked again", com.billmongan.herdrdroid.questions.AskPick.YES to null, vm.waiting.batch.pickOf(row("Q-1")) to vm.waiting.batch.pickOf(row("Q-2")))
        title("Question 2 of 2")
        tap("ask-deny"); tap("ask-send")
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
