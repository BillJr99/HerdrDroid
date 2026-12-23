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
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: the "Waiting on you" list as it is drawn and tapped. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h2400dp")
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
                      problems: List<AppViewModel.ServerProblem> = emptyList(), view: (AskRow) -> AskView = { AskView(it.item.command.takeIf { _ -> !it.item.cut }) }) =
        QuestionsList(questions, now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { e, _, c -> events += "${e.source.pane.id}:${c.label}" },
            onKey = { _, _, _ -> }, onType = { _, _, _ -> }, serverProblems = problems, onReconnect = { events += "reconnect:$it" },
            asks = asks, askView = view, onAskOpen = { events += "open:${it.item.id}" }, onAskMark = { r, yes -> events += when (yes) { true -> "approve:"; false -> "deny:"; null -> "leave:" } + r.item.id },
            messages = messages, onMessageOpen = { events += "chat:${it.paneId}" })

    private fun top(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().top

    @Test fun aRequestSaysWhoWhereHowLongWhatAndWhy() {
        rule.setContent { List_(listOf(ask("a", undo = Undo.NO))) }
        rule.onNodeWithText("worker-a").assertIsDisplayed()
        rule.onNodeWithText("Desk · waiting 4m").assertIsDisplayed()
        rule.onNodeWithText("Makes the file a.").assertIsDisplayed()
        rule.onNodeWithTag("ask-undo").assertTextEquals("This can't be undone.")
        rule.onNodeWithText("Why it asks: The rules ask first.").assertIsDisplayed()
        rule.onNodeWithText("Folder /work/demo · Computer builder").assertIsDisplayed()
        rule.onNodeWithTag("ask-command").assertDoesNotExist()
        rule.onNodeWithText("Show command").performClick()
        rule.onNodeWithTag("ask-command").assertTextEquals("touch a.txt")
    }

    @Test fun whatStopsAnAgentIsOnTopAndTheLongestWaitFirst() {
        rule.setContent { List_(listOf(ask("new", 1), ask("old", 90)), listOf(question("late", 2), question("early", 3))) }
        val tops = listOf("Which one for early?", "Which one for late?", "Makes the file old.", "Makes the file new.").map(::top)
        assertEquals(tops.sorted(), tops)
    }

    @Test fun anAnsweredRowGoesAndTheNextOneTakesItsPlace() {
        var asks by mutableStateOf(listOf(ask("one", 9, Undo.UNKNOWN), ask("two", 5)))
        rule.setContent { List_(asks) }
        val place = top("Makes the file one.")
        rule.onAllNodesWithTag("ask-deny").onFirst().performClick()
        asks = asks.drop(1)
        rule.waitForIdle()
        assertEquals(place.value, top("Makes the file two.").value, 1f)
        rule.onNodeWithTag("ask-approve").performClick()
        rule.runOnIdle { assertEquals(listOf("deny:one", "approve:two"), events) }
    }

    @Test fun aShortenedCommandCannotBeApprovedUntilAllOfItIsOnScreen() {
        var whole by mutableStateOf<String?>(null)
        rule.setContent { List_(listOf(ask("a", cut = true, command = "echo start"))) { AskView(whole) } }
        rule.onNodeWithTag("ask-deny").assertIsEnabled()
        // Approve reads and opens it, and marks nothing, however often it is tapped.
        rule.onNodeWithTag("ask-approve").performClick()
        rule.onNodeWithTag("ask-approve").performClick()
        rule.runOnIdle { assertEquals(setOf("open:a"), events.toSet()) }
        whole = "echo start; echo end"
        rule.waitForIdle()
        rule.onNodeWithTag("ask-command").assertTextEquals("echo start; echo end")
        events.clear()
        rule.onNodeWithTag("ask-approve").performClick()
        rule.runOnIdle { assertEquals(listOf("approve:a"), events) }
    }

    @Test fun aLongCommandIsOpenedByTheFirstApproveAndMarkedByTheSecond() {
        val long = (1..20).joinToString("\n") { "echo $it" }
        rule.setContent { List_(listOf(ask("a", command = long))) }
        rule.onNodeWithTag("ask-command").assertDoesNotExist()
        rule.onNodeWithTag("ask-approve").performClick()
        rule.runOnIdle { assertEquals(emptyList<String>(), events) }
        val end = rule.onNodeWithTag("ask-command").assertTextEquals(long).getUnclippedBoundsInRoot().bottom
        assertTrue("Approve is at its end", rule.onNodeWithTag("ask-approve").getUnclippedBoundsInRoot().top >= end)
        rule.onNodeWithTag("ask-approve").performClick()
        rule.runOnIdle { assertEquals(listOf("approve:a"), events) }
    }

    @Test fun aCommandWithAHiddenPartSaysSoAndCanOnlyBeDenied() {
        rule.setContent { List_(listOf(ask("a", cut = true, command = "echo start"))) { AskView("echo start; login --token=[masked]", masked = true) } }
        rule.onNodeWithTag("ask-show").performClick()
        rule.onNodeWithTag("ask-command").assertTextEquals("echo start; login --token=[masked]")
        rule.onNodeWithTag("ask-masked").assertTextEquals(com.billmongan.herdrdroid.questions.ASK_MASKED)
        rule.onNodeWithTag("ask-approve").assertDoesNotExist()
        rule.onNodeWithTag("ask-terminal").assertIsEnabled()
        rule.onNodeWithTag("ask-deny").assertIsEnabled()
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

    @Test fun aScreenReaderHearsWhoseRequestEachButtonDecides() {
        rule.setContent { List_(listOf(ask("a"), ask("b"))) }
        rule.onNodeWithContentDescription("Approve for worker-a on Desk").assertIsDisplayed()
        rule.onNodeWithContentDescription("Deny for worker-b on Desk").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h1600dp") fun largeTextOnANarrowPhoneKeepsEveryButtonOnScreen() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                List_(listOf(ask("a", cut = true, undo = Undo.UNKNOWN), ask("b")))
            }
        }
        for (tag in listOf("ask-show", "ask-approve", "ask-deny", "ask-leave")) {
            rule.onNodeWithTag("questions-list").performScrollToNode(hasTestTag("ask-card"))
            val b = rule.onAllNodesWithTag(tag).onFirst().getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 32.dp)
        }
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

    @Test fun marksAreSentTogetherAndARiskyOneIsConfirmedFirst() = screen {
        a.ask("Q-1", undo = "no", age = 600); a.ask("Q-2"); b.ask("Q-3", age = 30)
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        rule.onNodeWithTag("ask-bar").assertDoesNotExist()
        rule.onAllNodesWithTag("ask-approve")[0].performClick()
        rule.onAllNodesWithTag("ask-deny")[1].performClick()
        rule.onAllNodesWithTag("ask-approve")[2].performClick()
        rule.onNodeWithText("Send 3 answers").assertIsDisplayed()
        rule.onAllNodesWithTag("ask-leave")[2].performClick()
        assertEquals("a mark sends nothing", emptyList<List<String>>(), a.decided)
        rule.onNodeWithText("Send 2 answers").performClick()
        rule.onAllNodesWithTag("ask-confirm-row", useUnmergedTree = true).assertCountEquals(2)
        assertEquals(emptyList<List<String>>(), a.decided)
        rule.onNodeWithTag("ask-confirm-cancel").performClick()
        assertEquals(emptyList<List<String>>(), a.decided)
        rule.onNodeWithTag("ask-send").performClick()
        rule.onNodeWithTag("ask-confirm-send").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Q-1" to "approve", "Q-2" to "deny"), a.decided.map { it[0] to it[1] })
        assertEquals(emptyList<List<String>>(), b.decided)
        rule.onAllNodesWithTag("ask-result", useUnmergedTree = true).assertCountEquals(2)
        rule.onNodeWithTag("ask-results-close").performClick()
        rule.onNodeWithTag("ask-bar").assertDoesNotExist()
        // A plain one needs no second look.
        rule.onNodeWithTag("ask-approve").performClick()
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("ask-confirm").assertDoesNotExist()
        assertEquals(listOf("Q-3"), b.decided.map { it[0] })
    }

    @Test @Config(qualifiers = "w320dp-h640dp") fun aServerThatWantsACodeGetsOneFieldForAllOfItsAnswers() = screen {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5
        rule.runOnUiThread { read(); vm.waiting.open().forEach { vm.waiting.batch.mark(it, true) } }
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) { QuestionsScreen(vm) }
        }
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitForIdle()
        assertEquals("the second one is not even tried", 1, a.decided.size)
        rule.onNodeWithTag("ask-send").assertIsNotEnabled()
        rule.onNodeWithTag("code-field").performScrollTo().performTextInput("123456")
        val send = rule.onNodeWithTag("ask-send").assertIsEnabled().getUnclippedBoundsInRoot()
        assertTrue("$send", send.left >= 0.dp && send.right <= 320.dp && send.bottom <= 640.dp)
        rule.onNodeWithTag("ask-send").performClick()
        rule.waitForIdle()
        assertEquals("one code, one line", listOf("123456\n"), a.stdin)
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
        rule.onAllNodesWithTag("ask-result", useUnmergedTree = true).assertCountEquals(2)
    }

    /** The questions page from end to end: two servers, a long command, a list that changes before Send, one code, and the result. */
    @Test fun aListThatChangedBeforeSendStopsAllOfItAndThenGoesWithOneCode() = screen {
        val long = (1..20).joinToString("\n") { "echo $it" }
        a.ask("Q-1", command = long, age = 600); a.ask("Q-2", command = "touch old.txt", age = 500); b.ask("Q-3", age = 30)
        a.decideExit = 5
        rule.runOnUiThread { read() }
        rule.setContent { QuestionsScreen(vm) }
        rule.onAllNodesWithTag("ask-approve")[0].performClick()
        rule.onNodeWithTag("ask-bar").assertDoesNotExist()
        rule.onAllNodesWithTag("ask-approve")[0].performClick()
        rule.onAllNodesWithTag("ask-approve")[1].performClick()
        rule.onAllNodesWithTag("ask-deny")[2].performClick()
        // Between the marks and Send another request takes the second one's place.
        a.ask("Q-2", command = "touch new.txt", age = 500)
        fun send() {
            rule.onNodeWithTag("ask-send").performClick(); rule.waitForIdle()
            if (rule.onAllNodesWithTag("ask-confirm-send").fetchSemanticsNodes().isNotEmpty()) rule.onNodeWithTag("ask-confirm-send").performClick()
            rule.waitForIdle()
        }
        send()
        assertEquals("nothing went to either server", emptyList<List<String>>(), a.decided + b.decided + a.answers)
        assertEquals(listOf(com.billmongan.herdrdroid.questions.ASK_HELD_BACK, com.billmongan.herdrdroid.questions.ASK_CHANGED, com.billmongan.herdrdroid.questions.ASK_HELD_BACK),
            vm.waiting.batch.results.map { it.text })
        rule.onNodeWithTag("ask-results-close").performClick()
        rule.onNodeWithText("Send 2 answers").assertExists()
        rule.onAllNodesWithTag("ask-approve")[1].performClick()
        send()
        rule.onNodeWithTag("code-field").performTextInput("123456")
        send()
        assertEquals(listOf("123456\n"), a.stdin)
        assertEquals("by its id and the digest that was read", listOf("answer", "-", "yes") + listOf("Q-1", "Q-2").map { "$it:" + a.items.getValue(it).getString("digest") }, a.answers.single())
        assertEquals(listOf("Q-3" to "deny"), b.decided.map { it[0] to it[1] })
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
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
        assertEquals("Installed and checked.", vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.text)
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
        val rows = (1..12).map { ask("r$it", 100L - it) }
        var here by mutableStateOf(true)
        rule.setContent {
            if (here) QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> }, onType = { _, _, _ -> }, asks = rows, place = place)
        }
        rule.onNodeWithTag("questions-list").performScrollToNode(androidx.compose.ui.test.hasText("Makes the file r8."))
        rule.waitForIdle()
        here = false
        rule.waitForIdle()
        here = true
        rule.waitForIdle()
        rule.onNodeWithText("Makes the file r8.").assertExists()
        rule.onNodeWithText("Makes the file r1.").assertDoesNotExist()
    }
}
