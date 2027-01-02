package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.TextQuestion
import com.billmongan.herdrdroid.ui.replyToTextQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/** 2.2.19 (the user: "Question only rendered as text in chat view not as a card"): the whole Chat screen, both ways. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class TextQuestionChat2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private val box = "──────────────────────────────\n❯ \n──────────────────────────────\n  ⏵⏵ auto mode on"
    private val ask = "The tests pass. Want me to push the branch?"

    private val NOTHING_NEW = """{"ok":true,"cur":{"off":1},"items":[]}"""

    /** Claude's log reader works and prints [json]. */
    private fun SuccessiveCardAnswerTest.Fixture.reads(json: String) {
        logRead = { json }
        rule.runOnUiThread { AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(vm, setOf("claude")) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun AppViewModel.set(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<Any?>).value = value
    }

    /** What the one composition of a test shows: a test may open several chats, one after the other. */
    private val content = androidx.compose.runtime.mutableStateOf<(@androidx.compose.runtime.Composable () -> Unit)?>(null)
    private var composed = false

    private fun show(chat: @androidx.compose.runtime.Composable () -> Unit) {
        rule.runOnUiThread { content.value = chat }
        if (!composed) { composed = true; rule.setContent {
            val shown = content.value
            if (shown != null) androidx.compose.runtime.key(shown) { shown() }
        } }
    }

    private fun chat(screen: String, status: Status, log: List<Item>, mode: TranscriptMode = TranscriptMode.ON, test: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        if (composed) { rule.runOnUiThread { content.value = null }; rule.waitForIdle() }
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                f.status(status)
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            show { AgentScreen(f.vm, "p1", readScreen = { if (mode == TranscriptMode.OFF) f.vm.readPane(it) }) }
            rule.waitForIdle()
            rule.runOnIdle {
                f.reconnected()
                f.vm.transcriptPane = "p1"
                f.vm.set("transcriptItems", log)
                f.vm.set("transcriptState", mode)
            }
            rule.waitForIdle()
            test(f)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun gone(tag: String) = rule.onAllNodesWithTag(tag).assertCountEquals(0)

    /** No question card, and what the app still holds when there is one. */
    private fun noCard(f: SuccessiveCardAnswerTest.Fixture) = assertEquals(
        "waits=${f.vm.prose.open()} pending=${f.vm.pendingSends} log=${f.vm.transcriptItems} status=${f.vm.sessions().map { it.status }}",
        0, rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().size)

    private fun replies(expected: String, act: () -> Unit) =
        chat("● $ask\n\n$box", Status.IDLE, listOf(UserItem("u", "Run the tests"), TextItem("t", ask))) { f ->
            f.recordPrompts = true
            rule.onNodeWithTag("text-question").assertExists()
            gone("raw-answer-screen")
            rule.onAllNodesWithText(ask, substring = true).assertCountEquals(1)
            f.reads(NOTHING_NEW)
            act()
            f.drainWithTime { f.sent.isNotEmpty() }
            rule.waitForIdle()
            noCard(f)
            assertEquals("sent=${f.sent} notice=${f.vm.notice}", 1, f.sent.size)
            assertTrue(f.sent.single().endsWith(expected))
        }

    @Test fun aChoiceUnderAQuestionInAMessageSendsAnOrdinaryMessage() =
        replies("Yes") { rule.onNodeWithTag("text-question-choice-0").performClick() }

    @Test fun aTypedReplyToAQuestionInAMessageSendsAnOrdinaryMessage() = replies("after the review") {
        rule.onNodeWithTag("text-question-text").performTextInput("after the review")
        rule.onNodeWithTag("text-question-send").performClick()
    }

    @Test fun aRewrappedQuestionKeepsTheTypedReplyAndSendsItOnce() =
        chat("● $ask\n\n$box", Status.IDLE, listOf(UserItem("u", "Run the tests"), TextItem("t", ask))) { f ->
            f.recordPrompts = true
            val answer = "after the review"
            rule.onNodeWithTag("text-question-text").performTextInput(answer)
            val wrapped = ask.replace("push the", "push\nthe")
            assertTrue(wrapped != ask)
            assertTrue(checkNotNull(TextQuestion.of(ask)).sameAsk(checkNotNull(TextQuestion.of(wrapped))))
            rule.runOnIdle {
                f.vm.set("transcriptItems", listOf(UserItem("u", "Run the tests"), TextItem("t", wrapped)))
            }
            rule.waitForIdle()
            rule.onNodeWithTag("text-question-text").assert(androidx.compose.ui.test.hasText(answer, substring = true))
            f.reads(NOTHING_NEW)
            rule.onNodeWithTag("text-question-send").performClick()
            f.drainWithTime { f.sent.isNotEmpty() }
            rule.waitForIdle()
            noCard(f)
            assertEquals(1, f.sent.size)
            assertTrue(f.sent.single().endsWith(answer))
        }

    /** 2.2.33: the open pane is listed as waiting while its card shows, and Dismiss clears both, for this message. */
    @Test fun theCardAndTheListsAgreeAndDismissClearsBoth() =
        chat("● $ask\n\n$box", Status.IDLE, listOf(UserItem("u", "Run the tests"), TextItem("t", ask))) { f ->
            rule.onNodeWithTag("text-question-title").assertIsDisplayed()
            rule.onAllNodesWithText("Want me to push the branch?").assertCountEquals(1)
            rule.runOnIdle { assertEquals("Waiting on you: Want me to push the branch?", f.vm.sessions().single().asks) }
            rule.onNodeWithTag("text-question-dismiss").performClick()
            rule.waitForIdle()
            gone("text-question")
            rule.runOnIdle { assertEquals(null, f.vm.sessions().single().asks) }
        }

    /** 2.3.0: another agent's message had it at work again; the question before that still waits, here and in the lists. */
    @Test fun aQuestionTheAgentMovedOnFromKeepsItsCard() =
        chat("● $ask\n\n❯ [FROM:north] count the trays\n\n● Counting.\n\n✻ Counting… (3s · esc to interrupt)\n\n$box", Status.WORKING,
            listOf(UserItem("u", "Run the tests"), TextItem("t", ask), UserItem("m", "[FROM:north] count the trays"), TextItem("t2", "Counting."),
                ToolItem("k", "c", "Bash", "count", "bash", null, null, null, null, ToolState.RUNNING))) { f ->
            // The log is judged on another thread, which waitForIdle does not wait for.
            fun cards(n: Int) = rule.waitUntil(10_000) { rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().size == n }
            cards(1)
            rule.onNodeWithText("Asked just now; working again").assertExists()
            rule.runOnIdle {
                val s = f.vm.sessions().single()
                assertEquals("Waiting on you: Want me to push the branch?", s.asks)
                assertEquals(Status.WORKING, s.status)
                f.vm.set("transcriptItems", listOf(UserItem("u", "Run the tests"), TextItem("t", ask), UserItem("u2", "yes")))
            }
            // 2.3.24: a message of yours that is not this card's answer leaves it.
            rule.waitForIdle(); cards(1)
            rule.runOnIdle {
                f.vm.set("transcriptItems", listOf(UserItem("u", "Run the tests"), TextItem("t", ask), UserItem("u2", "yes"), UserItem("u3", TextQuestion.named(checkNotNull(TextQuestion.of(ask)), "yes"))))
            }
            cards(0)
            rule.runOnIdle { assertEquals(null, f.vm.sessions().single().asks) }
        }

    private val adviceNotice = com.billmongan.herdrdroid.questions.ADVICE_FROM + "Recommend only. Never answer a request."

    @Test fun repeatedQuestionAfterAdviceAndCompactionAppearsWithoutLeavingChat() {
        val question = "Shall I carry on with saving your note and checking the waiting merges?"
        val earlier = logged("The checks are running.\n\n$question")
        val first = earlier + UserItem("notice1", adviceNotice)
        val queued = first + UserItem("notice2", adviceNotice + " Another request.")
        val summary = UserItem("compact", "This session is being continued from a previous conversation that ran out of context.")
        val last = TextItem("final", "The first change is ready.\n\nThe second check is running.\n\n$question", ends = true)
        chat(box, Status.DONE, earlier) { f ->
            val vm = f.vm
            fun one() = rule.onAllNodesWithTag("text-question").assertCountEquals(1)
            one()
            rule.onNodeWithTag("text-question-text").performTextInput("after the review")
            rule.mainClock.autoAdvance = false
            for (log in listOf(first, queued, listOf(summary))) {
                rule.runOnUiThread { f.status(Status.WORKING); vm.set("transcriptItems", log) }
                repeat(5) { rule.mainClock.advanceTimeByFrame(); one() }
            }
            rule.mainClock.autoAdvance = true
            // The waiting list has read the finished turn before Chat's stream has refilled after the reset.
            rule.runOnIdle { vm.set("transcriptItems", emptyList<Item>()); f.status(Status.DONE) }
            rule.runOnIdle {
                val server = vm.current!!.id
                val pane = vm.pane("p1")!!
                kotlinx.coroutines.runBlocking { vm.prose.logged(server, pane, listOf(summary, last), emptyMap(), 0L) }
                assertTrue(vm.prose.of(server, pane)?.mark?.endsWith("/final") == true)
            }
            one()
            rule.onNodeWithTag("text-question-text").assert(androidx.compose.ui.test.hasText("after the review", substring = true))
            rule.runOnIdle { vm.set("transcriptItems", listOf(summary, last)) }
            one()
            rule.onNodeWithTag("text-question-text").assert(androidx.compose.ui.test.hasText("after the review", substring = true))
        }
    }

    @Test fun aQuestionAfterJustAnAdviceNoticeUsesTheOpenCardWhileChatCatchesUp() {
        val notice = listOf(UserItem("notice", adviceNotice))
        chat(box, Status.DONE, notice) { f ->
            rule.runOnIdle {
                val vm = f.vm
                val pane = vm.pane("p1")!!
                kotlinx.coroutines.runBlocking {
                    vm.prose.logged(vm.current!!.id, pane, notice + TextItem("new", ask, ends = true), emptyMap(), 0L)
                }
                assertTrue(vm.prose.of(vm.current!!.id, pane) != null)
            }
            rule.onAllNodesWithTag("text-question").assertCountEquals(1)
            rule.runOnIdle { f.vm.set("transcriptItems", notice + TextItem("new", ask, ends = true)) }
            rule.onAllNodesWithTag("text-question").assertCountEquals(1)
        }
    }

    @Test fun theSameQuestionAfterMyAnswerIsANewCard() =
        chat(box, Status.DONE, logged(ask)) { f ->
            rule.onNodeWithTag("text-question").assertExists()
            val answered = logged(ask) + UserItem("mine", TextQuestion.named(checkNotNull(TextQuestion.of(ask)), "Yes"))
            rule.runOnIdle { f.vm.set("transcriptItems", answered) }
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().isEmpty() }
            rule.runOnIdle { f.vm.set("transcriptItems", answered + TextItem("again", ask, ends = true)) }
            rule.onAllNodesWithTag("text-question").assertCountEquals(1)
        }

    /** 2.3.7: the request for a recommendation, the agent's turn and its repeated question all leave the one card, at every frame. */
    @Test fun theCardStaysWhileTheAgentIsAskedForItsRecommendation() =
        chat("● $ask\n\n$box", Status.IDLE, listOf(UserItem("u", "Run the tests"), TextItem("t", ask))) { f ->
            rule.onNodeWithTag("text-question-text").performTextInput("after the re")
            rule.mainClock.autoAdvance = false
            val log = listOf(UserItem("u", "Run the tests"), TextItem("t", ask), UserItem("n", "[FROM:herdrdroid] Give your recommendation for this question."))
            fun step(name: String, change: () -> Unit) {
                rule.runOnUiThread(change)
                repeat(8) { frame ->
                    rule.mainClock.advanceTimeByFrame()
                    val cards = rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().size
                    assertEquals("$name, frame $frame", 1, cards)
                }
                rule.onNodeWithTag("text-question-text").assert(androidx.compose.ui.test.hasText("after the re", substring = true))
            }
            step("the request, still idle") { f.vm.set("transcriptItems", log) }
            step("at work") { f.status(Status.WORKING) }
            step("a word of its own") { f.vm.set("transcriptItems", log + TextItem("t2", "I am writing it down.")) }
            step("its question again") { f.vm.set("transcriptItems", log + TextItem("t3", ask)) }
            step("done") { f.status(Status.DONE) }
            rule.mainClock.autoAdvance = true
        }

    @Test fun anAnsweredQuestionHasNoReplyCard() =
        chat("● $ask\n\n❯ yes\n\n$box", Status.IDLE, listOf(TextItem("t", ask), UserItem("u", "yes"))) { gone("text-question") }

    /** 2.2.33: a message that asks "Do you want to allow ..." over Claude's empty box was taken for a dialog the app can't read. */
    @Test fun aQuestionInTheMessageOfAPaneThatIsDoneIsNoDialog() {
        val said = "Both beds are watered. Do you want to allow the timer to start again tomorrow, or is\n  one more dry day better for the roots?"
        val screen = "● The garden plan is drawn.\n\n  - Paths: gravel on both sides.\n  - Shade: the pear tree covers the bench.\n\n  $said\n\n" +
            "✻ Worked for 41s · 2 shells still running\n$box · 2 shells · ↓ to manage"
        chat(screen, Status.DONE, listOf(UserItem("u", "Draw the plan"), TextItem("t", said.replace("\n  ", " ")))) { f ->
            repeat(com.billmongan.herdrdroid.herdr.QuestionReads.SIGN_CAP + 1) { f.readSelectedPane() }
            rule.waitForIdle()
            for (tag in listOf("raw-answer", "card-title", "question-place")) gone(tag)
            // Its answer is an ordinary message.
            rule.onNodeWithTag("text-question").assertExists()
        }
    }

    // ---- 2.2.33: a finished message whose last paragraph asks. Invented text, in the shape of a pane that showed no card.

    private val gardenAsk = "The bird bath is a separate matter and still waits for you. Do you want to allow the helper to run the one " +
        "check that counts the stones along the north path and tells you only the number?"
    private val shedAsk = "Is it fine to start the paid delivery of the gravel once the shed door is painted and dry, with the second " +
        "load held back until Friday?"

    private fun gardenMessage(ask: String) = "The watering plan is written but not tried yet. The pump is still running.\n\n" +
        "- **Budget:** the plan refuses any hose longer than ten metres for the three beds together. It stops before the total could pass that.\n" +
        "- **Safeguards:** it won't water the same bed twice. It also stops early if the first two beds stay dry.\n" +
        "- **One place for the numbers:** the beds, the hours and the expected use sit in one small list.\n\n" +
        "A timer will wake me when the pump ends. Then I'll try the plan with no water at all.\n\n$ask"

    /** [message] as Claude draws it at [width], with the turn's end row, its update notice and an empty box under it. */
    private fun gardenScreen(message: String, width: Int, above: String = ""): String {
        fun wrap(t: String, first: String, rest: String): List<String> {
            val out = mutableListOf<String>()
            var row = first
            for (w in t.replace("**", "").split(" ")) row = if (row.isBlank() || row == first) row + w else if (row.length + w.length + 1 > width) { out += row; rest + w } else "$row $w"
            return out + row
        }
        var top = true
        val said = message.split("\n").flatMap { l ->
            when {
                l.isEmpty() -> listOf("")
                l.startsWith("- ") -> wrap(l.drop(2), "  - ", "    ")
                else -> wrap(l, if (top) "● " else "  ", "  ").also { top = false }
            }
        }
        val rule = "─".repeat(width)
        return (listOfNotNull(above.ifEmpty { null }) + said + "     " + "✻ Baked for 46s · done 3:05 AM · 4 shells still running".take(width) +
            "✔ Update installed · /restart to apply".padStart(width).take(width.coerceAtLeast(38)) + rule + "❯ " + rule + "  ⏵⏵ auto mode on · 4 shells · ↓ to manage").joinToString("\n")
    }

    private fun sayItAgain(f: SuccessiveCardAnswerTest.Fixture) {
        repeat(com.billmongan.herdrdroid.herdr.QuestionReads.SIGN_CAP + 1) { f.readSelectedPane() }
        rule.waitForIdle()
    }

    private fun onlyAReplyCard(why: String) {
        for (tag in listOf("raw-answer", "card-title", "question-place")) gone(tag)
        assertEquals(why, 1, rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().size)
        rule.onAllNodesWithText("Yes").onFirst().assertExists()
        rule.onAllNodesWithText("No").onFirst().assertExists()
    }

    private fun closing(ask: String, status: Status, log: (String) -> List<Item>, mode: TranscriptMode = TranscriptMode.ON) {
        val message = gardenMessage(ask)
        chat(gardenScreen(message, 94), status, log(message), mode) { f ->
            sayItAgain(f)
            onlyAReplyCard("$status $mode")
            // The whole of it can be read, whatever gave it.
            rule.onAllNodesWithText(ask.substringAfterLast(". ").take(40), substring = true).onFirst().assertExists()
        }
    }

    private fun logged(message: String) = listOf(UserItem("u", "Go on"), TextItem("t", message))

    @Test fun aLongMessageThatEndsByAskingHasAReplyCard() = closing(gardenAsk, Status.DONE, ::logged)
    @Test fun aLongMessageThatEndsByAskingInOtherWordsHasAReplyCard() = closing(shedAsk, Status.DONE, ::logged)
    @Test fun aClosingQuestionOnAPaneWithNoLogHasAReplyCard() = closing(gardenAsk, Status.DONE, { emptyList() }, TranscriptMode.OFF)
    @Test fun aClosingQuestionTheLogDoesNotHaveYetHasAReplyCard() = closing(shedAsk, Status.DONE, { listOf(UserItem("u", "Go on")) })

    /** Shells still run, so herdr says working for a while after the message ended. */
    @Test fun aClosingQuestionIsShownWhenTheStatusEndsLate() {
        val message = gardenMessage(gardenAsk)
        chat(gardenScreen(message, 94), Status.WORKING, logged(message)) { f ->
            rule.runOnUiThread { f.status(Status.DONE) }
            sayItAgain(f)
            onlyAReplyCard("done")
        }
    }

    /** Your answer to the question before went out just before this one came, and the log never matched it. */
    @Test fun aClosingQuestionSecondsAfterAnAnswerHasAReplyCard() = beside(later = true)

    @Test fun aClosingQuestionWhoseAnswerIsOnItsWayHasNoReplyCard() = beside(later = false)

    private fun beside(later: Boolean) {
        val message = gardenMessage(gardenAsk)
        chat(gardenScreen(message, 94), Status.DONE, logged(message)) { f ->
            val now = System.currentTimeMillis()
            rule.runOnUiThread {
                f.vm.set("pendingSends", listOf(AppViewModel.PendingSend(1, "p1", TextQuestion.named(checkNotNull(TextQuestion.of(message)), "yes, that one"), if (later) now - 5_000 else now, 0, false, serverId = f.vm.current?.id)))
                f.vm.set("transcriptLogTimes", mapOf("t" to if (later) now else now - 5_000))
            }
            rule.waitForIdle()
            // One sent after the question is its answer on the way: no card.
            assertEquals("question later: $later", if (later) 1 else 0, rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().size)
        }
    }

    /** A screen that could not be read just now says nothing against a question the log has, on a pane that is done. */
    @Test fun aClosingQuestionStaysWhenOneScreenReadFails() {
        val message = gardenMessage(gardenAsk)
        chat(gardenScreen(message, 94), Status.DONE, logged(message)) { f ->
            f.readFails = true
            f.readSelectedPane()
            rule.waitForIdle()
            rule.onNodeWithTag("text-question").assertExists()
        }
    }

    /** Answered at the computer, or at work again: nothing to answer, whatever is still on the screen. */
    @Test fun anAnsweredClosingQuestionHasNoReplyCard() {
        val message = gardenMessage(gardenAsk)
        val rule94 = "─".repeat(94)
        val answered = gardenScreen(message, 94).substringBefore("     \n✻") + "\n❯ yes, go on\n\n"
        chat(answered + "$rule94\n❯ \n$rule94\n  ⏵⏵ auto mode on", Status.DONE, logged(message) + UserItem("v", "yes, go on")) { f -> sayItAgain(f); gone("text-question") }
    }

    @Test fun aClosingQuestionOfAnAgentAtWorkAgainHasNoReplyCard() {
        val message = gardenMessage(gardenAsk)
        val rule94 = "─".repeat(94)
        val working = gardenScreen(message, 94).substringBefore("     \n✻") + "\n✻ Ebbing… (43s · ↓ 6.4k tokens)\n$rule94\n❯ \n$rule94\n  ⏵⏵ auto mode on · esc to interrupt"
        chat(working, Status.WORKING, logged(message) + ToolItem("k", "c", "Bash", "Bash", "execute", "{}", null, null, null, ToolState.RUNNING)) { f -> sayItAgain(f); gone("text-question") }
    }

    private fun openAsk() = listOf(TextItem("t", "Let me ask."), ToolItem("k", "c", "AskUserQuestion", "AskUserQuestion", "other",
        capture("q3.json"), null, null, null, ToolState.RUNNING))

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/hd2219/claude-ask/$name")).readText()

    /** The log has the question, the screen read does not show it: the terminal's keys, never its text alone. */
    @Test fun aDialogOpenInTheLogButNotReadFromTheScreenOffersTheKeys() =
        chat("● Let me ask.\n", Status.WORKING, openAsk()) { f ->
            // 2.2.20: once the screen has shown no sign of it for a while; until then it is being read.
            gone("raw-key-Enter")
            repeat(com.billmongan.herdrdroid.herdr.QuestionReads.STATUS_READS) { f.readSelectedPane() }
            rule.waitForIdle()
            rule.onNodeWithTag("raw-key-Enter").assertExists()
            gone("text-question")
        }

    /** The log and the screen both have it: one card, and its question is on screen once. */
    @Test fun aDialogOpenInTheLogAndOnTheScreenIsOneCard() =
        chat(capture("q3-t3-60.visible.ansi"), Status.NEEDS_YOU, openAsk()) {
            assertEquals(1, rule.onAllNodesWithText("Three tooling cards need a direction", substring = true).fetchSemanticsNodes().size)
            gone("raw-key-Enter")
            gone("text-question")
        }

    /** 2.2.20: a command card that comes while you look at the Reply buttons does not move them, at the end of the chat or scrolled up. */
    private fun aCardMovesNoReplyButton(scrolledUp: Boolean) =
        chat("● $ask\n\n$box", Status.IDLE, (1..80).map { TextItem("m$it", "message $it") } + TextItem("t", ask)) { f ->
            fun top() = rule.onNodeWithTag("text-question-choice-0").fetchSemanticsNode().positionInRoot.y
            if (scrolledUp) rule.onRoot().performTouchInput {
                // A short drag that ends at rest: the Reply buttons stay on screen.
                down(center); repeat(4) { moveBy(Offset(0f, 15f)) }; advanceEventTime(500); up()
            }
            repeat(20) { rule.mainClock.advanceTimeBy(50) }
            rule.waitForIdle()
            rule.onNodeWithTag("text-question-choice-0").assertIsDisplayed()
            assertEquals(scrolledUp, !f.vm.viewPlaces.of(checkNotNull(f.vm.current).id, "p1", f.vm.pane("p1")).chatFollow.stick.value)
            val before = top()
            rule.runOnUiThread {
                f.vm.bangCards.seen(checkNotNull(f.vm.current).id, checkNotNull(f.vm.pane("p1")), BangCommands.find("Please run `make example`"), 1)
            }
            repeat(20) { rule.mainClock.advanceTimeBy(50) }
            rule.waitForIdle()
            rule.onAllNodesWithText("make example", substring = true).onFirst().assertExists()
            assertEquals(before, top(), 1f)
        }

    @Test fun aCommandCardMovesNoReplyButtonAtTheEndOfTheChat() = aCardMovesNoReplyButton(scrolledUp = false)

    @Test fun aCommandCardMovesNoReplyButtonInAChatScrolledUp() = aCardMovesNoReplyButton(scrolledUp = true)

    /** An agent with no log: the question is read from the screen, and read again before the reply goes. */
    private fun screenReply(test: (SuccessiveCardAnswerTest.Fixture) -> Unit) =
        chat("● $ask\n\n$box", Status.IDLE, emptyList(), TranscriptMode.OFF) { f ->
            f.recordPrompts = true
            rule.onNodeWithTag("text-question").assertExists()
            test(f)
        }

    @Test fun aQuestionReadFromTheScreenTakesAReply() = screenReply { f ->
        rule.onNodeWithTag("text-question-choice-0").performClick()
        f.drainWithTime { f.sent.isNotEmpty() || f.vm.composerDraft("p1").isNotEmpty() }
        assertTrue("sent=${f.sent} notice=${f.vm.notice}", f.sent.first().endsWith("Yes"))
    }

    @Test fun aQuestionWhoseScreenIsLostTakesNoReply() = screenReply { f ->
        f.readFails = true
        rule.onNodeWithTag("text-question-choice-0").performClick()
        f.drainWithTime { f.sent.isNotEmpty() || f.vm.composerDraft("p1").isNotEmpty() }
        assertEquals(emptyList<String>(), f.sent)
        assertEquals("Yes", f.vm.composerDraft("p1"))
    }

    /** A tap whose fresh read of the log did not work sends nothing: the app can't tell the question is still open. */
    private fun unreadLog(prepare: (SuccessiveCardAnswerTest.Fixture) -> Unit) =
        chat("● $ask\n\n$box", Status.IDLE, listOf(TextItem("t", ask))) { f ->
            f.recordPrompts = true
            prepare(f)
            rule.onNodeWithTag("text-question-choice-0").performClick()
            f.drainWithTime { f.sent.isNotEmpty() || f.vm.composerDraft("p1").isNotEmpty() }
            assertEquals(emptyList<String>(), f.sent)
            assertEquals("Yes", f.vm.composerDraft("p1"))
        }

    @Test fun aFailedReadOfTheLogSendsNoReply() = unreadLog { f -> f.reads("""{"ok":false,"why":"gone"}""") }

    @Test fun anAgentWhoseLogCannotBeReadAgainGetsNoReply() = unreadLog { }

    /** The reply is judged again after a fresh read: [change] is what that read brings. */
    private fun staleReply(q: TextQuestion = checkNotNull(TextQuestion.of(ask)), log: Boolean = true, draft: String = "half typed",
                           change: (SuccessiveCardAnswerTest.Fixture) -> Unit) =
        chat("● $ask\n\n$box", Status.IDLE, listOf(TextItem("t", ask))) { f ->
            f.recordPrompts = true
            val took = mutableListOf<Boolean>()
            rule.runOnUiThread {
                f.vm.setComposerDraft("p1", draft)
                f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, "Yes", log = log, refresh = { change(f); true }) { took += it }
            }
            f.drainWithTime { took.isNotEmpty() }
            rule.runOnUiThread { f.locked(false) }
            assertEquals(listOf(false), took)
            assertEquals(emptyList<String>(), f.sent)
            assertEquals("$draft\nYes", f.vm.composerDrafts["fixture|p1"])
            assertEquals(setOf("fixture|p1"), f.vm.composerDrafts.keys.toSet())
        }

    @Test fun aWorkingPaneCanStillAskTheSameQuestionUnderNewOutput() = replyUnderProgress(false)

    @Test fun progressBetweenRenderingAndTappingDoesNotReplaceTheQuestion() = replyUnderProgress(true)

    private fun replyUnderProgress(beforeTap: Boolean) {
        val original = TextItem("question", ask, ends = true)
        chat("● $ask\n\n$box", Status.WORKING, listOf(original)) { f ->
            f.recordPrompts = true
            var reads = 0
            val took = mutableListOf<Boolean>()
            rule.runOnUiThread {
                f.status(Status.WORKING, sessionId = "same-session")
                if (beforeTap) f.vm.set("transcriptItems", listOf(original, TextItem("progress", "Checking the build.")))
                f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), checkNotNull(TextQuestion.of(ask)),
                    "after the review", log = true, questionItem = original.key, refresh = {
                        reads++
                        f.vm.set("transcriptItems", listOf(original, TextItem("progress", "Checking the build.")))
                        true
                    }) { took += it }
            }
            f.drainWithTime { took.isNotEmpty() }
            assertEquals(listOf(true), took)
            assertEquals(2, reads)
            f.drainWithTime { f.sent.isNotEmpty() || f.vm.pendingSends.any { it.waiting } }
            if (f.sent.isEmpty()) {
                rule.runOnUiThread { f.status(Status.IDLE, sessionId = "same-session") }
                f.drainWithTime { f.sent.isNotEmpty() }
            }
            assertTrue(f.sent.single().endsWith("after the review"))
            assertEquals("", f.vm.composerDraft("p1"))
        }
    }

    @Test fun aSecondLookNeverSendsToAnotherSessionOrQuestion() {
        val original = TextItem("question", ask, ends = true)
        chat("● $ask\n\n$box", Status.WORKING, listOf(original)) { f ->
            f.recordPrompts = true
            for (change in listOf("session", "question", "lock", "lost", "answered", "code")) {
                var reads = 0
                val text = if (change == "code") "123456" else "after lunch"
                val took = mutableListOf<Boolean>()
                rule.runOnUiThread {
                    f.vm.setComposerDraft("p1", "")
                    f.vm.set("transcriptItems", listOf(original))
                    f.status(Status.WORKING, sessionId = "first")
                    f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), checkNotNull(TextQuestion.of(ask)), text, log = true, refresh = {
                        reads++
                        f.vm.set("transcriptItems", listOf(original, TextItem("progress", "Checking the build.")))
                        if (reads == 2) when (change) {
                            "session" -> f.status(Status.WORKING, sessionId = "other")
                            "lock" -> f.vm.forgetTyped()
                            "question" -> f.vm.set("transcriptItems", listOf(TextItem("question", "Should I drop the branch?", ends = true)))
                            "answered" -> f.vm.set("transcriptItems", listOf(original, UserItem("u", "no")))
                        }
                        change != "lost" || reads == 1
                    }) { took += it }
                }
                f.drainWithTime { took.isNotEmpty() }
                assertEquals(change, listOf(false), took)
                assertEquals(change, if (change == "code") 1 else 2, reads)
                assertTrue(change, f.sent.isEmpty())
                if (change != "code") assertEquals(change, text, f.vm.composerDraft("p1"))
            }
        }
    }

    @Test fun aQuestionAnsweredAtTheComputerTakesNoSecondReply() =
        staleReply { f -> f.vm.set("transcriptItems", listOf(TextItem("t", ask), UserItem("u", "no"))) }

    @Test fun aLockedAppSendsNoReply() = staleReply { f -> f.locked(true) }

    /** A draft that contains the reply's letters is not the reply. */
    @Test fun aReplyPutBackStaysWholeBesideADraftThatContainsIt() = staleReply(draft = "Yesterday") { f -> f.locked(true) }

    @Test fun anotherPaneOpenedMeanwhileSendsNoReply() = staleReply { f -> f.vm.screen = Screen.Agent("p2") }

    @Test fun aLogOfAnotherPaneSaysNothingAboutTheQuestion() = staleReply { f -> f.vm.transcriptPane = "p2" }

    @Test fun aReplyGoesBackToTheServerItWasTypedOn() = staleReply { f ->
        f.vm.set("current", com.billmongan.herdrdroid.store.Server(id = "other", name = "Other", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr"))
    }

    private fun picks(first: String, second: String) = "● Which one should I do first?\n\n  1. $first\n  2. $second\n\n$box"

    /** The same question over another list is another question: "1." means something else now. */
    @Test fun aChangedListOfChoicesTakesNoReply() {
        val q = checkNotNull(TextQuestion.onScreen(picks("Docs", "Tests"), "claude"))
        assertEquals(2, q.choices.size)
        staleReply(q, log = false) { f -> f.vm.recordPaneRead(picks("Delete", "Tests"), "p1") }
    }

    /** 2.3.5: a tap on an answer over the list that [now] shows: what goes out, and that the message box is left alone.
     *  [then]: what the computer shows by the time the send reads it. [held]: what it shows once the message waits. */
    private fun tappedOver(now: String, then: String = now, held: String? = null): List<String> {
        val q = checkNotNull(TextQuestion.onScreen(picks("Docs", "Tests"), "claude"))
        var sent = emptyList<String>()
        chat("● $ask\n\n$box", Status.IDLE, listOf(TextItem("t", ask))) { f ->
            f.recordPrompts = true
            var took: Boolean? = null
            rule.runOnUiThread {
                f.vm.setComposerDraft("p1", "half typed")
                f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, q.choices[0].send, log = false, pick = q.choices[0], refresh = { f.frame = then; f.vm.recordPaneRead(now, "p1"); true }) { took = it }
            }
            if (held != null) { f.drainWithTime { f.vm.pendingSends.any { it.waiting } }; f.frame = held }
            f.drainWithTime { took == false || f.sent.isNotEmpty() }
            assertEquals("half typed", f.vm.composerDrafts["fixture|p1"])
            if (took == false) assertEquals(com.billmongan.herdrdroid.ui.TEXT_QUESTION_NEW, f.vm.notice)
            sent = f.sent.toList()
        }
        return sent
    }

    @Test fun aTappedAnswerGoesWithTheNumberItHasNow() = assertTrue(tappedOver(picks("Tests", "Docs")).single().endsWith("2. Docs"))

    @Test fun aTappedAnswerThatIsGoneSendsNothing() = assertEquals(emptyList<String>(), tappedOver(picks("Delete", "Tests")))

    /** Only the read of the send itself sees the other list. */
    @Test fun aListThatChangesAfterTheTapGoesByTheScreenTheSendReads() =
        assertTrue(tappedOver(picks("Docs", "Tests"), then = picks("Tests", "Docs")).single().endsWith("2. Docs"))
    @Test fun anAnswerThatGoesAfterTheTapSendsNothing() =
        assertEquals(emptyList<String>(), tappedOver(picks("Docs", "Tests"), then = picks("Delete", "Tests")))

    /** 2.3.5: "Should I proceed?" says nothing without the sentence before it, which can be all that changed. */
    @Test fun theCardInTheListShowsWhatTheQuestionIsAbout() {
        val pane = com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work")
        val q = checkNotNull(TextQuestion.of("The beds are dug.\n\nI can **destroy** the database. Should I proceed?"))
        rule.setContent { com.billmongan.herdrdroid.ui.ProseCard(com.billmongan.herdrdroid.ProseWait("s", "Far", pane, q, "m", 0L, false), 0L, {}, {}, {}) }
        rule.onNodeWithTag("prose-about").assertTextEquals("I can destroy the database.")
    }

    /** 2.3.5: the line came and went with an agent that starts and stops, and moved every card below it. */
    @Test fun theLineThatTheAgentWentOnKeepsItsRoom() {
        val pane = com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work")
        val q = checkNotNull(TextQuestion.of("Should I plant the beans now?"))
        val moved = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent { com.billmongan.herdrdroid.ui.ProseCard(com.billmongan.herdrdroid.ProseWait("s", "Far", pane, q, "m", 0L, moved.value, moved.value), 60_000L, {}, {}, {}) }
        rule.onNodeWithTag("prose-moved").assertDoesNotExist()
        fun size() = rule.onNodeWithTag("prose-card").fetchSemanticsNode().size.height
        moved.value = true; rule.waitForIdle()
        val high = size()
        moved.value = false; rule.waitForIdle()
        rule.onNodeWithTag("prose-moved").assertTextEquals("Asked 1m ago; it has gone on since")
        assertEquals(high, size())
    }

    /** It waits for a draft at the computer, and the list changes meanwhile. */
    private val typing = picks("Docs", "Tests").replace("❯ ", "❯ half typed")
    @Test fun aTappedAnswerThatWaitedGoesWithTheNumberItHasThen() =
        assertTrue(tappedOver(typing, held = picks("Tests", "Docs")).single().endsWith("2. Docs"))
    @Test fun aTappedAnswerThatIsGoneAfterItsWaitSendsNothing() =
        assertEquals(emptyList<String>(), tappedOver(typing, held = picks("Delete", "Tests")))

    @Test fun aScreenThatCouldNotBeReadTakesNoReply() {
        val q = checkNotNull(TextQuestion.onScreen(picks("Docs", "Tests"), "claude"))
        staleReply(q, log = false) { f -> f.vm.recordPaneRead(picks("Docs", "Tests"), "p1"); f.vm.set("paneReadProblem", "lost") }
    }

    /** 2.3.24: from the user's log. The agent asked one question four times, alone and under a lead-in, with an advice notice
     *  and a "!" line between. The card's answer still goes, once, after any later message. */
    private val calibre = "Would you like me to change those three wrong authors to \"Unknown\" in Calibre?"
    private val calibreLead = "One question is still open. $calibre"

    /** The four messages, up to and including the one at [last] (0..3), with the notice and the "!" line in their places. */
    private fun calibreLog(last: Int) = listOf(
        TextItem("m1", calibre),
        NoteItem("n1", "HerdrDroid advice: Recommend only. Never answer a request."),
        TextItem("m2", calibre),
        UserItem("u", "! herdr pane read"),
        TextItem("m3", calibreLead),
        NoteItem("n2", "HerdrDroid advice: Recommend only. Never answer a request."),
        TextItem("m4", calibreLead),
    ).take(when (last) { 0 -> 1; 1 -> 3; 2 -> 5; else -> 7 })

    private val calibreMessages = listOf("m1" to calibre, "m2" to calibre, "m3" to calibreLead, "m4" to calibreLead)

    @Test fun theSameQuestionAskedAgainTakesTheCardsAnswer() {
        for (card in 0..3) for (later in card + 1..3) {
            chat("● ${calibreMessages[card].second}\n\n$box", Status.IDLE, calibreLog(card)) { f ->
                f.recordPrompts = true
                val q = checkNotNull(TextQuestion.of(calibreMessages[card].second))
                val took = mutableListOf<Boolean>()
                rule.runOnUiThread {
                    f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, "Yes", log = true,
                        questionItem = calibreMessages[card].first,
                        refresh = { f.vm.set("transcriptItems", calibreLog(later)); true }) { took += it }
                }
                f.drainWithTime { took.isNotEmpty() }
                assertEquals("card from message ${card + 1}, log through ${later + 1}", listOf(true), took)
                f.drainWithTime { f.sent.isNotEmpty() || f.vm.pendingSends.any { it.waiting } }
                assertEquals("card from message ${card + 1}, log through ${later + 1}", 1, f.sent.count { it.endsWith("Yes") })
                assertEquals("", f.vm.composerDraft("p1"))
            }
        }
    }

    @Test fun theSameQuestionAskedAgainTakesATapFromTheCard() {
        for (card in 0..3) for (later in card + 1..3) {
            chat("● ${calibreMessages[card].second}\n\n$box", Status.IDLE, calibreLog(card)) { f ->
                f.recordPrompts = true
                val q = checkNotNull(TextQuestion.of(calibreMessages[card].second))
                var took: Boolean? = null
                rule.runOnUiThread {
                    f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, q.choices[0].send, log = true,
                        pick = q.choices[0], questionItem = calibreMessages[card].first,
                        refresh = { f.vm.set("transcriptItems", calibreLog(later)); true }) { took = it }
                }
                f.drainWithTime { took == false || f.sent.isNotEmpty() }
                assertEquals("card from message ${card + 1}, log through ${later + 1}", 1, f.sent.count { it.endsWith("Yes") })
            }
        }
    }

    /** Another question, or the same words over another list, takes no reply: the words go back to the message box. */
    @Test fun anotherQuestionTakesNoReplyFromTheCard() {
        val deleteA = "Delete the old backup?"
        val deleteB = "Delete the new backup?"
        chat("● $deleteA\n\n$box", Status.IDLE, listOf(TextItem("m1", deleteA))) { f ->
            val q = checkNotNull(TextQuestion.of(deleteA))
            val took = mutableListOf<Boolean>()
            rule.runOnUiThread {
                f.vm.setComposerDraft("p1", "half typed")
                f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, "Yes", log = true, questionItem = "m1",
                    refresh = { f.vm.set("transcriptItems", listOf(TextItem("m1", deleteA), TextItem("m2", deleteB))); true }) { took += it }
            }
            f.drainWithTime { took.isNotEmpty() }
            assertEquals(listOf(false), took)
            assertEquals(emptyList<String>(), f.sent)
            assertEquals("half typed\nYes", f.vm.composerDrafts["fixture|p1"])
        }
    }

    @Test fun theSameWordsOverAnotherListOfChoicesTakeNoReplyFromTheCard() {
        val question = "Which one should I do first?\n\n  1. Docs\n  2. Tests"
        val other = "Which one should I do first?\n\n  1. Docs\n  2. Delete"
        chat("● $question\n\n$box", Status.IDLE, listOf(TextItem("m1", question))) { f ->
            val q = checkNotNull(TextQuestion.of(question))
            val took = mutableListOf<Boolean>()
            rule.runOnUiThread {
                f.vm.setComposerDraft("p1", "half typed")
                f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, "Yes", log = true, questionItem = "m1",
                    refresh = { f.vm.set("transcriptItems", listOf(TextItem("m1", question), TextItem("m2", other))); true }) { took += it }
            }
            f.drainWithTime { took.isNotEmpty() }
            assertEquals(listOf(false), took)
            assertEquals(emptyList<String>(), f.sent)
            assertEquals("half typed\nYes", f.vm.composerDrafts["fixture|p1"])
        }
    }

    /** The app can lock, or the question be answered, at any step before the write: nothing is typed then. */
    @Test fun aReplyIsCheckedUpToItsWrite() {
        for (allowed in 0..3) refused { f, pane ->
            var checks = 0
            f.vm.sendMessage(pane, "Yes", bound = AppViewModel.BoundSend(pane, "Yes", admitted = { checks++ < allowed }, refusedNote = "changed"))
        }
    }

    /** False only when the transport asks, right before it starts the write: the last moment the app can lock. */
    private val lockedAtTheWrite = { Throwable().stackTrace.none { it.className.endsWith(".WritePermit") } }

    private fun refused(box: String = this.box, then: (SuccessiveCardAnswerTest.Fixture) -> Unit = {},
                        send: (SuccessiveCardAnswerTest.Fixture, com.billmongan.herdrdroid.herdr.Pane) -> Unit) = chatDirect(box) { f ->
        rule.runOnUiThread { f.vm.setComposerDraft("p1", "Yesterday"); send(f, checkNotNull(f.vm.pane("p1"))) }
        then(f)
        f.drainWithTime { f.sent.isNotEmpty() || f.vm.composerDraft("p1") != "Yesterday" }
        assertEquals(emptyList<String>(), f.sent)
        assertEquals("Yesterday\nYes", f.vm.composerDraft("p1"))
        assertEquals(emptyList<AppViewModel.PendingSend>(), f.vm.pendingSends)
    }

    private fun locking(pane: com.billmongan.herdrdroid.herdr.Pane) =
        AppViewModel.BoundSend(pane, "Yes", admitted = lockedAtTheWrite, refusedNote = "locked")

    @Test fun aLockAtTheWriteStopsADirectSend() = refused { f, pane -> f.vm.sendMessage(pane, "Yes", bound = locking(pane)) }

    /** Force send immediately keeps its row when the app locks (2.2.19); the message box is left alone. */
    @Test fun aLockAtTheWriteStopsAForcedSend() = chatDirect { f ->
        rule.runOnUiThread {
            f.vm.setComposerDraft("p1", "Yesterday")
            val pane = checkNotNull(f.vm.pane("p1"))
            f.vm.set("pendingSends", listOf(AppViewModel.PendingSend(7L, "p1", "Yes", 0L, 0, undelivered = true, serverId = "fixture", bound = locking(pane))))
            f.vm.forceSendPending(7L)
        }
        f.drainWithTime { f.sent.isNotEmpty() || f.vm.pendingSends.any { it.held == "locked" } }
        assertEquals(emptyList<String>(), f.sent)
        assertEquals("Yesterday", f.vm.composerDraft("p1"))
        val row = f.vm.pendingSends.single()
        assertEquals("Yes" to true, row.text to row.canResend)
    }

    /** [AppViewModel.BoundSend.keepRow] (Force send): refused by its check, the message keeps its row, not sent, and can be tapped again. */
    @Test fun aForcedSendThatKeepsItsRowWaitsThereWhenTheAppLocks() = chatDirect { f ->
        var locked = true
        rule.runOnUiThread {
            val pane = checkNotNull(f.vm.pane("p1"))
            f.vm.setComposerDraft("p1", "half typed")
            f.vm.sendMessage(pane, "Yes", force = true, bound = AppViewModel.BoundSend(pane, "Yes",
                admitted = { !locked || lockedAtTheWrite() }, refusedNote = "locked", keepRow = true))
        }
        f.drainWithTime { f.sent.isNotEmpty() || f.vm.pendingSends.any { it.undelivered } }
        assertEquals(emptyList<String>(), f.sent)
        val row = f.vm.pendingSends.single()
        assertEquals("Yes" to "locked", row.text to row.held)
        assertEquals("half typed", f.vm.composerDraft("p1"))
        locked = false
        rule.runOnUiThread { f.vm.forceSendPending(row.id) }
        f.drainWithTime { f.sent.isNotEmpty() }
        assertEquals(1, f.sent.count { it.endsWith("Yes") })
    }

    /**
     * Another agent in the pane is not the lock: the text goes back to the message box even with
     * [AppViewModel.BoundSend.keepRow], whether the app's own read sees the change or only the check on the computer.
     */
    private fun agentLeaves(watch: (SuccessiveCardAnswerTest.Fixture, () -> Unit) -> Unit) = refused { f, pane ->
        watch(f) { f.terminal = "t2" }
        f.vm.sendMessage(pane, "Yes", force = true, bound = AppViewModel.BoundSend(pane, "Yes", admitted = { true }, refusedNote = "locked", keepRow = true))
    }

    @Test fun aForcedSendWhoseAgentLeftGoesBackToTheMessageBox() = agentLeaves { f, leave -> f.onPaneGet = leave }

    @Test fun aForcedSendWhoseAgentLeavesAtTheWriteGoesBackToTheMessageBox() = agentLeaves { f, leave -> f.beforeCheck = leave }

    /** Held behind a typed draft, then retried by itself once the box is empty. */
    @Test fun aLockAtTheWriteStopsAHeldRetry() = refused(box.replace("❯ ", "❯ half a line"), then = { f ->
        f.drainWithTime { f.vm.pendingSends.any { it.waiting } }
        f.frame = "● $ask\n\n$box"
    }) { f, pane -> f.vm.sendMessage(pane, "Yes", bound = locking(pane)) }

    /** One refused send puts its text back once, however often it is refused. */
    @Test fun aSendRefusedTwicePutsItsTextBackOnce() = refused { f, pane ->
        val bound = AppViewModel.BoundSend(pane, "Yes", admitted = { false }, refusedNote = "locked")
        f.vm.sendMessage(pane, "Yes", bound = bound)
        f.vm.sendMessage(pane, "Yes", bound = bound)
        f.drainWithTime { f.vm.pendingSends.isEmpty() }
    }

    private fun chatDirect(box: String = this.box, test: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", "● $ask\n\n$box")
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread { f.status(Status.IDLE); f.vm.holdReconnectForTest() }
            f.recordPrompts = true
            test(f)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
