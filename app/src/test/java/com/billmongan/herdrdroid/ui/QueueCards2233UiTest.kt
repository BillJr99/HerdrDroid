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
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
    private fun tap(tag: String) { rest(); rule.onNodeWithTag(tag).performClick(); rule.waitForIdle() }
    private fun gone(tag: String) = rule.onNodeWithTag(tag).assertDoesNotExist()
    private val record = RoborazziOptions(taskType = RoborazziTaskType.Record)
    private fun pictures(name: String, dialog: Boolean = false) {
        for ((d, s) in listOf(false to 1f, true to 1f, false to 2f)) {
            rule.runOnIdle { dark = d; scale = s }
            rest()
            val path = "build/reports/tests/queue-cards/$name${if (d) "-dark" else ""}${if (s > 1f) "-large" else ""}.png"
            if (dialog) captureScreenRoboImage(path, roborazziOptions = record) else rule.onNodeWithTag("phone").captureRoboImage(path, roborazziOptions = record)
        }
        rule.runOnIdle { dark = false; scale = 1f }
        rest()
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
        pictures("second-look", dialog = true)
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
        pictures("whole", dialog = true)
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
        repeat(8) { rule.onAllNodesWithTag("queue-command")[1].performScrollTo().performTouchInput { swipeUp(durationMillis = 600) }; rest() }
        rule.runOnIdle { assertEquals(listOf(true, true), vm.waiting.chat.rows(a.server.id, a.pane()).take(2).map(vm.waiting.chat::seen)) }
        rule.onAllNodesWithTag("queue-deny")[2].performScrollTo(); rest()
        rule.onAllNodesWithTag("queue-command")[2].performScrollTo(); rest()
        pictures("several-read")
        tap("queue-approve-all")
        assertEquals("one of them can't be undone", 0, a.decided.size)
        pictures("several-confirm", dialog = true)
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

    @Test fun aHiddenPartIsApprovedInATerminalByTyping() = chat {
        a.ask("Q-1", command = "login --token=[masked]", undo = "no"); a.items.getValue("Q-1").put("masked", true); show()
        gone("queue-approve")
        rule.onNodeWithTag("queue-deny").assertIsDisplayed()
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

    // ---- the list that was printed in the chat ----

    private fun ask(n: Int, partial: Boolean = false, masked: Boolean = false) = com.billmongan.herdrdroid.questions.PrintedAsk(n, "Q-a$n", "helper", "4 min",
        "Deletes local tag $n.", "The rules ask first.", if (masked) "login --token=[masked]" else "git tag -d v0.0.$n", "/work/demo", partial, masked)
    private var wide by mutableStateOf(360)
    private var printed by mutableStateOf(com.billmongan.herdrdroid.questions.PrintedQueue("k", "demo-ask-queue", listOf(ask(1), ask(2, partial = true), ask(3, masked = true))))

    @Test fun aPrintedListIsAnsweredWithOneCode() {
        val sent = mutableListOf<String>()
        val read = mutableListOf<Int>()
        rule.setContent {
            HerdrTheme(dark = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(wide.dp).height(720.dp).background(Palette.Ground).testTag("phone")) {
                        PrintedQueueCard(printed, androidx.compose.runtime.remember { com.billmongan.herdrdroid.questions.PrintedSend() }, { read += it.number }, { sent += it }, {}, {})
                    }
                }
            }
        }
        rule.onNodeWithTag("printed-send").assertIsNotEnabled()
        pictures("printed")
        rule.runOnIdle { wide = 280 }
        pictures("printed-narrow")
        rule.runOnIdle { wide = 360 }
        rule.onNodeWithTag("printed-yes-1").performScrollTo().performClick()
        gone("printed-yes-2"); gone("printed-yes-3")
        rule.onNodeWithTag("printed-read-2").performScrollTo().performClick()
        assertEquals(listOf(2), read)
        rule.onNodeWithTag("printed-no-3").performScrollTo().performClick()
        rule.onNodeWithTag("printed-send").assertIsNotEnabled()
        rule.onNodeWithTag("code-field").performTextInput("12345")
        rule.onNodeWithTag("printed-send").assertIsNotEnabled()
        rule.onNodeWithTag("code-field").performTextInput("6")
        pictures("printed-ready")
        rule.onNodeWithTag("printed-send").performClick()
        assertEquals(listOf("! demo-ask-queue answer 123456 yes 1 no 3"), sent)
        rule.onNodeWithTag("printed-send").assertIsNotEnabled()
        rule.onNodeWithText("123456", substring = true).assertDoesNotExist()
        rule.runOnIdle { printed = printed.copy(outcomes = mapOf(1 to "Approved: Q-a1, helper. Deletes local tag 1.", 3 to "Denied: Q-a3, helper. Deletes local tag 3."), said = mapOf(2 to "2 was printed only in part."), answers = 1) }
        rule.onAllNodesWithTag("printed-outcome").assertCountEquals(2)
        rule.onNodeWithTag("printed-said").assertExists()
        pictures("printed-answered")
        rule.runOnIdle { printed = printed.copy(refusal = "the code was not accepted: it is wrong, too old or already used. Nothing changed.", answers = 2) }
        rule.onNodeWithTag("printed-refusal").assertIsDisplayed()
        assertEquals("nothing goes again by itself", 1, sent.size)
        rule.runOnIdle { printed = printed.copy(rows = emptyList(), outcomes = emptyMap(), said = emptyMap(), refusal = null, own = false) }
        rule.onNodeWithTag("printed-not-own").assertIsDisplayed()
        gone("printed-yes-1"); gone("printed-send"); gone("code-field")
        rule.onNodeWithTag("printed-again").assertIsDisplayed()
        pictures("printed-not-own")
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
