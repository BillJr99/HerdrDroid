package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.LogQuestionState
import com.billmongan.herdrdroid.herdr.OmpAskWhole
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.QTab
import com.billmongan.herdrdroid.herdr.liveStep
import com.billmongan.herdrdroid.herdr.stepIdentity
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.StructuredOption
import com.billmongan.herdrdroid.herdr.StructuredQuestions
import com.billmongan.herdrdroid.herdr.activePiQuestion
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.PromptCard
import com.billmongan.herdrdroid.ui.PromptQuestion
import com.billmongan.herdrdroid.ui.TextQuestion
import com.billmongan.herdrdroid.ui.chatOwn
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
 * 2.3.7 slice 1: question cards built from Claude's AskUserQuestion and Oh My Pi's ask session log
 * records, with screen reading kept for highlight, verified key sending, and fallback.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class StructuredQuestions237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun setUp() {
        ShadowTrace.setEnabled(false)
        OmpAskWhole.clear()
        PromptMemo.clear()
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun tearDown() {
        OmpAskWhole.clear()
        PromptMemo.clear()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun res(path: String): String =
        checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()

    private fun <T> AppViewModel.putState(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<T>).value = value
    }

    private fun transcriptJson(vararg items: JSONObject): String =
        JSONObject()
            .put("ok", true)
            .put("cur", JSONObject().put("off", items.size))
            .put("reset", true)
            .put("items", JSONArray(items.toList()))
            .toString()

    private fun toolJson(key: String, id: String, name: String, input: String, state: String): JSONObject =
        JSONObject()
            .put("k", key)
            .put("t", "tool")
            .put("id", id)
            .put("name", name)
            .put("input", input)
            .put("state", state)

    private fun textJson(key: String, text: String): JSONObject =
        JSONObject().put("k", key).put("t", "text").put("text", text)

    private fun ompColorHtml(): String = JSONObject().put(
        "html",
        "<form><fieldset><legend>Which color?</legend>" +
            "<label><input type=\"radio\" name=\"c\">Red</label>" +
            "<label><input type=\"radio\" name=\"c\">Green</label>" +
            "<label><input type=\"radio\" name=\"c\">Blue</label>" +
            "</fieldset></form>",
    ).toString()

    private fun ompColorJson(): String = JSONObject().put(
        "questions",
        JSONArray().put(
            JSONObject()
                .put("question", "Which color?")
                .put("multi", false)
                .put(
                    "options",
                    JSONArray()
                        .put(JSONObject().put("label", "Red").put("description", "Warm alert tint from log."))
                        .put(JSONObject().put("label", "Green").put("description", "Calm success tint from log."))
                        .put(JSONObject().put("label", "Blue").put("description", "Default theme tint from log.")),
                ),
        ),
    ).toString()

    private fun claudeAskJson(
        question: String,
        options: List<Pair<String, String>>,
        header: String = "Choice",
        multi: Boolean = false,
    ): String = JSONObject().put(
        "questions",
        JSONArray().put(
            JSONObject()
                .put("question", question)
                .put("header", header)
                .put("multiSelect", multi)
                .put(
                    "options",
                    JSONArray(options.map { (label, desc) ->
                        JSONObject().put("label", label).put("description", desc)
                    }),
                ),
        ),
    ).toString()

    private fun withFixture(agent: String, frame: String, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.body()
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.loadLiveLog(vararg items: JSONObject) {
        logRead = { transcriptJson(*items) }
        runBlocking { vm.readTranscript("p1") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(TranscriptMode.ON, vm.transcriptState)
        assertFalse(vm.transcriptSaved)
    }

    private fun hasDisplayedText(text: String): Boolean =
        rule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    /** Point 1: one small type holds question, options with notes, multi or single, answered or open, and call id. */
    @Test fun point1StructuredQuestionModelParsesClaudeAndOmpCalls() {
        val claudeSingle = checkNotNull(StructuredQuestions.parseClaude("toolu_1", res("asklog/q1-basic.json"), open = true))
        assertEquals("toolu_1", claudeSingle.callId)
        assertEquals("Which color should the status badge use?", claudeSingle.question)
        assertFalse(claudeSingle.multi)
        assertTrue(claudeSingle.open)
        assertEquals(
            listOf(
                StructuredOption("Blue (Recommended)", "Matches the existing theme."),
                StructuredOption("Green", "Signals success more strongly."),
                StructuredOption("Orange", "Stands out on dark backgrounds."),
            ),
            claudeSingle.options,
        )

        val claudeMulti = checkNotNull(StructuredQuestions.parseClaude("toolu_2", res("asklog/q1-multi.json"), open = false))
        assertEquals("toolu_2", claudeMulti.callId)
        assertTrue(claudeMulti.multi)
        assertFalse(claudeMulti.open)

        val ompHtml = checkNotNull(StructuredQuestions.parseOmp("call_html", ompColorHtml(), open = true))
        assertEquals("call_html", ompHtml.callId)
        assertEquals("Which color?", ompHtml.question)
        assertFalse(ompHtml.multi)
        assertTrue(ompHtml.open)
        assertEquals(listOf("Red", "Green", "Blue"), ompHtml.options.map { it.label })

        val ompJson = checkNotNull(StructuredQuestions.parseOmp("call_json", ompColorJson(), open = false))
        assertEquals("call_json", ompJson.callId)
        assertFalse(ompJson.open)
        assertEquals("Warm alert tint from log.", ompJson.options[0].note)

        val stateOpen = StructuredQuestions.fromItems(
            "claude",
            listOf(ToolItem("k1", "toolu_1", "AskUserQuestion", "AskUserQuestion", "other", res("asklog/q1-basic.json"), null, null, null, ToolState.RUNNING)),
        )
        assertTrue(stateOpen is LogQuestionState.Open)
        assertEquals("toolu_1", (stateOpen as LogQuestionState.Open).question.callId)

        val stateAnswered = StructuredQuestions.fromItems(
            "omp",
            listOf(ToolItem("k2", "call_html", "ask", "ask", "other", ompColorHtml(), null, null, "Red", ToolState.OK)),
        )
        assertTrue(stateAnswered is LogQuestionState.Clear)
        assertEquals("call_html", (stateAnswered as LogQuestionState.Clear).lastAnswered?.callId)
        assertEquals(false, stateAnswered.lastAnswered?.open)
    }

    /** Point 2 (Claude) + H1: open AskUserQuestion keeps Prompt equal to screen parse while UI draws full log words and notes. */
    @Test fun point2ClaudeOpenLogSuppliesWordsAndNotesOverScreen() {
        val screen = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("Matches the existing theme.", "")
            .replace("Signals success more strongly.", "")
            .replace("Stands out on dark backgrounds.", "")
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", screen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_color_1", "AskUserQuestion", askJson, "run"))
            readSelectedPane()
            val plain = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "claude")).forCard()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertEquals("Prompt identity must match plain detectPrompt", plain, card)
            assertEquals("1", card.selected)
            rule.setContent {
                Column {
                    PromptQuestion(card, agent = "Claude")
                    PromptCard(card, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
                }
            }
            rule.waitForIdle()
            assertTrue("Logged question must be drawn", hasDisplayedText("Which color should the status badge use?"))
            assertTrue("Logged option note 1 must be drawn", hasDisplayedText("Matches the existing theme."))
            assertTrue("Logged option note 2 must be drawn", hasDisplayedText("Signals success more strongly."))
            assertTrue("Logged option note 3 must be drawn", hasDisplayedText("Stands out on dark backgrounds."))
        }
    }

    /** Point 2 (Oh My Pi) + H1: open ask call keeps Prompt equal to screen parse while UI draws full log words and notes. */
    @Test fun point2OmpOpenLogSuppliesWordsAndNotesOverScreen() {
        val screen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", screen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "call_omp_1", "ask", ompColorJson(), "run"))
            readSelectedPane()
            val plain = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "omp")).forCard()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertEquals("Prompt identity must match plain detectPrompt", plain, card)
            assertEquals("1", card.selected)
            rule.setContent {
                Column {
                    PromptQuestion(card, agent = "Oh My Pi")
                    PromptCard(card, agent = "Oh My Pi", onChoice = {}, onKey = {}, onTypeAnswer = {})
                }
            }
            rule.waitForIdle()
            assertTrue("Logged Oh My Pi question must be drawn", hasDisplayedText("Which color?"))
            assertTrue("Logged Oh My Pi note 1 must be drawn", hasDisplayedText("Warm alert tint from log."))
            assertTrue("Logged Oh My Pi note 2 must be drawn", hasDisplayedText("Calm success tint from log."))
            assertTrue("Logged Oh My Pi note 3 must be drawn", hasDisplayedText("Default theme tint from log."))
        }
    }

    /** Point 3: open call in log while screen is unreadable for a moment keeps the card with options and Checking badge. */
    @Test fun point3OpenLogWithUnreadableScreenShowsCheckingCard() {
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", "") {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_check_1", "AskUserQuestion", askJson, "run"))
            rule.runOnUiThread { vm.putState("paneReadProblem", "timed out after 3 s") }
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.waitForIdle()
            assertTrue(
                "Checking badge must be shown while screen is unreadable",
                rule.onAllNodesWithTag("card-checking", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue("Logged question must stay shown", hasDisplayedText("Which color should the status badge use?"))
            assertTrue("Logged option label must stay shown", hasDisplayedText("Blue"))
            assertTrue("Logged option note must stay shown", hasDisplayedText("Matches the existing theme."))
            assertTrue("Logged second option must stay shown", hasDisplayedText("Green"))
        }
    }

    /** Point 3 (Oh My Pi): open ask call in log while screen is unreadable keeps Checking card with options. */
    @Test fun point3OmpOpenLogWithUnreadableScreenShowsCheckingCard() {
        withFixture("omp", "") {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "call_check_1", "ask", ompColorJson(), "run"))
            rule.runOnUiThread { vm.putState("paneReadProblem", "timed out after 3 s") }
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.waitForIdle()
            assertTrue(
                "Checking badge must be shown for Oh My Pi while screen is unreadable",
                rule.onAllNodesWithTag("card-checking", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue("Logged Oh My Pi question must stay shown", hasDisplayedText("Which color?"))
            assertTrue("Logged Oh My Pi option must stay shown", hasDisplayedText("Red"))
        }
    }

    /** Point 4: answered call in log suppresses stale screen card when pane is not blocked. */
    @Test fun point4AnsweredLogSuppressesStaleScreenCard() {
        val claudeScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", claudeScreen) {
            status(Status.IDLE)
            loadLiveLog(toolJson("k1", "toolu_done_1", "AskUserQuestion", askJson, "ok"))
            readSelectedPane()
            assertNull("answered Claude AskUserQuestion must show no card when unblocked", vm.cardParse("p1", vm.paneText))
        }

        val ompScreen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", ompScreen) {
            status(Status.IDLE)
            loadLiveLog(toolJson("k1", "call_done_1", "ask", ompColorHtml(), "ok"))
            readSelectedPane()
            assertNull("answered Oh My Pi ask must show no card when unblocked", vm.cardParse("p1", vm.paneText))
        }
    }

    /**
     * Point 5: question-like text without a real dialog frame with readable log, no open call,
     * and agent not blocked produces no card; approvals, plain-message questions, and false-card
     * captures remain unchanged.
     */
    @Test fun point5UnblockedFalseQuestionSuppressedButApprovalsAndPlainTextUnchanged() {
        val plainQuestionLike = "Which option should I pick next?\n1. Alpha\n2. Beta\n"
        val syntheticCard = detectPrompt(plainQuestionLike, blocked = true, agent = "claude")
        assertNotNull("baseline fallback parser produces a card when blocked", syntheticCard)
        assertNull(
            "unblocked plain question-like text without a dialog frame must be dropped when log is Clear",
            StructuredQuestions.resolve(syntheticCard, LogQuestionState.Clear(null), "claude", blocked = false),
        )

        // Exception 1: real approval capture on Claude stays intact even with readable log and no open AskUserQuestion.
        val claudeApproval = res("claudecorpus/perm-bash/t1-60.visible.txt")
        withFixture("claude", claudeApproval) {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Running command next."))
            readSelectedPane()
            val approvalCard = vm.cardParse("p1", vm.paneText)
            assertNotNull("Claude approval card must remain intact", approvalCard)
            assertTrue("Claude approval keeps its choices", approvalCard!!.choices.isNotEmpty())
        }

        // Exception 2: question asked in a plain message stays intact.
        withFixture("claude", "● Which branch should I deploy?\n\n❯ ") {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Which branch should I deploy?"))
            val prose = TextQuestion.inLog(vm.liveItems, "claude")
            assertNotNull("plain-message question stays unchanged", prose)
        }

        // Real false-card captures stay without a card.
        val negInvalidTool = res("claudecorpus/neg-invalid-tool/t1-60.visible.txt")
        withFixture("claude", negInvalidTool) {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "The AskUserQuestion call failed validation."))
            readSelectedPane()
            assertNull("neg-invalid-tool capture stays without a card", vm.cardParse("p1", vm.paneText))
        }

        val ompAfterEsc = res("captures/hd2215-tall/omp/after-esc.visible.ansi")
        withFixture("omp", ompAfterEsc) {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Cancelled."))
            readSelectedPane()
            assertNull("omp after-esc capture stays without a card", vm.cardParse("p1", vm.paneText))
        }
    }

    /** Point 6: when the log is missing or unreadable, screen parsing works as today. */
    @Test fun point6MissingOrUnreadableLogFallsBackToScreen() {
        val claudeScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
        withFixture("claude", claudeScreen) {
            status(Status.NEEDS_YOU)
            logRead = { """{"ok":false,"why":"no log","items":[]}""" }
            runBlocking { vm.readTranscript("p1") }
            readSelectedPane()
            val card = vm.cardParse("p1", vm.paneText)
            assertNotNull("Claude falls back to screen when log is unreadable", card)
            assertTrue(card!!.choices.isNotEmpty())
        }

        val ompScreen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", ompScreen) {
            status(Status.NEEDS_YOU)
            logRead = { """{"ok":false,"why":"no log","items":[]}""" }
            runBlocking { vm.readTranscript("p1") }
            readSelectedPane()
            val card = vm.cardParse("p1", vm.paneText)
            assertNotNull("Oh My Pi falls back to screen when log is unreadable", card)
            assertTrue(card!!.choices.isNotEmpty())
        }
    }

    /** Point 7: no key goes out from log data alone; a fresh live screen read must prove the same question. */
    @Test fun point7NoKeySentFromLogAloneRequiresFreshMatchingScreen() {
        val askJson = res("asklog/q1-basic.json")
        val matchingScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
        val otherQuestionScreen = matchingScreen
            .replace("Which color should the status badge use?", "Which region should host the cache?")
            .replace("Blue (Recommended)", "East")
            .replace("Green", "West")
            .replace("Orange", "Central")
        val unrelatedScreen = "● Working on another task.\n\n❯ "
        withFixture("claude", unrelatedScreen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_guard_1", "AskUserQuestion", askJson, "run"))
            rule.runOnUiThread { vm.putState("paneReadProblem", "timed out") }
            val checkingCard = checkNotNull(vm.structuredCheckingCard("p1"))
            assertTrue(checkingCard.logChecking)
            sent.clear()
            answer(checkingCard, index = 0)
            assertTrue("0 keys may be sent from log Checking card when live screen has no question: $sent", sent.isEmpty())

            // A different live question on screen still blocks any key from the log Checking card.
            frame = otherQuestionScreen
            answer(checkingCard, index = 0)
            assertTrue("0 keys may be sent from log Checking card when live screen shows another question: $sent", sent.isEmpty())

            // Once the live screen shows the matching question, a fresh read verifies it and sends the answer.
            frame = matchingScreen
            afterSend = "● Answered Claude's questions:\n  ⎿  · Which color should the status badge use? → Blue (Recommended)\n\n❯ "
            rule.runOnUiThread { vm.putState("paneReadProblem", null) }
            readSelectedPane()
            val liveCard = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertFalse(liveCard.logChecking)
            vm.answerChoice("p1", liveCard, liveCard.choices[0], target = checkNotNull(vm.cardTarget("p1")))
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("live matching screen allows verified key send", listOf("enter"), sent)
        }
    }

    /** H1: log words stay a display layer off Prompt's constructor so Prompt equals plain detectPrompt and fits fresh reads. */
    @Test fun h1OpenLogKeepsPromptEqualToPlainDetectPromptAndShowsFullWordsInUi() {
        val screen = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("Blue (Recommended)", "Blue (Rec…")
            .replace("Matches the existing theme.", "")
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", screen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_h1", "AskUserQuestion", askJson, "run"))
            readSelectedPane()
            val plain = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "claude")).forCard()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertEquals("card must equal plain detectPrompt so comparisons never drift", plain, card)
            assertEquals("screen choice label stays on Prompt", "Blue (Rec…", card.choices[0].label)
            assertTrue("cardAnswerStillFits must accept plain detectPrompt", cardAnswerStillFits(card, plain))
            rule.setContent {
                Column {
                    PromptQuestion(card, agent = "Claude")
                    PromptCard(card, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
                }
            }
            rule.waitForIdle()
            assertTrue("UI shows full label from log", hasDisplayedText("Blue (Recommended)"))
            assertTrue("UI shows note from log", hasDisplayedText("Matches the existing theme."))
        }
    }

    /** H2 (equal row counts): two cut rows with the same prefix match by position, never putting option 1 on row 2. */
    @Test fun h2EqualRowCountCutLabelsMatchByPosition() {
        val equalScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("Which color should the status badge use?", "Which path should the build use?")
            .replace("Blue (Recommended)", "Use the new…")
            .replace("Matches the existing theme.", "")
            .replace("Green", "Use the new…")
            .replace("Signals success more strongly.", "")
            .replace("Orange", "Keep legacy")
            .replace("Stands out on dark backgrounds.", "")
        val threeOptLog = claudeAskJson(
            "Which path should the build use?",
            listOf(
                "Use the new cache" to "Reuses local build output.",
                "Use the new queue" to "Runs jobs in parallel.",
                "Keep legacy" to "No change.",
            ),
        )
        val equalCard = checkNotNull(detectPrompt(equalScreen, blocked = true, agent = "claude")).forCard()
        val equalQ = checkNotNull(StructuredQuestions.parseClaude("toolu_h2a", threeOptLog, open = true))
        val equalApplied = StructuredQuestions.applyOpen(equalCard, equalQ, "claude")
        rule.setContent {
            PromptCard(equalApplied, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
        }
        rule.waitForIdle()
        assertTrue("row 1 gets first option by position", hasDisplayedText("Use the new cache"))
        assertTrue("row 2 gets second option by position, not duplicate first", hasDisplayedText("Use the new queue"))
        assertTrue("row 3 gets third option", hasDisplayedText("Keep legacy"))
    }

    /** H2 (unequal row counts): an ambiguous cut row keeps its screen label while an unambiguous row gets its log label. */
    @Test fun h2UnequalRowCountAmbiguousCutLabelKeepsScreenText() {
        val twoRowScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("Which color should the status badge use?", "Which path should the build use?")
            .replace("Blue (Recommended)", "Use the new…")
            .replace("Matches the existing theme.", "")
            .replace("  2. Green\n     Signals success more strongly.\n", "")
            .replace("  3. Orange", "  2. Keep legacy")
            .replace("Stands out on dark backgrounds.", "")
            .replace("  4. Type something.", "  3. Type something.")
            .replace("  5. Chat about this", "  4. Chat about this")
        val threeOptLog = claudeAskJson(
            "Which path should the build use?",
            listOf(
                "Use the new cache" to "Reuses local build output.",
                "Use the new queue" to "Runs jobs in parallel.",
                "Keep legacy" to "No change.",
            ),
        )
        val unequalCard = checkNotNull(detectPrompt(twoRowScreen, blocked = true, agent = "claude")).forCard()
        val equalQ = checkNotNull(StructuredQuestions.parseClaude("toolu_h2b", threeOptLog, open = true))
        val unequalApplied = StructuredQuestions.applyOpen(unequalCard, equalQ, "claude")
        rule.setContent {
            PromptCard(unequalApplied, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
        }
        rule.waitForIdle()
        assertFalse("ambiguous cut row must not guess first matching option", hasDisplayedText("Use the new cache"))
        assertFalse("ambiguous cut row must not guess second matching option", hasDisplayedText("Use the new queue"))
        assertTrue("ambiguous cut row keeps screen label", hasDisplayedText("Use the new…"))
        assertTrue("unambiguous row still gets log note", hasDisplayedText("No change."))
    }

    /** H3: Clear(answered) drops only when NOT blocked AND question words are equal; options alone never drop a card. */
    @Test fun h3AnsweredLogDropsOnlyWhenNotBlockedAndQuestionWordsEqual() {
        val deployScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("Which color should the status badge use?", "Deploy build now?")
            .replace("Blue (Recommended)", "Yes")
            .replace("Green", "Later")
            .replace("Orange", "Cancel")
        val restartScreen = deployScreen.replace("Deploy build now?", "Restart worker now?")
        val answeredDeploy = checkNotNull(
            StructuredQuestions.parseClaude(
                "toolu_h3",
                claudeAskJson("Deploy build now?", listOf("Yes" to "Proceed", "Later" to "Defer", "Cancel" to "Stop")),
                open = false,
            ),
        )

        val deployCard = checkNotNull(detectPrompt(deployScreen, blocked = true, agent = "claude")).forCard()
        assertNotNull(
            "Clear(answered) must NOT drop a card when pane is blocked (NEEDS_YOU)",
            StructuredQuestions.resolve(deployCard, LogQuestionState.Clear(answeredDeploy), "claude", blocked = true),
        )

        val restartCard = checkNotNull(detectPrompt(restartScreen, blocked = false, agent = "claude")).forCard()
        assertNotNull(
            "Clear(answered) must NOT drop a different question that shares the same options",
            StructuredQuestions.resolve(restartCard, LogQuestionState.Clear(answeredDeploy), "claude", blocked = false),
        )

        val staleDeployCard = checkNotNull(detectPrompt(deployScreen, blocked = false, agent = "claude")).forCard()
        assertNull(
            "Clear(answered) drops the stale card when unblocked AND question words match",
            StructuredQuestions.resolve(staleDeployCard, LogQuestionState.Clear(answeredDeploy), "claude", blocked = false),
        )
    }

    /** H4: Clear(null) keeps every real dialog (card: options) in the supported agents’ screens and keeps card: none as null. */
    @Test fun h4ClearNotBlockedKeepsEveryRealDialogInScreensCorpusAndDropsPlainText() {
        val root = File(checkNotNull(javaClass.classLoader?.getResource("screens")) { "missing screens dir" }.toURI())
        var checkedOptionsFalse = 0
        var checkedOptionsTrue = 0
        var checkedNone = 0
        val failures = mutableListOf<String>()
        for (agent in listOf("claude", "omp", "pi", "codex", "opencode")) {
            val dir = File(root, agent)
            assertTrue("missing screens/$agent", dir.isDirectory)
            dir.walkTopDown().filter { it.isFile && it.name.endsWith(".expect") }.sortedBy { it.path }.forEach { expectFile ->
                val txtFile = File(expectFile.path.removeSuffix(".expect") + ".txt")
                if (!txtFile.isFile) return@forEach
                val meta = expectFile.readLines().mapNotNull { l ->
                    l.split(": ", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() }
                }.toMap()
                val want = meta["card"] ?: return@forEach
                val blocked = meta["blocked"] == "true"
                val text = txtFile.readText()
                val parsed = if (agent == "pi") {
                    activePiQuestion(text, null) ?: detectPrompt(text, blocked, "pi")
                } else {
                    detectPrompt(text, blocked, agent)
                }?.forCard()
                val resolved = StructuredQuestions.resolve(parsed, LogQuestionState.Clear(null), agent, blocked)
                val rel = txtFile.relativeTo(root).path
                when (want) {
                    "options" -> {
                        if (blocked) checkedOptionsTrue++ else checkedOptionsFalse++
                        if (parsed != null && resolved == null) {
                            failures += "$rel (blocked=$blocked): resolve(Clear(null)) dropped real dialog"
                        }
                    }
                    "none" -> {
                        checkedNone++
                        if (resolved != null) {
                            failures += "$rel (blocked=$blocked): card: none became non-null (${resolved.question})"
                        }
                    }
                }
            }
        }
        assertTrue("expected at least 60 blocked=false card:options fixtures, saw $checkedOptionsFalse", checkedOptionsFalse >= 60)
        assertTrue("expected blocked=true fixtures", checkedOptionsTrue > 0)
        assertTrue("expected card:none fixtures", checkedNone > 0)
        if (failures.isNotEmpty()) fail("${failures.size} H4 failure(s):\n" + failures.joinToString("\n"))
    }

    /** H5: with log Open and cut labels, Claude tap, Oh My Pi tap, TickQueue 3-tick+Submit, and Waiting on you count all succeed. */
    @Test fun h5OpenLogCutLabelsSendConfirmedClaudeOmpTickQueueAndCountOnce() {
        // 1. Claude: log Open, cut label on screen, tap option 2 -> sends down + enter and confirms.
        val claudeCut = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("  2. Green", "  2. Gr…")
            .replace("Signals success more strongly.", "")
        val claudeCutMoved = claudeCut
            .replace("❯ 1. Blue (Recommended)", "  1. Blue (Recommended)")
            .replace("  2. Gr…", "❯ 2. Gr…")
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", claudeCut) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_h5c", "AskUserQuestion", askJson, "run"))
            readSelectedPane()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            // Waiting on you + Chat count once and share the same Prompt identity.
            runBlocking { vm.questionsFeed.refreshNow() }
            assertEquals("openQuestionCount must be 1, not double-counted", 1, vm.openQuestionCount())
            val own = checkNotNull(vm.chatOwn(checkNotNull(vm.pane("p1")), null))
            assertEquals("Waiting on you outside own chat must be 0", 0, vm.waitingCount(own))
            assertEquals("Waiting on you entry prompt matches Chat card", card, vm.questionsFeed.entries.single().prompt)

            afterKeys = { keys ->
                when {
                    "enter" in keys -> "● Answered Claude's questions:\n  ⎿  · Which color should the status badge use? → Gr…\n\n❯ "
                    keys == "down" -> claudeCutMoved
                    else -> null
                }
            }
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.cardTarget("p1")), onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("Claude answer with Open log and cut label must be confirmed (notice=${vm.notice})", delivered)
            assertEquals(listOf("down", "enter"), sent.flatMap { it.split(" ") })
        }

        // 2. Oh My Pi: log Open, cut label on screen, tap option 2 -> sends down + enter and confirms.
        val ompCut = res("captures/hd2215/omp/30-narrow-question.txt").replace("│   ○ Green ", "│   ○ Gr…   ")
        val ompCutMoved = ompCut.replace("│ ❯ ◉ Red ", "│   ○ Red ").replace("│   ○ Gr…   ", "│ ❯ ◉ Gr…   ")
        withFixture("omp", ompCut) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "call_h5o", "ask", ompColorJson(), "run"))
            readSelectedPane()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            afterKeys = { keys ->
                when {
                    "enter" in keys -> "● Done.\n\n❯ "
                    keys == "down" -> ompCutMoved
                    else -> null
                }
            }
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.cardTarget("p1")), onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("Oh My Pi answer with Open log and cut label must be confirmed (notice=${vm.notice})", delivered)
            assertEquals(listOf("down", "enter"), sent.flatMap { it.split(" ") })
        }

        // 3. Claude multi-select: log Open, cut labels, three ticks + Submit through TickQueue.
        val raw0 = stripAnsi(res("captures/lone236/multi-0.ansi"))
            .replace("Tomatoes by the south wall", "Tomatoes by the…")
            .replace("Pumpkins near the gate", "Pumpkins near…")
        val multiReceipt = "● Answered Claude's questions:\n" +
            "  ⎿  · Row 12: the seed list names four beds, but only two have been watered this week and " +
            "the hose reaches three of them. Which beds should be planted tomorrow? → " +
            "Tomatoes by the…, Beans, Pumpkins near…\n\n❯ "
        val multiLog = claudeAskJson(
            "Row 12: the seed list names four beds, but only two have been watered this week and the hose reaches three of them. Which beds should be planted tomorrow?",
            listOf(
                "Tomatoes by the south wall" to "Needs the most sun.",
                "Beans" to "Quick to plant.",
                "Pumpkins near the gate" to "They spread.",
                "None" to "Plant none of these beds tomorrow.",
            ),
            header = "Garden",
            multi = true,
        )
        fun multiFrame(focus: Int, ticked: Set<Int>): String {
            var screen = raw0.replace("❯ 1.", "  1.")
            for (row in ticked) screen = screen.replace("$row. [ ]", "$row. [✔]")
            return when (focus) {
                6 -> screen.replace("       Submit", "  ❯    Submit").replace("space to toggle", "enter to confirm")
                5 -> screen.replace("    5.", "  ❯ 5.").replace("space to toggle", "enter to confirm · ctrl+g to edit in Vim")
                else -> screen.replace("    $focus.", "  ❯ $focus.")
            }
        }
        withFixture("claude", raw0) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_h5m", "AskUserQuestion", multiLog, "run"))
            readSelectedPane()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertTrue("multi-select card expected", card.multi && card.claudeCheckboxAction != null)
            var focus = 1
            val ticked = mutableSetOf<Int>()
            afterKeys = { keys ->
                when (keys) {
                    "space" -> ticked.add(focus)
                    "enter" -> Unit
                    else -> focus += keys.split(" ").fold(0) { n, key -> n + if (key == "down") 1 else -1 }
                }
                if (keys == "enter") multiReceipt else multiFrame(focus, ticked)
            }
            val pane = checkNotNull(vm.pane("p1"))
            for (row in card.choices.take(3) + checkNotNull(card.claudeCheckboxAction)) {
                vm.giveCardAnswer("p1", pane, card, AnswerAct.Pick(row), row.label)
            }
            val queue = vm.tickCards.values.single()
            drainWithTime { queue.display.sending.isEmpty() }
            assertNull("TickQueue must finish with no failure note: ${queue.display.note}", queue.display.note)
            assertEquals("all 3 checkboxes must be ticked before submit", setOf(1, 2, 3), ticked)
            assertEquals(listOf("space", "down", "space", "down", "space", "down down down", "enter"), sent)
        }
    }

    @Test fun codexConfirmationSurvivesLaterWorkButNeverSendsFromTheLog() {
        val input = """{"questions":[{"title":"Use the selected folder?","options":["Yes","Choose another","Skip"]}]}"""
        withFixture("codex", "• Working on another step") {
            status(Status.WORKING)
            val ask = toolJson("k1", "ask1", "request_user_input_async", input, "ok")
            loadLiveLog(ask, textJson("t2", "Checking local files."))
            val card = checkNotNull(vm.structuredCheckingCard("p1"))
            assertTrue(card.logChecking)
            assertEquals("Use the selected folder?", card.question)
            assertEquals(listOf("Yes", "Choose another", "Skip"), card.choices.map { it.label })
            assertTrue(com.billmongan.herdrdroid.ui.QuestionAutoRead.wanted(card))
            sent.clear()
            answer(card, index = 0)
            assertTrue(sent.isEmpty())
            status(Status.IDLE)
            assertNull(vm.structuredCheckingCard("p1"))
            status(Status.WORKING)
            loadLiveLog(ask, JSONObject().put("k", "t3").put("t", "user").put("text", "Yes"))
            assertNull(vm.structuredCheckingCard("p1"))
        }
    }

    /** M1: structuredCheckingCard ignores an abandoned RUNNING call when pane is not NEEDS_YOU and call is not last item. */
    @Test fun m1CheckingCardIgnoresAbandonedRunningCallFromKilledSession() {
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", "") {
            status(Status.IDLE)
            loadLiveLog(
                toolJson("k1", "toolu_abandoned", "AskUserQuestion", askJson, "run"),
                textJson("t2", "Session interrupted."),
            )
            assertNull(
                "abandoned RUNNING call followed by later items must not show Checking card when IDLE",
                vm.structuredCheckingCard("p1"),
            )

            // When the RUNNING call IS the last item of the session, Checking card is allowed.
            loadLiveLog(toolJson("k2", "toolu_trailing", "AskUserQuestion", askJson, "run"))
            assertNotNull(
                "trailing RUNNING call at session end shows Checking card",
                vm.structuredCheckingCard("p1"),
            )
        }
    }

    /** M2: multi-step open call must not show step 1 options as a Checking card when screen is unreadable. */
    @Test fun m2CheckingCardDoesNotShowStepOneForMultiStepQuestion() {
        val twoStepJson = JSONObject().put(
            "questions",
            JSONArray()
                .put(
                    JSONObject()
                        .put("header", "Color")
                        .put("question", "Which color?")
                        .put("multiSelect", false)
                        .put("options", JSONArray().put(JSONObject().put("label", "Blue")).put(JSONObject().put("label", "Green"))),
                )
                .put(
                    JSONObject()
                        .put("header", "Size")
                        .put("question", "Which size?")
                        .put("multiSelect", false)
                        .put("options", JSONArray().put(JSONObject().put("label", "Small")).put(JSONObject().put("label", "Large"))),
                ),
        ).toString()
        withFixture("claude", "") {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_m2", "AskUserQuestion", twoStepJson, "run"))
            rule.runOnUiThread { vm.putState("paneReadProblem", "timed out after 3 s") }
            val checking = vm.structuredCheckingCard("p1")
            assertTrue(
                "multi-step Checking card must either fall back to unread card (null) or show no step-1 option rows",
                checking == null || checking.choices.isEmpty(),
            )
        }
    }

    // 2.3.10: a later step can be drafted locally, but only its exact verified identity may send.

    private fun identicalStepsJson(): String = JSONObject().put(
        "questions",
        JSONArray()
            .put(stepJson("Color"))
            .put(stepJson("Size")),
    ).toString()

    private fun stepJson(header: String): JSONObject = JSONObject()
        .put("header", header)
        .put("question", "Same?")
        .put("multiSelect", false)
        .put("options", JSONArray().put(JSONObject().put("label", "A")).put(JSONObject().put("label", "B")))

    private fun livePrompt(tab: Int, marked: Boolean = true): Prompt {
        val tabs = if (marked) listOf(QTab("Color", false, tab == 0), QTab("Size", false, tab == 1))
        else listOf(QTab("Color", false, false), QTab("Size", false, false))
        return Prompt(question = "Same?", choices = listOf(Choice("A", "1", pressEnter = false), Choice("B", "2", pressEnter = false)),
            selected = "1", parts = QuestionParts(tabs, emptyList()), claudeAsk = true)
    }

    @Test fun duplicateStepWordingUsesTheMarkedLiveTabNotTheFirstMatch() {
        val q = checkNotNull(StructuredQuestions.parseClaude("call-1", identicalStepsJson(), open = true))
            .copy(realCallId = true)
        assertEquals(0, q.liveStep(livePrompt(0)))
        assertEquals(1, q.liveStep(livePrompt(1)))
        assertNull("two identical steps with no marked tab are ambiguous", q.liveStep(livePrompt(0, marked = false)))
    }

    @Test fun fallbackCallIdAndBlankSessionCannotHoldADraft() {
        val pane = com.billmongan.herdrdroid.herdr.Pane(
            "p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", sessionId = "session-1",
        )
        val q = checkNotNull(StructuredQuestions.parseClaude("call-1", identicalStepsJson(), open = true))
        assertNull(q.copy(realCallId = false).stepIdentity("s", pane, 0))
        assertNull(q.stepIdentity("s", pane.copy(sessionId = ""), 0))
        assertEquals("session-1", checkNotNull(q.copy(realCallId = true).stepIdentity("s", pane, 0)).session)
    }

    @Test fun replacementCallOrSessionChangesTheIdentity() {
        val first = checkNotNull(StructuredQuestions.parseClaude("call-1", identicalStepsJson(), open = true)).copy(realCallId = true)
        val second = checkNotNull(StructuredQuestions.parseClaude("call-2", identicalStepsJson(), open = true)).copy(realCallId = true)
        val pane = com.billmongan.herdrdroid.herdr.Pane(
            "p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", sessionId = "session-1",
        )
        assertNotEquals(first.stepIdentity("s", pane, 1), second.stepIdentity("s", pane, 1))
        assertNotEquals(
            first.stepIdentity("s", pane, 1),
            first.stepIdentity("s", pane.copy(sessionId = "session-2"), 1),
        )
        assertEquals("server is part of the identity", "s", checkNotNull(first.stepIdentity("s", pane, 1)).server)
    }

    @Test fun draftsOnlySendForTheMatchingLiveStepAndClearOnReplacement() {
        withFixture("claude", "") {
            status(Status.NEEDS_YOU, sessionId = "session-1")
            loadLiveLog(toolJson("k1", "call-1", "AskUserQuestion", identicalStepsJson(), "run"))
            val id0 = checkNotNull(vm.structuredStepIdentity("fixture", "p1", livePrompt(0)))
            val id1 = checkNotNull(vm.structuredStepIdentity("fixture", "p1", livePrompt(1)))
            assertEquals(0, id0.step)
            assertEquals(1, id1.step)
            vm.saveStructuredStepDraft(id1, Choice("A", "1", pressEnter = false))
            assertFalse("a future step cannot be sent while step 0 is live",
                vm.sendStructuredStepDraft("fixture", "p1", id1, livePrompt(0), null) {})
            assertEquals(id1, vm.structuredStepDrafts[id1]?.identity)
            loadLiveLog(toolJson("k2", "call-2", "AskUserQuestion", identicalStepsJson(), "run"))
            vm.pruneStructuredStepDrafts("fixture", "p1")
            val rows = vm.structuredStepDraftRows("fixture", "p1", livePrompt(1))
            assertEquals(2, rows.size)
            assertNull("the replacement call drops the old draft", rows.single { it.identity.step == 1 }.draft)
            assertNull(vm.structuredStepDrafts[id1])
        }
    }

    @Test fun aRejectedSendKeepsTheDraftForAnotherTry() {
        withFixture("claude", "") {
            status(Status.NEEDS_YOU, sessionId = "session-1")
            loadLiveLog(toolJson("k1", "call-1", "AskUserQuestion", identicalStepsJson(), "run"))
            val live = livePrompt(1)
            val id = checkNotNull(vm.structuredStepIdentity("fixture", "p1", live))
            val draft = StructuredStepDraft(id, Choice("A", "1", pressEnter = false))
            vm.saveStructuredStepDraft(id, draft.choice)
            // An answer is already going, so giveAnswer refuses this one without sending.
            val old = HeldAnswer("fixture", requireNotNull(vm.pane("p1")), live, AnswerAct.Pick(draft.choice), draft.choice.label)
            old.phase = AnswerPhase.SENDING
            vm.heldAnswers["fixture" to "p1"] = old
            var why = ""
            assertTrue(vm.sendStructuredStepDraft("fixture", "p1", id, live, vm.cardTarget("p1")) { why = it })
            assertEquals(ANSWER_ALREADY_SENDING, why)
            assertEquals("the refused draft stays", draft, vm.structuredStepDrafts[id])
        }
    }

    @Test fun completionClearsOnlyTheDraftThatWasSentAndNeverANewerEdit() {
        withFixture("claude", "") {
            status(Status.NEEDS_YOU, sessionId = "session-1")
            loadLiveLog(toolJson("k1", "call-1", "AskUserQuestion", identicalStepsJson(), "run"))
            val live = livePrompt(1)
            val id = checkNotNull(vm.structuredStepIdentity("fixture", "p1", live))
            val first = StructuredStepDraft(id, Choice("A", "1", pressEnter = false))
            vm.saveStructuredStepDraft(id, first.choice)
            vm.completeStructuredStepDraft(id, first)
            assertNull(vm.structuredStepDrafts[id])
            val newer = StructuredStepDraft(id, Choice("B", "2", pressEnter = false))
            vm.saveStructuredStepDraft(id, newer.choice)
            vm.completeStructuredStepDraft(id, first)
            assertEquals("a newer edit of the same step survives", newer, vm.structuredStepDrafts[id])
        }
    }

    @Test fun aDraftForAnotherPaneOrServerIsNotSent() {
        withFixture("claude", "") {
            status(Status.NEEDS_YOU, sessionId = "session-1")
            loadLiveLog(toolJson("k1", "call-1", "AskUserQuestion", identicalStepsJson(), "run"))
            val live = livePrompt(1)
            val id = checkNotNull(vm.structuredStepIdentity("fixture", "p1", live))
            vm.saveStructuredStepDraft(id, Choice("A", "1", pressEnter = false))
            val right = checkNotNull(vm.cardTarget("p1"))
            var why = ""
            assertFalse(vm.sendStructuredStepDraft("fixture", "p1", id, live, right.copy(server = "other")) { why = it })
            assertTrue(why, why.contains("another pane or server"))
            assertNotNull("a refused target keeps the draft", vm.structuredStepDrafts[id])
        }
    }

    @Test fun blankSessionHasNoStepIdentity() {
        withFixture("claude", "") {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "call-1", "AskUserQuestion", identicalStepsJson(), "run"))
            assertNull(vm.structuredStepIdentity("fixture", "p1", livePrompt(1)))
            assertTrue(vm.structuredCallIdentities("fixture", "p1").isEmpty())
        }
    }
}
