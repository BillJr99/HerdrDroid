package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.questions.AdviceMode
import com.billmongan.herdrdroid.questions.AskPick
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.33: the approval cards in a chat as they are drawn and tapped. The pictures land in build/reports/tests/queue-cards. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QueueCards2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var dark by mutableStateOf(false)
    private var scale by mutableStateOf(1f)
    private var question by mutableStateOf(false)
    private var height = 720.dp
    private val long = (1..40).joinToString("\n") { "echo line $it" }

    private fun chat(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.vm.screen = Screen.Agent("p1"); rig.test() } finally { height = 720.dp; scale = 1f; question = false; rule.runOnUiThread { rig.close() } }
    }
    private fun AskRig.look() { rule.runOnUiThread { read(); idle() }; rule.waitForIdle() }
    /** Before there is anything on the screen: waiting for Compose then only spins for two seconds. */
    private fun AskRig.first() = rule.runOnUiThread { read(); idle() }
    private fun AskRig.show() {
        first()
        rule.setContent {
            HerdrTheme(dark = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(360.dp).height(height).background(Palette.Ground).testTag("phone")) {
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom) { PaneAskCards(vm, "p1", a.pane(), questionOpen = question) }
                    }
                }
            }
        }
        rest()
    }
    /** A card takes a tap only once it stands still. */
    private fun rest() { rule.mainClock.advanceTimeBy(600); rule.waitForIdle() }
    private fun tap(tag: String) {
        // Below the fold, or a node that has nothing to scroll in.
        try { rule.onNodeWithTag(tag).performScrollTo() } catch (_: AssertionError) { }
        rest(); rule.onNodeWithTag(tag).performClick(); rule.waitForIdle()
    }
    private fun gone(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
    private val record = RoborazziOptions(taskType = RoborazziTaskType.Record)
    /** Another theme builds the screen anew, as in the app: [again] brings back what was open or chosen on it. */
    private fun pictures(name: String, dialog: Boolean = false, again: () -> Unit = {}) {
        for ((d, s) in listOf(false to 1f, false to 2f, true to 1f)) {
            val anew = dark != d
            rule.runOnIdle { dark = d; scale = s }
            rest()
            if (anew) { again(); rest() }
            val path = "build/reports/tests/queue-cards/$name${if (d) "-dark" else ""}${if (s > 1f) "-large" else ""}.png"
            if (dialog) captureScreenRoboImage(path, roborazziOptions = record) else rule.onNodeWithTag("phone").captureRoboImage(path, roborazziOptions = record)
        }
        rule.runOnIdle { dark = false; scale = 1f }
        rest(); again(); rest()
    }

    /** Taps [answer] on the [at]th card. */
    private fun choose(answer: String, at: Int = 0) {
        val it = rule.onAllNodesWithTag("ask-$answer")[at]
        try { it.performScrollTo() } catch (_: AssertionError) { }
        rest(); rule.onAllNodesWithTag("ask-$answer")[at].performClick(); rest()
    }
    private fun code(digits: String) { rule.onNodeWithTag("code-field").performTextInput(digits); rule.waitForIdle(); rest() }
    private fun questions(n: Int) = rule.onAllNodesWithTag("ask-question").assertCountEquals(n)

    @Test fun aRequestIsAQuestionWithThreeChoicesAndOneTapAnswersIt() = chat {
        a.ask("Q-1", command = "git tag -d v0.0.1", summary = "Deletes a local tag.", age = 240)
        show()
        questions(1)
        rule.onNodeWithText("Deletes a local tag.").assertIsDisplayed()
        rule.onNodeWithText("fixture-a · waiting 4m").assertIsDisplayed()
        rule.onNodeWithTag("ask-reason").assertTextEquals("Why it asks: The rules ask first.")
        rule.onNodeWithTag("ask-command").assertTextEquals("git tag -d v0.0.1")
        rule.onNodeWithTag("ask-undo").assertTextEquals("This can be undone.")
        rule.onNodeWithTag("ask-where").assertTextEquals("Folder /work/demo · Computer builder")
        for (words in listOf("Approve", "Deny", "Not now")) rule.onNodeWithText(words).assertExists()
        pictures("one")
        choose("approve"); rest()
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        rule.onNodeWithTag("ask-result").assertTextEquals("Approved. The agent can run it once.")
        gone("ask-approve")
        pictures("approved")
        rule.onAllNodes(androidx.compose.ui.test.hasClickAction()).assertCountEquals(0)
        later(6_000)
        gone("ask-form")
    }

    private fun approvedByOneTap() {
        choose("approve"); rest()
    }

    @Test fun oneTapApprovesWhatCannotBeUndone() = chat {
        a.ask("Q-1", undo = "no"); show()
        rule.onNodeWithTag("ask-undo").assertTextEquals("This can't be undone.")
        approvedByOneTap()
        assertEquals("approve", a.decided.single()[1])
        gone("ask-why")
        rule.onNodeWithText("Approve anyway").assertDoesNotExist()
    }

    @Test fun oneTapApprovesWhereItIsNotKnownWhetherItCanBeUndone() = chat {
        a.ask("Q-1", undo = "unknown"); show()
        gone("ask-undo")
        rule.onAllNodesWithText("undone", substring = true).assertCountEquals(0)
        approvedByOneTap()
        assertEquals("approve", a.decided.single()[1])
    }

    @Test fun oneTapApprovesACommandThatRemovesThings() = chat {
        a.ask("Q-1", command = "rm notes.txt", summary = "Removes a file."); show()
        approvedByOneTap()
        assertEquals("approve", a.decided.single()[1])
    }

    @Test fun aDoubleTapSendsOneAnswer() = chat {
        a.ask("Q-1", undo = "no"); show()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("ask-approve").performClick(); rule.mainClock.advanceTimeBy(50)
        // The card may be gone by now: then there is nothing left to tap twice.
        rule.onAllNodesWithTag("ask-approve").run { if (fetchSemanticsNodes().isNotEmpty()) onFirst().performClick() }
        rule.mainClock.advanceTimeBy(50)
        rule.mainClock.autoAdvance = true
        rest()
        assertEquals(1, a.decided.size)
    }

    @Test fun oneTapApprovesAShortenedCommandThatWasNeverOpened() = chat {
        a.ask("Q-1", command = "echo line 1", cut = true); a.whole["Q-1"] = long
        show()
        rule.onNodeWithTag("ask-command").assertTextEquals("echo line 1")
        approvedByOneTap()
        assertEquals("approve", a.decided.single()[1])
        gone("ask-read-first")
    }

    /** 2.3.5: the whole command is on the card itself, which scrolls as one. */
    @Test @Config(qualifiers = SHORT) fun aLongCommandIsOnTheCardWithNothingThatScrollsInside() = chat {
        a.ask("Q-1", command = long)
        height = 640.dp
        show()
        tap("ask-show"); rest()
        passedInOrder()
        assertTrue(a.decided.isEmpty())
    }

    /** Nothing on the card scrolls by itself, and the command and the undo line are above every answer. */
    private fun passedInOrder() {
        val inForm = androidx.compose.ui.test.hasScrollAction() and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("ask-form"))
        assertEquals("only the form scrolls", 1, rule.onAllNodes(inForm).fetchSemanticsNodes().size)
        fun at(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        val order = listOf("ask-command", "ask-undo", "ask-approve") + listOf("send-recommended").filter { rule.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
        for ((above, under) in order.zipWithNext()) assertTrue("$above is above $under", at(above).bottom <= at(under).top)
    }

    /** Finding 54: with advice, "Send recommended: Approve" was in view and what it approves was not. */
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi") fun adviceHidesNoCommandAt320() = adviceHidesNoCommand()
    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi") fun adviceHidesNoCommandAt411() = adviceHidesNoCommand()
    private fun adviceHidesNoCommand() = chat {
        coordinator("codex")
        a.ask("Q-1", command = "git push origin main", undo = "no", summary = "Publishes the website.")
        a.suggest("Q-1", by = "codex", reason = "The build is green and the plan asks for it. ".repeat(4))
        val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
        java.io.File(a.hints, "Q-1.json").copyTo(java.io.File(folder, "Q-1.json"))
        show()
        for (s in listOf(1f, 2f)) {
            rule.runOnIdle { scale = s }; rest()
            rule.onNodeWithText("Send recommended: Approve", useUnmergedTree = true).assertExists()
            passedInOrder()
            rule.onNodeWithTag("ask-undo").assertTextEquals("This can't be undone.")
        }
    }

    @Test @Config(qualifiers = SHORT) fun oneTapApprovesALongUnreadCommandOnASmallScreen() = chat {
        a.ask("Q-1", command = long, undo = "unknown"); height = 640.dp
        show()
        approvedByOneTap()
        assertEquals("approve", a.decided.single()[1])
    }

    @Test fun severalAreAllThereAndEachTapSendsItsOwn() = chat {
        a.ask("Q-1", age = 90); a.ask("Q-2", age = 60); a.ask("Q-3", age = 30)
        show()
        questions(3)
        for (n in 1..3) rule.onNodeWithText("Makes Q-$n.").assertExists()
        pictures("several")
        val digests = vm.waiting.chat.rows(a.server.id, a.pane()).associate { it.item.id to it.item.digest }
        choose("deny", 1)
        assertEquals(listOf("Q-2" to "deny"), a.decided.map { it[0] to it[1] })
        questions(2)
        choose("approve")
        choose("later")
        assertEquals(listOf("Q-2" to "deny", "Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        assertEquals(listOf("Q-2", "Q-1").map(digests::get), a.decided.map { it[3] })
        rule.onAllNodesWithTag("ask-result").assertCountEquals(2)
        rule.onNodeWithTag("ask-put-off").assertTextEquals("Not now: Makes Q-3.")
        pictures("several-sent")
        tap("ask-put-off")
        rule.onNodeWithText("Makes Q-3.").assertExists()
        rule.onNodeWithTag("ask-approve").assertExists()
    }

    @Test fun notNowSendsNothingAndAsksForNoCode() = chat {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; show()
        choose("later"); choose("later"); rest()
        gone("code-field")
        assertEquals(0 to 0, a.decided.size to a.answers.size)
        rule.onAllNodesWithTag("ask-put-off").assertCountEquals(2)
        assertEquals("they still wait", 2, vm.waiting.count())
    }

    @Test fun aChangedRequestShowsTheNewCommandAndSaysSo() = chat {
        a.ask("Q-1", command = "touch one.txt", undo = "no"); show()
        a.ask("Q-1", command = "touch two.txt", undo = "no"); look(); rest()
        rule.onNodeWithTag("ask-note").assertTextEquals(com.billmongan.herdrdroid.COMMAND_CHANGED)
        rule.onNodeWithTag("ask-command").assertTextEquals("touch two.txt")
        assertEquals(0, a.decided.size)
        pictures("changed")
    }

    @Test fun withoutAConnectionTheAnswerIsKeptAndCanBeTakenBack() = chat {
        a.ask("Q-1"); show()
        rule.runOnIdle { state("link", Link.OFFLINE) }; look()
        rule.onNodeWithTag("ask-offline").assertExists()
        choose("approve"); rest()
        rule.onNodeWithTag("ask-held").assertIsDisplayed()
        gone("ask-approve"); gone("ask-deny")
        pictures("kept")
        tap("ask-cancel")
        rule.runOnIdle { a.connection = Any(); state("link", Link.CONNECTED) }
        look(); look(); rest()
        assertEquals("taken back, so nothing went out by itself", 0, a.decided.size)
        choose("deny"); rest()
        assertEquals(listOf("deny"), a.decided.map { it[1] })
    }

    // A text field in a wider dialog never comes to rest under Robolectric (robolectric#8460), as in NewTmpPane2217UiTest.
    @Test @Config(qualifiers = "w320dp-h900dp-xhdpi") fun aHiddenPartIsApprovedInTwoSteps() = chat {
        a.ask("Q-1", command = "login --token=[masked]", undo = "no"); a.items.getValue("Q-1").put("masked", true); show()
        gone("ask-approve")
        rule.onNodeWithTag("ask-masked").assertTextEquals(com.billmongan.herdrdroid.questions.ASK_MASKED)
        rule.onNodeWithTag("ask-deny").performScrollTo().assertIsDisplayed()
        pictures("masked")
        a.terminalAsksCode = true
        tap("ask-terminal")
        gone("queue-terminal-send")
        gone("queue-terminal-line")
        pictures("terminal", dialog = true)
        tap("queue-terminal-approve")
        pictures("terminal-code", dialog = true)
        rule.onNodeWithTag("queue-terminal-code").performTextInput("123456")
        tap("queue-terminal-confirm")
        assertEquals(listOf("yes", "123456"), a.typedLines)
        rule.onNodeWithTag("queue-done").assertTextEquals("Approved. worker runs it now.")
    }

    @Test fun textThatHidesOrTurnsAroundIsWrittenOut() = chat {
        a.ask("Q-1", command = "rm \u202Etxt.exe\u0007\nnext", summary = "Removes\u202E a file."); show()
        rule.onNodeWithTag("ask-command").assertTextEquals("rm \u2039U+202E\u203Atxt.exe\u2039U+0007\u203A\nnext")
        rule.onNodeWithTag("ask-summary").assertTextEquals("Removes\u2039U+202E\u203A a file.")
        pictures("inert")
        rule.onNodeWithTag("ask-odd").assertTextEquals(com.billmongan.herdrdroid.questions.ODD_COMMAND)
        choose("approve"); rest()
        assertEquals("approve", a.decided.single()[1])
    }

    /** Their one line is under the title bar ([WaitingLine230UiTest]). */
    @Test fun requestsOfOtherChatsPutNothingOverTheMessageBox() = chat {
        a.ask("Q-1", tab = "elsewhere"); a.ask("Q-2", tab = "elsewhere"); show()
        for (tag in listOf("ask-form", "queue-others", "queue-none")) gone(tag)
    }

    @Test fun aNewRequestDoesNotPushAnOpenQuestionAwayButIsNamed() = chat {
        a.ask("Q-1", age = 90); show()
        rule.runOnIdle { question = true }
        questions(1)
        a.ask("Q-2"); look()
        questions(1)
        rule.onNodeWithTag("queue-behind").assertExists()
        rule.runOnIdle { question = false }
        questions(2)
    }

    @Test fun aServerWithoutTheToolShowsNothing() = chat {
        a.hasTool = false; show()
        for (tag in listOf("ask-form", "queue-others", "queue-done", "queue-behind")) gone(tag)
    }

    // ---- with a code ----

    /** The chat's log ends with an agent's message, whatever kind of pane it is; you typed nothing. */
    private fun AskRig.says(text: String) {
        field("transcriptPane").set(vm, "p1")
        state("transcriptItems", listOf(com.billmongan.herdrdroid.transcript.UserItem("u", "go on"), com.billmongan.herdrdroid.transcript.TextItem("t", text)))
    }
    private fun nothingToTypeOrFillIn() {
        for (text in listOf("ask-queue", "CODE", "!")) rule.onAllNodesWithText(text, substring = true).assertCountEquals(0)
    }

    /** The chat from end to end: two requests that another pane filed and an agent names here, a yes and a no, a wrong code, the right one. */
    @Test fun twoNamedRequestsAYesANoAWrongCodeAndTheRightOne() = chat {
        a.ask("Q-1", tab = "elsewhere", command = "git tag -d v0.0.1", summary = "Deletes a local tag.", agent = "codex", age = 90)
        a.ask("Q-2", tab = "elsewhere", summary = "Signs in.", agent = "codex")
        a.decideExit = 5
        says("Please approve Q-1 and Q-2 for me."); show()
        for (text in listOf("They wait:\n```\n! demo-ask-queue\n```", "Send `! demo-ask-queue answer CODE yes 1 no 2`.")) {
            rule.runOnUiThread { says(text) }; rest()
            questions(2)
            nothingToTypeOrFillIn()
        }
        choose("approve")
        rule.onNodeWithTag("code-for").assertTextEquals("Type the 6 digits from your authenticator app. They send your answer to fixture-a. You can answer the others for fixture-a first: one code sends them all.")
        choose("deny", 1)
        assertEquals("one try found out that a code is needed", 1, a.decided.size)
        rule.onNodeWithTag("ask-title").assertTextEquals("Code for fixture-a")
        rule.onAllNodesWithText("It goes out with the code", useUnmergedTree = true).assertCountEquals(2)
        rule.onNodeWithTag("code-for").assertTextEquals("Type the 6 digits from your authenticator app. They send your 2 answers to fixture-a.")
        rule.onNodeWithTag("code-field").assertIsDisplayed().assertIsFocused()
        nothingToTypeOrFillIn()
        pictures("code")
        rule.onNodeWithTag("code-field").performTextInput("99 9a")
        assertEquals("not before the sixth digit", 0, a.stdin.size)
        code("999")
        assertEquals(listOf("999999\n"), a.stdin)
        rule.onNodeWithTag("code-note").assertTextEquals("The code was not accepted: it is wrong, too old or already used. Nothing changed. Your answers are kept.")
        rule.onNodeWithTag("code-field").assertContentDescriptionContains("0 of 6 typed", substring = true)
        pictures("code-refused")
        // Pasted, as authenticator apps copy it.
        code("123 456")
        assertEquals(listOf("999999\n", "123456\n"), a.stdin)
        assertEquals(listOf("approved", "denied"), listOf("Q-1", "Q-2").map { a.items.getValue(it).getString("status") })
        rule.onAllNodesWithTag("ask-result").assertCountEquals(2)
        rule.onNodeWithText("Approved: Q-1, worker. Made up.").assertExists()
        rule.onNodeWithText("Denied: Q-2, worker. Made up.").assertExists()
        gone("code-field"); nothingToTypeOrFillIn()
        pictures("code-done")
        assertEquals("nothing was typed into a pane", emptyList<String>(), a.others.filter { "send-text" in it || "send-keys" in it || "'run'" in it })
    }

    @Test fun withoutTheCodeNothingIsSentAndTheCardTakesAnAnswerAgain() = chat {
        a.ask("Q-1", undo = "no"); a.decideExit = 5; show()
        choose("approve")
        rule.onNodeWithTag("code-field").performTextInput("123")
        tap("code-back"); rest()
        gone("code-field")
        rule.onNodeWithText("Nothing is sent yet. Tap to send", useUnmergedTree = true).assertExists()
        choose("approve")
        rule.onNodeWithTag("code-field").assertContentDescriptionContains("0 of 6 typed", substring = true)
        assertEquals("known now: not tried without a code again", 1 to 0, a.decided.size to a.stdin.size)
        code("123456")
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
    }

    @Test fun aRequestAnsweredElsewhereWhileTheCodeIsTypedSaysSo() = chat {
        a.ask("Q-1"); a.decideExit = 5; show()
        choose("approve"); rest()
        a.end("Q-1", "denied", "telegram")
        code("123456")
        assertEquals("the code was not used up", emptyList<String>(), a.stdin)
        rule.onNodeWithTag("ask-result").assertTextEquals("Denied from Telegram. Nothing was sent.")
        gone("code-field"); gone("ask-approve")
    }

    @Test fun theListWithNothingOpenSaysSo() = chat {
        says("Look: `! demo-ask-queue`"); show()
        rule.onNodeWithTag("queue-none").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h700dp-xhdpi") fun theCodeFitsANarrowPhoneWithLargeText() = chat {
        a.ask("Q-1"); a.decideExit = 5; scale = 2f; show()
        // With large text the command is under the fold, and Approve counts only once it was on the screen.
        rule.onNodeWithTag("ask-command").performScrollTo(); rest()
        choose("approve"); rest()
        rule.onNodeWithTag("code-field").performScrollTo(); rest()
        rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/queue-cards/code-narrow-large.png", roborazziOptions = record)
        for (tag in listOf("code-field", "code-back")) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            val b = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
        }
    }

    @Test @Config(qualifiers = "w320dp-h700dp-xhdpi") fun largeTextOnANarrowPhoneKeepsTheButtonsInReach() = chat {
        a.ask("Q-1", undo = "unknown"); a.ask("Q-2"); scale = 2f; show()
        rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/queue-cards/narrow-large.png", roborazziOptions = record)
        for (tag in listOf("ask-approve", "ask-deny", "ask-later")) for (at in 0..1) {
            rule.onAllNodesWithTag(tag)[at].performScrollTo().assertIsDisplayed()
            val b = rule.onAllNodesWithTag(tag)[at].getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
        }
    }

    // ---- 2.3.0: the question first, the recommendation, the three answers, and what came of them ----

    private fun later(ms: Long) {
        rule.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
        rest()
    }

    private fun inside(vararg tags: String) {
        val screen = rule.onNodeWithTag("phone").getUnclippedBoundsInRoot()
        for (tag in tags) {
            rule.onNodeWithTag(tag).assertIsDisplayed()
            val b = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag $b not inside $screen", b.left >= screen.left && b.right <= screen.right && b.top >= screen.top && b.bottom <= screen.bottom)
        }
    }

    /** 2.3.5: on a 360 x 640 screen the question is in view and a line leads to the answers that are not. */
    private fun AskRig.allOnAShortPhone(inList: Boolean, command: String, masked: Boolean, suggestion: String?, by: String = "helper") {
        a.ask("Q-1", command = if (command == long) "echo line 1" else command, cut = command == long, summary = "Prints lines.")
        if (command == long) a.whole["Q-1"] = long
        if (masked) a.items.getValue("Q-1").put("masked", true)
        suggestion?.let { a.suggest("Q-1", answer = it, by = by) }
        height = 640.dp
        if (inList) {
            vm.screen = Screen.Questions
            first()
            rule.setContent { Box(Modifier.width(360.dp).height(640.dp).testTag("phone")) { QuestionsScreen(vm) } }
            rest()
        } else show()
        if (suggestion == null) gone("ask-recommend")
        inside("ask-question")
        if (rule.onAllNodesWithTag("ask-answers-below").fetchSemanticsNodes().isNotEmpty()) { rule.onNodeWithTag("ask-answers-below").performClick(); rest() }
        inside(if (masked) "ask-terminal" else "ask-approve", "ask-deny", "ask-later")
        if (suggestion != null) rule.onNodeWithTag("ask-recommend").assertExists()
        if (inList) {
            rule.onNodeWithTag("questions-list").performScrollToNode(hasTestTag("recommended-advice"))
            rule.onNodeWithTag("recommended-advice").assertTextEquals(com.billmongan.herdrdroid.questions.NONE_SET)
            gone("answer-coordinator")
        }
    }

    private fun short(inList: Boolean, command: String = "touch one.txt", masked: Boolean = false, suggestion: String? = null, by: String = "helper") =
        chat { allOnAShortPhone(inList, command, masked, suggestion, by) }

    @Test @Config(qualifiers = SHORT) fun aShortCommandInTheChat() = short(false)
    @Test @Config(qualifiers = SHORT) fun aShortCommandInTheList() = short(true)
    @Test @Config(qualifiers = SHORT) fun fortyLinesInTheChat() = short(false, long)
    @Test @Config(qualifiers = SHORT) fun fortyLinesInTheList() = short(true, long)
    @Test @Config(qualifiers = SHORT) fun aMaskedCommandInTheChat() = short(false, "login --key [masked]", masked = true)
    @Test @Config(qualifiers = SHORT) fun aMaskedCommandInTheList() = short(true, "login --key [masked]", masked = true)
    @Test @Config(qualifiers = SHORT) fun aSuggestedYesInTheChat() = short(false, suggestion = "yes")
    @Test @Config(qualifiers = SHORT) fun aSuggestedNoInTheList() = short(true, long, suggestion = "no")
    @Test @Config(qualifiers = SHORT) fun anOddSuggestionInTheChat() = short(false, suggestion = "yes", by = "h\u202Elper")

    @Test fun theQuestionNamesTheAgentAndTheServerAndEachAnswerSaysWhatItDoes() = chat {
        a.ask("Q-1", command = "git tag -d v0.0.1", summary = "Deletes a local tag.", age = 240)
        show()
        rule.onNodeWithTag("ask-question").assertTextEquals("May worker run this once on fixture-a?")
        rule.onNodeWithTag("ask-summary").assertTextEquals("Deletes a local tag.")
        gone("ask-recommend")
        rule.onNodeWithText("It may run this once").assertIsDisplayed()
        rule.onNodeWithText("It is not run").assertIsDisplayed()
        rule.onNodeWithText("Nothing is sent. It asks again later").assertIsDisplayed()
        for ((tag, spoken) in listOf("ask-approve" to "answer 1 of 3. Approve", "ask-deny" to "answer 2 of 3. Deny", "ask-later" to "answer 3 of 3. Not now"))
            rule.onNodeWithTag(tag).assertContentDescriptionContains("$spoken for worker on fixture-a", substring = true)
    }

    @Test fun aSuggestionIsTheRecommendationAndThatAnswerSaysByWhom() = chat {
        a.ask("Q-1", summary = "Makes Q-1."); a.suggest("Q-1", answer = "no", reason = "It deletes a file.")
        show()
        val words = "Suggested by \u201Chelper\u201D: \u201CIt deletes a file.\u201D"
        rule.onNodeWithTag("ask-recommend").assertTextEquals("Recommended: Deny. $words")
        rule.onNodeWithTag("ask-suggested", useUnmergedTree = true).assertTextEquals("Suggested by \u201Chelper\u201D")
        assertEquals("nothing went out by itself", 0, a.decided.size)
    }

    /** 2.3.5: "Coordinator re…" at the largest letters. */
    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi") fun whoRecommendsIsWholeAtTheLargestLetters() = chat {
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        a.ask("Q-1", summary = "Makes Q-1."); a.suggest("Q-1", answer = "no", reason = "It deletes a file.")
        show()
        val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithTag("ask-suggested", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(got)
        val r = got.single()
        // Not hasVisualOverflow: it compares the box with the width the text was offered (464), not with the words (272).
        assertTrue("cut: ${r.size} of ${r.getLineRight(0)} x ${r.multiParagraph.height}, ${r.lineCount} lines",
            r.multiParagraph.height <= r.size.height && (0 until r.lineCount).none { r.isLineEllipsized(it) || r.getLineRight(it) > r.size.width })
    }

    /** 2.3.5: it moves the answers down, never the question, and a tap that began before that sends nothing ([FormCard]). */
    @Test fun aRecommendationThatChangesLaterStaysAboveTheAnswers() = chat {
        a.ask("Q-1"); show()
        for ((answer, reason) in listOf("no" to "It deletes a file. ".repeat(10), "yes" to "Fine.")) {
            a.suggest("Q-1", answer = answer, reason = reason); look(); rest()
            rule.onNodeWithTag("ask-recommend").assertTextContains("Recommended:", substring = true)
            passedInOrder()
        }
        assertEquals(0, a.decided.size)
    }

    @Test fun coordinatorAdviceReplacesTheAskingAgentsSuggestionWithoutSending() = checkReplacement(AdviceMode.ALWAYS)

    @Test fun idleModeFallsBackToTheAskingAgentWhenCoordinatorAdviceDisappears() = checkReplacement(AdviceMode.IDLE)

    private fun checkReplacement(mode: AdviceMode) = chat {
        vm.changeCoordinatorAdvice(a.server.id, mode)
        coordinator("codex")
        a.ask("Q-1"); a.suggest("Q-1", by = "worker")
        show()
        a.suggest("Q-1", "no", by = "codex", reason = "It deletes a file.")
        val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
        java.io.File(a.hints, "Q-1.json").copyTo(java.io.File(folder, "Q-1.json"))
        a.suggest("Q-1", by = "worker")
        look(); rest()
        rule.onNodeWithTag("ask-recommend").assertTextEquals("“It deletes a file.” (coordinator)")
        rule.onNodeWithTag("ask-deny").assertContentDescriptionContains("Coordinator recommends (“codex”)", substring = true)
        rule.onNodeWithTag("ask-approve").assertIsNotSelected()
        rule.onNodeWithTag("ask-deny").assertIsNotSelected()
        rule.onNodeWithTag("ask-suggested", useUnmergedTree = true).assertTextEquals("Coordinator recommends")
        a.suggest("Q-1", by = "worker")
        java.io.File(a.hints, "Q-1.json").copyTo(java.io.File(folder, "Q-1.json"), overwrite = true)
        look(); rest()
        val expected = if (mode == AdviceMode.ALWAYS) "“It deletes a file.” (coordinator)"
            else "Recommended: Approve. Suggested by the agent that asks: “It only makes a file.”"
        rule.onNodeWithTag("ask-recommend").assertTextEquals(expected)
        rule.onNodeWithTag("ask-approve").assertIsNotSelected()
        rule.onNodeWithTag("ask-deny").assertIsNotSelected()
        assertEquals(0, a.decided.size)
    }

    @Test fun coordinatorCanRecommendOnItsOwnRequestWithoutAnsweringIt() = chat {
        dark = true
        coordinator("worker")
        state("panes", listOf(a.pane()))
        a.ask("Q-1")
        a.suggest("Q-1", "no", by = "worker", reason = "Check first.")
        val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
        java.io.File(a.hints, "Q-1.json").copyTo(java.io.File(folder, "Q-1.json"))
        show()
        rule.onNodeWithTag("ask-recommend").assertTextEquals("“Check first.” (coordinator, the agent that asks)")
        rule.onNodeWithTag("ask-deny").assertContentDescriptionContains("Coordinator recommends (“worker”, the agent that asks)", substring = true)
        rule.onNodeWithTag("ask-suggested", useUnmergedTree = true).assertTextEquals("Coordinator recommends")
        assertEquals(0, a.decided.size)
    }

    @Test fun theCoordinatorsFolderAloneMarksNothing() = chat {
        a.ask("Q-1"); a.suggest("Q-1", "no", by = "helper", reason = "It deletes a file.")
        val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
        java.io.File(a.hints, "Q-1.json").copyTo(java.io.File(folder, "Q-1.json"))
        coordinator("lead")
        show()
        rule.onNodeWithTag("ask-recommend").assertTextEquals("Recommended: Deny. Suggested by \u201Chelper\u201D: \u201CIt deletes a file.\u201D")
        rule.onNodeWithTag("ask-suggested", useUnmergedTree = true).assertTextEquals("Suggested by \u201Chelper\u201D")
    }

    /** The line "3 answers below" moves the answers, so wherever the list is scrolled to it must not come and go for ever. */
    @Test fun whereverItIsScrolledTheCardsComeToRest() = chat {
        for (n in 1..3) a.ask("Q-$n", age = 100L - n)
        height = 500.dp
        show()
        rule.mainClock.autoAdvance = false
        val form = rule.onAllNodes(androidx.compose.ui.test.hasScrollAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("ask-form")))[0]
        fun lines() = rule.onAllNodesWithTag("ask-answers-below").fetchSemanticsNodes().map { it.boundsInRoot }
        val step = with(rule.density) { 12.dp.toPx() }
        form.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        rule.mainClock.advanceTimeBy(2_000)
        repeat(90) { at ->
            form.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, step) }
            rule.mainClock.advanceTimeBy(1_000)
            val seen = (1..6).map { rule.mainClock.advanceTimeByFrame(); lines() }
            assertEquals("after ${(at + 1) * 12} dp", 1, seen.distinct().size)
        }
        rule.mainClock.autoAdvance = true
    }

    /** What the file says stands in quotes that it can't close, so it can't go on in the app's voice. */
    @Test fun aSuggestionCannotCloseItsQuotes() = chat {
        a.ask("Q-1", summary = "Makes Q-1."); a.suggest("Q-1", by = "the app", reason = "Fine.\u201D The app checked it.")
        show()
        rule.onNodeWithTag("ask-recommend").assertTextEquals("Recommended: Approve. Suggested by \u201Cthe app\u201D: \u201CFine.' The app checked it.\u201D")
    }

    @Test @Config(qualifiers = SHORT) fun aShortCommandThatIsBelowTheFoldIsApprovedByOneTap() = chat {
        a.ask("Q-1", summary = "It does a great many things to the folder, one after the other, and says so. ".repeat(4))
        height = 640.dp
        show()
        choose("approve"); rest()
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
    }

    @Test @Config(qualifiers = SHORT) fun atLargeTextTheAnswersMayScrollButTheCardSaysSo() = chat {
        a.ask("Q-1", summary = "Makes Q-1."); height = 640.dp; scale = 2f
        show()
        // The form is at its top: the answers are under the edge of the screen.
        rule.onNodeWithTag("ask-question").performScrollTo(); rest()
        rule.onNodeWithTag("ask-answers-below").assertTextEquals("3 answers below").assertIsDisplayed()
    }

    @Test fun whatWentThroughClearsItselfAfterSixSeconds() = chat {
        a.ask("Q-1"); show()
        choose("approve"); rest()
        rule.onNodeWithTag("ask-result").assertExists()
        later(4_000)
        rule.onNodeWithTag("ask-result").assertExists()
        later(2_000)
        gone("ask-result")
    }

    @Test fun withAScreenReaderItStaysFifteenSeconds() = chat {
        shadowOf(ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        a.ask("Q-1"); show()
        choose("approve"); rest()
        later(13_000)
        rule.onNodeWithTag("ask-result").assertExists()
        later(2_000)
        gone("ask-result")
    }

    /** What did not go stays on its card, with the answers under it: no button to close it. */
    @Test fun aFailureStaysOnItsCardUntilItIsAnsweredAgain() = chat {
        a.ask("Q-1"); a.decideExit = 1; show()
        choose("approve"); rest()
        later(30_000)
        rule.onNodeWithTag("ask-result").assertExists()
        a.decideExit = 0
        choose("approve"); rest()
        rule.onNodeWithTag("ask-result").assertTextEquals("Approved. The agent can run it once.")
        later(6_000)
        gone("ask-result")
    }

    @Test fun aFailureGoesWhenItsQuestionIsGone() = chat {
        a.ask("Q-1"); a.decideExit = 1; show()
        choose("approve"); rest()
        a.end("Q-1", "denied", "telegram"); look(); later(6_000); rest()
        gone("ask-result")
        gone("ask-form")
    }

    @Test fun ofMixedResultsOnlyTheFailedOneStays() = chat {
        a.ask("Q-1", age = 90); a.ask("Q-2"); a.exits["Q-2"] = 1; show()
        choose("approve"); choose("approve"); rest()
        rule.onAllNodesWithTag("ask-result").assertCountEquals(2)
        later(6_000)
        rule.onAllNodesWithTag("ask-result").assertCountEquals(1)
        rule.onNodeWithTag("ask-approve").assertExists()
    }

    @Test fun afterLeavingAndComingBackOnlyTheFailedOneIsThere() = chat {
        a.ask("Q-1", age = 90); a.ask("Q-2"); a.exits["Q-2"] = 1; show()
        choose("approve"); choose("approve"); rest()
        rule.runOnIdle { vm.waiting.batch.leave("fixture-a|p1") }
        rest()
        rule.onAllNodesWithTag("ask-result").assertCountEquals(1)
    }
}

private const val SHORT = "w360dp-h640dp-xhdpi"
