package com.billmongan.herdrdroid.ui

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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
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
    private val long = (1..40).joinToString("\n") { "echo line $it" }

    private fun chat(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.vm.screen = Screen.Agent("p1"); rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }
    private fun AskRig.look() { rule.runOnUiThread { read(); idle() }; rule.waitForIdle() }
    private fun AskRig.show() {
        look()
        rule.setContent {
            HerdrTheme(dark = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(360.dp).height(720.dp).background(Palette.Ground).testTag("phone")) {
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
    private fun gone(tag: String) = rule.onNodeWithTag(tag).assertDoesNotExist()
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

    @Test fun aCardSaysWhoWhatWhyWhereAndShowsTheCommand() = chat {
        a.ask("Q-1", command = "git tag -d v0.0.1", summary = "Deletes a local tag.", age = 240)
        show()
        rule.onNodeWithTag("queue-title").assertTextEquals("Claude asks for your approval")
        rule.onNodeWithTag("queue-summary").assertTextEquals("Deletes a local tag.")
        rule.onNodeWithTag("queue-reason").assertTextEquals("Why it asks: The rules ask first.")
        rule.onNodeWithTag("queue-command").assertTextEquals("git tag -d v0.0.1")
        rule.onNodeWithTag("queue-undo").assertTextEquals("This can be undone.")
        rule.onNodeWithTag("queue-where").assertTextEquals("Folder /work/demo · waiting 4m")
        pictures("one")
        tap("queue-approve")
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        rule.onNodeWithTag("queue-done").assertTextEquals("Approved. Claude runs it now.")
        gone("queue-card")
        pictures("approved")
    }

    @Test fun denyNeedsOneTap() = chat {
        a.ask("Q-1", undo = "no"); show()
        tap("queue-deny")
        assertEquals("deny", a.decided.single()[1])
        rule.onNodeWithTag("queue-done").assertTextEquals("Denied.")
    }

    @Test fun whatCannotBeUndoneIsAskedOnceMore() = chat {
        a.ask("Q-1", undo = "no"); show()
        tap("queue-approve")
        assertEquals(0, a.decided.size)
        rule.onNodeWithTag("queue-why").assertTextEquals("It can't be undone. Claude may run it once. Nothing is sent until you confirm.")
        pictures("second-look", dialog = true) { tap("queue-approve") }
        tap("queue-dialog-close")
        assertEquals(0, a.decided.size)
        tap("queue-approve"); tap("queue-dialog-approve")
        assertEquals("approve", a.decided.single()[1])
        gone("queue-dialog")
    }

    @Test fun aLongCommandSaysThereIsMoreAndOpensInFull() = chat {
        a.ask("Q-1", command = "echo line 1", cut = true); a.whole["Q-1"] = long
        show()
        rule.onNodeWithTag("queue-command").assertTextEquals(long)
        rule.onNodeWithTag("queue-more").assertIsDisplayed()
        pictures("long")
        tap("queue-approve")
        assertEquals("not read to its end, so it opens first", 0, a.decided.size)
        rule.onNodeWithTag("queue-dialog-command").assertTextEquals(long)
        tap("queue-dialog-close")
        tap("queue-all")
        rule.onNodeWithTag("queue-dialog-approve").assertTextEquals("Approve")
        pictures("whole", dialog = true) { tap("queue-all") }
        // A long command needs its second look here as well.
        tap("queue-dialog-approve")
        assertEquals(0, a.decided.size)
        rule.onNodeWithTag("queue-dialog-approve").assertTextEquals("Yes, approve")
        tap("queue-dialog-approve")
        assertEquals("approve", a.decided.single()[1])
    }

    @Test fun allAtOnceIsOfferedOnlyAfterEveryCommandWasOnTheScreen() = chat {
        a.ask("Q-1", age = 90); a.ask("Q-2", command = long, age = 60); a.ask("Q-3", undo = "no", age = 30)
        show()
        rule.onNodeWithTag("queue-all-hint").assertIsDisplayed()
        gone("queue-approve-all"); gone("queue-deny-all")
        pictures("several")
        // The cards, and then the long command, are scrolled through.
        repeat(16) { rule.onAllNodesWithTag("queue-command-box")[1].performScrollTo().performTouchInput { swipeUp(durationMillis = 600) }; rest() }
        rule.runOnIdle { assertEquals(listOf(true, true), vm.waiting.chat.rows(a.server.id, a.pane()).take(2).map(vm.waiting.chat::seen)) }
        rule.onAllNodesWithTag("queue-deny")[2].performScrollTo(); rest()
        rule.onAllNodesWithTag("queue-command")[2].performScrollTo(); rest()
        pictures("several-read")
        tap("queue-approve-all")
        assertEquals("one of them can't be undone", 0, a.decided.size)
        pictures("several-confirm", dialog = true) { tap("queue-approve-all") }
        val digests = vm.waiting.chat.rows(a.server.id, a.pane()).map { listOf(it.item.id, it.item.digest) }
        tap("queue-all-confirm")
        assertEquals(digests, a.decided.map { listOf(it[0], it[3]) })
        rule.onAllNodesWithTag("queue-done").assertCountEquals(3)
    }

    @Test fun denyAllDeniesEach() = chat {
        a.ask("Q-1"); a.ask("Q-2"); show()
        rule.onAllNodesWithTag("queue-command")[1].performScrollTo(); rest()
        tap("queue-deny-all")
        assertEquals(listOf("deny", "deny"), a.decided.map { it[1] })
    }

    @Test fun aChangedRequestShowsTheNewCommandAndSaysSo() = chat {
        a.ask("Q-1", command = "touch one.txt", undo = "no"); show()
        tap("queue-approve")
        a.ask("Q-1", command = "touch two.txt", undo = "no"); look()
        rule.onNodeWithTag("queue-dialog-command").assertTextEquals("touch two.txt")
        rule.onNodeWithTag("queue-dialog-approve").assertTextEquals("Approve")
        tap("queue-dialog-close")
        rule.onNodeWithTag("queue-note").assertTextEquals(com.billmongan.herdrdroid.questions.ASK_CHANGED)
        rule.onNodeWithTag("queue-command").assertTextEquals("touch two.txt")
        assertEquals(0, a.decided.size)
        pictures("changed")
    }

    @Test fun withoutAConnectionTheTapIsKeptAndCanBeTakenBack() = chat {
        a.ask("Q-1"); show()
        rule.runOnIdle { state("link", Link.OFFLINE) }; look()
        rule.onNodeWithTag("queue-offline").assertIsDisplayed()
        tap("queue-approve")
        rule.onNodeWithTag("queue-held").assertIsDisplayed()
        gone("queue-approve"); gone("queue-deny")
        pictures("kept")
        tap("queue-cancel")
        tap("queue-deny")
        rule.runOnIdle { a.connection = Any(); state("link", Link.CONNECTED) }
        look(); look()
        assertEquals(listOf("deny"), a.decided.map { it[1] })
    }

    // A text field in a wider dialog never comes to rest under Robolectric (robolectric#8460), as in NewTmpPane2217UiTest.
    @Test @Config(qualifiers = "w320dp-h900dp-xhdpi") fun aHiddenPartIsApprovedInATerminalByTyping() = chat {
        a.ask("Q-1", command = "login --token=[masked]", undo = "no"); a.items.getValue("Q-1").put("masked", true); show()
        gone("queue-approve")
        rule.onNodeWithTag("queue-deny").performScrollTo().assertIsDisplayed()
        pictures("masked")
        tap("queue-terminal")
        rule.onNodeWithTag("queue-terminal-send").assertIsNotEnabled()
        pictures("terminal", dialog = true)
        rule.onNodeWithTag("queue-terminal-line").performTextInput("yes")
        tap("queue-terminal-send")
        assertEquals(listOf("yes"), a.typedLines)
        rule.onNodeWithTag("queue-done").assertTextEquals("Approved. Claude runs it now.")
    }

    @Test fun textThatHidesOrTurnsAroundIsWrittenOut() = chat {
        a.ask("Q-1", command = "rm \u202Etxt.exe\u0007\nnext", summary = "Removes\u202E a file."); show()
        rule.onNodeWithTag("queue-command").assertTextEquals("rm \u2039U+202E\u203Atxt.exe\u2039U+0007\u203A\nnext")
        rule.onNodeWithTag("queue-summary").assertTextEquals("Removes\u2039U+202E\u203A a file.")
        pictures("inert")
        tap("queue-approve")
        assertEquals("and it needs a second look", 0, a.decided.size)
        rule.onNodeWithTag("queue-dialog").assertExists()
    }

    @Test fun requestsOfOtherChatsAreOneLineThatOpensTheList() = chat {
        a.ask("Q-1", tab = "elsewhere"); a.ask("Q-2", tab = "elsewhere"); show()
        gone("queue-card")
        rule.onNodeWithText("2 more requests wait in other chats").assertIsDisplayed()
        pictures("others")
        tap("queue-others")
        assertEquals(Screen.Questions, vm.screen)
        assertEquals("1 more request waits in another chat", othersText(1))
    }

    @Test fun aNewRequestDoesNotPushAnOpenQuestionAwayButIsNamed() = chat {
        a.ask("Q-1"); show()
        rule.runOnIdle { question = true }
        rule.onNodeWithTag("queue-card").assertExists()
        a.ask("Q-2"); look()
        rule.onAllNodesWithTag("queue-card").assertCountEquals(1)
        rule.onNodeWithTag("queue-behind").assertIsDisplayed()
        rule.runOnIdle { question = false }
        rule.onAllNodesWithTag("queue-card").assertCountEquals(2)
    }

    @Test fun aServerWithoutTheToolShowsNothing() = chat {
        a.hasTool = false; show()
        for (tag in listOf("queue-card", "queue-others", "queue-done", "queue-behind")) gone(tag)
    }

    // ---- with a code ----

    private fun AskRig.locked() {
        a.decideExit = 5
        rule.runOnUiThread { vm.waiting.chat.tap(row("Q-1"), false); idle() }
        look(); rest()
    }

    @Test fun oneCodeAnswersEveryRequest() = chat {
        a.ask("Q-1", command = "git tag -d v0.0.1", summary = "Deletes a local tag."); a.ask("Q-2", summary = "Signs in."); a.items.getValue("Q-2").put("masked", true)
        a.ask("Q-3", tab = "elsewhere"); show(); locked()
        gone("queue-card"); gone("queue-approve-all")
        rule.onNodeWithTag("queue-others").assertIsDisplayed()
        pictures("code")
        gone("code-yes-Q-2")
        rule.onNodeWithTag("code-masked-Q-2").assertExists()
        assertEquals("the tap that asked for the code", false, vm.waiting.chosen(row("Q-1")))
        val choose = { tap("code-yes-Q-1"); tap("code-no-Q-2") }
        choose()
        rule.onNodeWithTag("code-send").assertIsNotEnabled()
        rule.onNodeWithTag("code-field").performTextInput("99 99a9")
        rule.onNodeWithTag("code-send").assertIsNotEnabled()
        rule.onNodeWithTag("code-field").performTextInput("9")
        pictures("code-ready") { choose(); rule.onNodeWithTag("code-field").performTextInput("999999") }
        tap("code-send")
        if (rule.onAllNodesWithTag("queue-all-confirm").fetchSemanticsNodes().isNotEmpty()) tap("queue-all-confirm")
        look(); rest()
        assertEquals(listOf("999999\n"), a.stdin)
        rule.onNodeWithTag("code-note").assertIsDisplayed()
        rule.onNodeWithText("999999", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("code-send").assertIsNotEnabled()
        pictures("code-refused", again = choose)
        rule.onNodeWithTag("code-field").performTextInput("123456")
        tap("code-send")
        if (rule.onAllNodesWithTag("queue-all-confirm").fetchSemanticsNodes().isNotEmpty()) tap("queue-all-confirm")
        look(); rest()
        assertEquals(listOf("approved", "denied"), listOf("Q-1", "Q-2").map { a.items.getValue(it).getString("status") })
        gone("code-card")
        rule.onAllNodesWithTag("queue-done").assertCountEquals(2)
        pictures("code-done")
    }

    @Test fun whatCannotBeUndoneIsAskedOnceMoreBeforeTheCodeGoes() = chat {
        a.ask("Q-1", undo = "no"); show(); locked()
        val send = {
            tap("code-yes-Q-1")
            rule.onNodeWithTag("code-field").performTextInput("123456")
            // The keyboard's Done is the same as Send.
            rule.onNodeWithTag("code-field").performImeAction(); rule.waitForIdle()
        }
        send()
        assertEquals(0, a.stdin.size)
        pictures("code-confirm", dialog = true, again = send)
        tap("queue-all-confirm"); look()
        assertEquals(listOf("123456\n"), a.stdin)
    }

    /** The chat's log ends with an agent's message, whatever kind of pane it is; you typed nothing. */
    private fun AskRig.says(text: String) {
        field("transcriptPane").set(vm, "p1")
        state("transcriptItems", listOf(com.billmongan.herdrdroid.transcript.UserItem("u", "go on"), com.billmongan.herdrdroid.transcript.TextItem("t", text)))
    }
    private fun nothingToTypeOrFillIn() {
        for (text in listOf("ask-queue", "CODE", "!")) rule.onAllNodesWithText(text, substring = true).assertCountEquals(0)
    }

    /** From an agent's message to "Approved" with taps and six digits only. */
    @Test fun aNamedRequestIsApprovedWithTapsAndSixDigitsAlone() {
        for (text in listOf("Please approve Q-1 for me.", "It waits:\n```\n! demo-ask-queue\n```", "Send `! demo-ask-queue answer CODE yes 1`.")) named = named + text
        chat {
            a.ask("Q-1", tab = "elsewhere", command = "git tag -d v0.0.1", summary = "Deletes a local tag.", agent = "codex")
            a.decideExit = 5
            says(named.first()); show()
            for (text in named) {
                rule.runOnUiThread { says(text) }; rest()
                rule.onNodeWithTag("queue-command").assertTextEquals("git tag -d v0.0.1")
                rule.onNodeWithTag("queue-deny").assertExists()
                gone("code-field"); nothingToTypeOrFillIn()
            }
            pictures("named")
            tap("queue-approve"); look(); rest()
            assertEquals(1, a.decided.size)
            // The same tap still counts: only the code is missing.
            rule.onNodeWithTag("code-field").assertIsDisplayed().assertIsFocused()
            rule.onNodeWithText("git tag -d v0.0.1").assertExists()
            rule.onNodeWithTag("code-send").assertIsNotEnabled()
            nothingToTypeOrFillIn()
            pictures("named-code")
            // He waited too long.
            rule.onNodeWithTag("code-field").performTextInput("111111")
            tap("code-send"); look(); rest()
            rule.onNodeWithTag("code-note").assertTextEquals("The code was not accepted: it is wrong, too old or already used. Nothing changed. Enter a new one.")
            rule.onNodeWithText("111111", substring = true).assertDoesNotExist()
            rule.onNodeWithText("git tag -d v0.0.1").assertExists()
            rule.onNodeWithTag("code-send").assertIsNotEnabled()
            // The answer is still chosen, so a new code is all it takes.
            rule.onNodeWithTag("code-field").performTextInput("123456")
            tap("code-send"); look(); rest()
            assertEquals("approved", a.items.getValue("Q-1").getString("status"))
            rule.onNodeWithTag("queue-done").assertTextEquals("Approved: Q-1, worker. Made up.")
            gone("code-card"); nothingToTypeOrFillIn()
            pictures("named-done")
            assertEquals("nothing was typed into a pane", emptyList<String>(), a.others.filter { "send-text" in it || "send-keys" in it || "'run'" in it })
        }
    }
    private var named = emptyList<String>()

    @Test fun aRequestAnsweredElsewhereWhileTheCodeIsTypedSaysSo() = chat {
        a.ask("Q-1", tab = "elsewhere"); a.decideExit = 5; says("Please approve Q-1."); show()
        tap("queue-approve"); look(); rest()
        rule.onNodeWithTag("code-field").performTextInput("123456")
        a.end("Q-1", "denied", "telegram")
        tap("code-send"); look(); rest()
        rule.onNodeWithTag("queue-done").assertTextEquals("Already denied from Telegram. Nothing was sent.")
        gone("code-card")
        a.ask("Q-2", tab = "elsewhere"); rule.runOnUiThread { says("Now Q-2.") }; look(); rest()
        rule.onNodeWithTag("code-card").assertExists()
        a.end("Q-2", "approved", "shell"); look(); rest()
        gone("code-card")
        rule.onAllNodesWithTag("queue-done").onFirst().assertExists()
    }

    @Test fun theListWithNothingOpenSaysSo() = chat {
        says("Look: `! demo-ask-queue`"); show()
        rule.onNodeWithTag("queue-none").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h700dp-xhdpi") fun theCodeCardFitsANarrowPhoneWithLargeText() = chat {
        a.ask("Q-1"); scale = 2f; show(); locked()
        rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/queue-cards/code-narrow-large.png", roborazziOptions = record)
        for (tag in listOf("code-field", "code-send")) {
            val b = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.bottom <= 700.dp && b.bottom - b.top >= 40.dp)
        }
    }

    @Test @Config(qualifiers = "w320dp-h700dp-xhdpi") fun largeTextOnANarrowPhoneKeepsTheButtonsInReach() = chat {
        a.ask("Q-1", undo = "unknown"); scale = 2f; show()
        for (tag in listOf("queue-approve", "queue-deny")) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            val b = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.bottom - b.top >= 40.dp)
        }
        rule.onAllNodesWithTag("queue-card").onFirst().assertExists()
    }
}
