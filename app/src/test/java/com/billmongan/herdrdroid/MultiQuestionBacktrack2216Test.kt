package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QTab
import com.billmongan.herdrdroid.herdr.QuestionPills
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.cardPrimaryChoice
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class MultiQuestionBacktrack2216Test {
    @Test fun submitReviewsMatchTheWorker() {
        val pane = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", terminalId = "t1")
        val cases = org.json.JSONArray(checkNotNull(javaClass.getResource("/submit-reviews-2322.json")).readText())
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val prompt = checkNotNull(detectPrompt(case.getString("screen"), true, "claude"))
            val advice = com.billmongan.herdrdroid.questions.adviceForPrompt("server", pane, prompt).single()
            assertEquals(case.getString("question"), advice.question)
            assertEquals(listOf("Submit answers", "Cancel"), advice.options)
        }
    }

    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    internal fun twoQuestionScreen(
        tabIndex: Int,
        q1Done: Boolean,
        q2Done: Boolean,
        q1Selection: Int = 1,
        q2Selection: Int = 1,
        submitSelection: Int = 1,
        tallClipQ1: Boolean = false,
        clippedSubmit: Boolean = false,
    ): String {
        fun pill(title: String, done: Boolean, active: Boolean, submit: Boolean = false): String {
            val mark = when {
                submit -> "✔"
                done -> "☒"
                else -> "☐"
            }
            val label = "$mark $title"
            return if (active) "\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m $label \u001B[0m" else label
        }

        val tabs = "\u001B[0m←  ${pill("Storage", q1Done, tabIndex == 0)}  " +
            "${pill("Rollout", q2Done, tabIndex == 1)}  " +
            "${pill("Submit", false, tabIndex == 2, submit = true)}  →"

        val rule = "─".repeat(60)
        return when (tabIndex) {
            0 -> {
                fun opt(n: Int, title: String, note: String): List<String> {
                    val mark = if (q1Selection == n) "❯" else " "
                    return listOf("$mark $n. $title", "     $note")
                }
                val full = buildList {
                    add(rule)
                    add(tabs)
                    add("")
                    add("How should we store session state?")
                    add("")
                    addAll(opt(1, "SQLite", "Local file database on this host"))
                    addAll(opt(2, "Postgres", "Shared database with pooling"))
                    addAll(opt(3, "Redis", "In-memory store with snapshots"))
                    val m4 = if (q1Selection == 4) "❯" else " "
                    add("$m4 4. Type something.")
                    add("──────────────────────────────")
                    add("  5. Chat about this")
                    add("")
                    add("Enter to select · ↑/↓ to navigate · Esc to cancel")
                }
                if (tallClipQ1) full.drop(6).joinToString("\n") else full.joinToString("\n")
            }

            1 -> {
                fun opt(n: Int, title: String, note: String): List<String> {
                    val mark = if (q2Selection == n) "❯" else " "
                    return listOf("$mark $n. $title", "     $note")
                }
                buildList {
                    add(rule)
                    add(tabs)
                    add("")
                    add("How should the rollout run?")
                    add("")
                    addAll(opt(1, "Staged", "Canary first then full fleet"))
                    addAll(opt(2, "All at once", "Single batch across all hosts"))
                    add("  3. Type something.")
                    add("──────────────────────────────")
                    add("  4. Chat about this")
                    add("")
                    add("Enter to select · ↑/↓ to navigate · Esc to cancel")
                }.joinToString("\n")
            }

            else -> {
                val allDone = q1Done && q2Done
                val m1 = if (submitSelection == 1) "❯" else " "
                val m2 = if (submitSelection == 2) "❯" else " "
                buildList {
                    if (!clippedSubmit) {
                        add(rule)
                        add(tabs)
                        add("")
                        add("Review your answers")
                        add("")
                    } else {
                        add(" ● Storage")
                        add("   → SQLite")
                    }
                    if (!allDone) add("⚠ Some questions are unanswered")
                    else if (!clippedSubmit) {
                        add(" ● Storage")
                        add("   → SQLite")
                        add(" ● Rollout")
                        add("   → Staged")
                    }
                    if (!clippedSubmit) {
                        add("")
                        add("Ready to submit your answers?")
                        add("")
                    } else {
                        add("↑ 2 more lines")
                    }
                    add("$m1 1. Submit answers")
                    add("$m2 2. Cancel")
                }.joinToString("\n")
            }
        }
    }

    @Test fun unansweredSubmitIsBlockedAcrossQuestionsViewClippedSubmitAndChat() = fixture {
        // 1. Questions view: Q1 answered, Q2 unanswered, currently on Submit tab.
        val unansweredSubmit = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false)
        frame = unansweredSubmit
        recent = unansweredSubmit
        runBlocking { vm.questionsFeed.refreshNow() }

        val qEntry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, qEntry.state)
        val qPrompt = checkNotNull(qEntry.prompt)
        val submitChoice = qPrompt.choices.first { it.label.equals("Submit answers", true) }
        assertNotNull(
            "unanswered Submit answers must expose a card block reason",
            cardChoiceBlockedReason(qPrompt, submitChoice),
        )
        assertNotEquals(
            "unanswered Submit answers must not be highlighted as the primary blue action",
            submitChoice.label,
            cardPrimaryChoice(qPrompt)?.label,
        )

        var qFeedback: String? = null
        val target = qEntry.target as AppViewModel.CardTarget
        vm.answerChoice("p1", qPrompt, submitChoice, target = target, feedback = { qFeedback = it })
        settle()
        assertTrue("Questions view must never send keys for unanswered Submit answers", sent.isEmpty())
        assertEquals("Answer each question before submitting.", qFeedback)

        // 2. Clipped Submit screen (tabs scrolled off, banner visible): still blocked cleanly.
        val clippedSubmit = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false, clippedSubmit = true)
        frame = clippedSubmit
        recent = clippedSubmit
        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        val clippedPrompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        val clippedSubmitChoice = clippedPrompt.choices.first { it.label.equals("Submit answers", true) }
        assertNotNull(
            "clipped unanswered Submit answers must expose a card block reason",
            cardChoiceBlockedReason(clippedPrompt, clippedSubmitChoice),
        )
        assertNotEquals(
            "clipped unanswered Submit answers must not be the primary blue action",
            clippedSubmitChoice.label,
            cardPrimaryChoice(clippedPrompt)?.label,
        )
        var chatFeedback: String? = null
        vm.answerChoice("p1", clippedPrompt, clippedSubmitChoice, feedback = { chatFeedback = it })
        settle()
        assertTrue("clipped Submit must never send keys while unanswered", sent.isEmpty())
        assertEquals("Answer each question before submitting.", chatFeedback)

        // 3. Full Chat view with unanswered Q2: blocked.
        frame = unansweredSubmit
        recent = unansweredSubmit
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val unclippedPrompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        val unclippedSubmitChoice = unclippedPrompt.choices.first { it.label.equals("Submit answers", true) }
        chatFeedback = null
        vm.answerChoice("p1", unclippedPrompt, unclippedSubmitChoice, feedback = { chatFeedback = it })
        settle()
        assertTrue("Chat must never send keys while Q2 is unanswered", sent.isEmpty())
        assertEquals("Answer each question before submitting.", chatFeedback)

        // 4. Both Q1 and Q2 answered: Submit answers becomes primary and submits.
        val readySubmit = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = true)
        frame = readySubmit
        recent = readySubmit
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val readyPrompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        val readyChoice = readyPrompt.choices.first { it.label.equals("Submit answers", true) }
        assertNull(cardChoiceBlockedReason(readyPrompt, readyChoice))
        assertEquals(readyChoice.label, cardPrimaryChoice(readyPrompt)?.label)
        vm.answerChoice("p1", readyPrompt, readyChoice)
        settle()
        assertEquals(listOf("enter"), sent)
    }

    @Test fun twoQuestionAskCanBacktrackFromSubmitToUnansweredQ2AndTallQ1AndReviseAnsweredQ1() = fixture {
        var tab = 2
        var q1Done = true
        var q2Done = false
        var q1Sel = 1
        var q2Sel = 1
        var q1Tall = false
        fun syncScreens() {
            val fullQ1 = twoQuestionScreen(0, q1Done, q2Done, q1Sel, q2Sel, tallClipQ1 = false)
            frame = twoQuestionScreen(tab, q1Done, q2Done, q1Sel, q2Sel, tallClipQ1 = q1Tall && tab == 0)
            recent = if (tab == 0) fullQ1 else frame
        }
        syncScreens()
        onSendKeys = {
            when (val k = sent.last()) {
                "left" -> { tab = (tab - 1).coerceAtLeast(0); syncScreens() }
                "left left" -> { tab = (tab - 2).coerceAtLeast(0); syncScreens() }
                "right" -> { tab = (tab + 1).coerceAtMost(2); syncScreens() }
                "enter" -> {
                    when (tab) {
                        0 -> { q1Done = true; tab = 1; syncScreens() }
                        1 -> { q2Done = true; tab = 2; syncScreens() }
                    }
                }
                "down enter" -> {
                    when (tab) {
                        0 -> { q1Done = true; q1Sel = 2; tab = 1; syncScreens() }
                        1 -> { q2Done = true; q2Sel = 2; tab = 2; syncScreens() }
                    }
                }
                else -> fail("Unexpected key sequence: $k")
            }
        }

        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        // Backtrack from Submit (tab 2) to unanswered Q2 ("Rollout", tab 1).
        val submitPrompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        vm.moveToQuestion(vm.cardTarget("p1"), submitPrompt, 1, "Rollout")
        settle()
        assertEquals(listOf("left"), sent)
        val q2Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertEquals("Rollout", q2Prompt.shownParts().tabs.single { it.current }.title)

        // Answer Q2 ("Staged"), advancing to Submit with both questions answered.
        vm.answerChoice("p1", q2Prompt, q2Prompt.choices[0])
        settle()
        assertEquals(listOf("left", "enter"), sent)
        val submitReady = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertTrue(submitReady.shownParts().tabs.all { it.submit || it.done })

        // Now backtrack from Submit (tab 2) back to tall Q1 ("Storage", tab 0) whose top is clipped in visible pane.
        q1Tall = true
        sent.clear()
        vm.notice = null
        vm.moveToQuestion(vm.cardTarget("p1"), submitReady, 0, "Storage")
        settle()
        assertEquals(listOf("left left"), sent)
        assertNull("backtracking to tall Q1 must not report a move refusal: ${vm.notice}", vm.notice)

        val q1Recovered = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertEquals("Storage", q1Recovered.shownParts().tabs.single { it.current }.title)
        assertEquals("Postgres", q1Recovered.choices[1].label)

        // Revise already-answered Q1 to choice 2 ("Postgres"). readClaudeStepAnswer must confirm the revision.
        sent.clear()
        var feedback: String? = null
        vm.answerChoice("p1", q1Recovered, q1Recovered.choices[1], feedback = { feedback = it })
        settle()
        assertEquals(listOf("down enter"), sent)
        assertNull("revising an already-answered Q1 must confirm cleanly: $feedback", feedback)
        assertEquals(1, tab)
        assertEquals(2, q1Sel)
    }

    @Test fun answeringTheLastQuestionLeavesTheReviewOpen() = fixture {
        var tab = 1
        var q2Done = false
        fun syncScreens() {
            frame = twoQuestionScreen(tab, true, q2Done)
            recent = frame
        }
        syncScreens()
        onSendKeys = { if (sent.size == 1) { tab = 2; q2Done = true; syncScreens() } }
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        val prompt = checkNotNull(entry.prompt)
        vm.giveAnswer(HeldAnswer(entry.source.serverId, entry.source.pane, prompt, AnswerAct.Pick(prompt.choices.first()), "Staged", fromQuestions = true))
        settle()
        runBlocking { vm.questionsFeed.refreshNow() }
        settle()
        val review = checkNotNull(vm.questionsFeed.entries.single().prompt)
        assertTrue(review.shownParts().tabs.any { it.submit && it.current })
        assertEquals(listOf("enter"), sent)
        val advice = com.billmongan.herdrdroid.questions.adviceForPrompt(entry.source.serverId, entry.source.pane, review).single()
        assertEquals(listOf("Submit answers", "Cancel"), advice.options)
        assertTrue(advice.question.contains("SQLite") && advice.question.contains("Staged"))
        val submit = review.choices.single { it.label == "Submit answers" }
        vm.giveAnswer(HeldAnswer(entry.source.serverId, entry.source.pane, review, AnswerAct.Pick(submit), submit.label, fromQuestions = true))
        settle()
        assertEquals(listOf("enter", "enter"), sent)
    }

    @Test fun questionsViewMoveToQuestionBacktracksAndRefreshesEntry() = fixture {
        var tab = 2
        val q1Done = true
        val q2Done = false
        fun syncScreens() {
            frame = twoQuestionScreen(tab, q1Done, q2Done)
            recent = frame
        }
        syncScreens()
        onSendKeys = {
            when (sent.last()) {
                "left" -> { tab = (tab - 1).coerceAtLeast(0); syncScreens() }
                "left left" -> { tab = (tab - 2).coerceAtLeast(0); syncScreens() }
            }
        }

        runBlocking { vm.questionsFeed.refreshNow() }
        val before = vm.questionsFeed.entries.single()
        val beforePrompt = checkNotNull(before.prompt)
        val beforeTarget = before.target as AppViewModel.CardTarget
        assertEquals("Submit", beforePrompt.shownParts().tabs.single { it.current }.title)

        vm.moveToQuestion(beforeTarget, beforePrompt, 0, "Storage")
        settle()
        assertEquals(listOf("left left"), sent)
        assertNull("moveToQuestion in Questions view must succeed: ${vm.notice}", vm.notice)

        runBlocking { vm.questionsFeed.refreshNow() }
        val after = vm.questionsFeed.entries.single()
        val afterPrompt = checkNotNull(after.prompt)
        assertEquals(
            "Questions feed entry must refresh to Q1 (Storage) after backtracking",
            "Storage",
            afterPrompt.shownParts().tabs.single { it.current }.title,
        )
        assertEquals("SQLite", afterPrompt.choices.first().label)
    }

    @Test fun questionPillsLandedWorksWhenQuestionUsesTextBlocksWithoutHeading() {
        val rawQ2 = twoQuestionScreen(tabIndex = 1, q1Done = true, q2Done = false)
        val plainQ2 = stripAnsi(rawQ2)
        val parsedQ2 = checkNotNull(detectPrompt(plainQ2, blocked = true, agent = "claude"))
        // Simulate parsed prompts that store the question stem in QKind.TEXT rather than QKind.HEADING.
        val textBlockQ2 = parsedQ2.copy(
            parts = parsedQ2.shownParts().copy(blocks = listOf(QBlock(QKind.TEXT, "How should the rollout run?"))),
        )
        assertTrue(textBlockQ2.shownParts().heading.isNullOrBlank())
        assertTrue(
            QuestionPills.landed(
                titles = listOf("Storage", "Rollout", "Submit"),
                to = 1,
                text = plainQ2,
                after = textBlockQ2,
                origin = "How should we store session state?",
                known = null,
            ),
        )
        assertTrue(
            QuestionPills.landed(
                titles = listOf("Storage", "Rollout", "Submit"),
                to = 1,
                text = plainQ2,
                after = textBlockQ2,
                origin = "Review your answers",
                known = "How should the rollout run?",
            ),
        )

        val rawSubmit = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false)
        val plainSubmit = stripAnsi(rawSubmit)
        val parsedSubmit = checkNotNull(detectPrompt(plainSubmit, blocked = true, agent = "claude"))
        val sentKeys = mutableListOf<String>()
        var currentText = plainSubmit
        val outcome = runBlocking {
            QuestionPills.move(
                agent = "claude",
                shown = parsedSubmit,
                to = 1,
                title = "Rollout",
                headings = mutableMapOf(),
                read = { currentText },
                detect = { raw ->
                    val p = detectPrompt(raw, true, "claude")
                    if (raw == plainQ2) p?.copy(parts = p.shownParts().copy(blocks = listOf(QBlock(QKind.TEXT, "How should the rollout run?"))))
                    else p
                },
                stillCurrent = { true },
                send = { keys ->
                    sentKeys += keys
                    if (keys == listOf("left")) currentText = plainQ2
                },
                pause = {},
                tries = 2,
            )
        }
        assertEquals(QuestionPills.Outcome.Moved(1, listOf("left")), outcome)
        assertEquals(listOf("left"), sentKeys)
    }

    /** 2.2.32: a step tap from the typed row, after one blank read and one screen that moved at the check, still lands. */
    @Test fun aStepTapLeavesTheTypedRowAndOutlastsAMovingScreen() {
        fun first(row: Int) = twoQuestionScreen(tabIndex = 0, q1Done = false, q2Done = false, q1Selection = row)
        var screen = first(4)
        var reads = 0
        var moved = false
        val sent = mutableListOf<List<String>>()
        val outcome = runBlocking {
            QuestionPills.move("claude", checkNotNull(detectPrompt(first(1), true, "claude")), 1, "Rollout", mutableMapOf(),
                read = { if (reads++ == 0) null else screen },
                detect = { detectPrompt(it, true, "claude") },
                stillCurrent = { true },
                send = { keys ->
                    if (keys == listOf("right") && !moved) { moved = true; throw com.billmongan.herdrdroid.herdr.CardChanged() }
                    sent += keys
                    screen = if (keys == listOf("up")) first(3) else twoQuestionScreen(tabIndex = 1, q1Done = false, q2Done = false)
                })
        }
        assertEquals(QuestionPills.Outcome.Moved(1, listOf("right")), outcome)
        assertEquals(listOf(listOf("up"), listOf("right")), sent)
    }

    @Test fun moveToQuestionRefusesWhenFocusIsOnTypeSomethingOrHighlightIsUnknown() = fixture {
        // 1. Focus on "Type something." on live screen (shown card still highlights option 1 so user taps Back/Next).
        val shownQ1 = twoQuestionScreen(tabIndex = 0, q1Done = false, q2Done = false, q1Selection = 1)
        val typedFocusQ1 = twoQuestionScreen(tabIndex = 0, q1Done = false, q2Done = false, q1Selection = 4)
        frame = shownQ1
        recent = shownQ1
        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val cardQ1 = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))

        frame = typedFocusQ1
        recent = typedFocusQ1
        var feedback: String? = null
        vm.notice = null
        vm.moveToQuestion(vm.cardTarget("p1"), cardQ1, 1, "Rollout", feedback = { feedback = it })
        settle()
        // 2.2.32: one Up to leave the typed row; the screen still shows it there, so no Left or Right follows.
        assertEquals("must not send navigation keys while live focus is on Type something.", listOf("up"), sent)
        sent.clear()
        val expectedTypedRefusal = "Not moved: the highlight is on the typed-answer row. Refresh the question or open the terminal."
        assertEquals(expectedTypedRefusal, vm.notice)
        assertEquals(expectedTypedRefusal, feedback)

        // 2. Highlight unknown on tab bar (live screen stripped of ANSI active pill mark).
        frame = stripAnsi(shownQ1)
        recent = frame
        feedback = null
        vm.notice = null
        vm.moveToQuestion(vm.cardTarget("p1"), cardQ1, 1, "Rollout", feedback = { feedback = it })
        settle()
        assertTrue("must not send keys when live tab highlight is unknown", sent.isEmpty())
        val expectedUnknownTabRefusal = "Not moved: the app couldn't see which question is shown. Refresh the question or open the terminal."
        assertEquals(expectedUnknownTabRefusal, vm.notice)
        assertEquals(expectedUnknownTabRefusal, feedback)

        // 3. Unknown option highlight (`selected == null`): QuestionPills refuses with the typed/unknown highlight message,
        //    and unmarked live option focus (`q1Selection = 0`) never dispatches navigation keys in ViewModel.
        assertEquals(
            QuestionPills.Plan.Refuse("the highlight is on the typed-answer row"),
            QuestionPills.plan("claude", cardQ1, 1, "Rollout", stripAnsi(shownQ1), cardQ1.copy(selected = null)),
        )
        frame = twoQuestionScreen(tabIndex = 0, q1Done = false, q2Done = false, q1Selection = 0)
        recent = frame
        vm.moveToQuestion(vm.cardTarget("p1"), cardQ1, 1, "Rollout")
        settle()
        assertTrue("must not send keys when live option highlight is missing", sent.isEmpty())
    }

    @Test fun stepBackFromClippedSubmitVerifiesMoveAndReportsWhenItDidNotLand() = fixture {
        val clippedSubmit = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false, clippedSubmit = true)
        val q2Screen = twoQuestionScreen(tabIndex = 1, q1Done = true, q2Done = false)
        var moveShouldLand = true
        frame = clippedSubmit
        recent = clippedSubmit
        onSendKeys = {
            if (sent.lastOrNull() == "left" && moveShouldLand) {
                frame = q2Screen
                recent = q2Screen
            }
        }

        // 1. Landing case: Questions view + Chat view transitions to Q2 and clears refusal notice.
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        val prompt = checkNotNull(entry.prompt)
        val target = entry.target as AppViewModel.CardTarget
        var feedback: String? = null
        vm.notice = null
        vm.stepBackFromClippedSubmit(target, prompt, feedback = { feedback = it })
        settle()
        assertEquals(listOf("left"), sent)
        assertNull("landing on Q2 must not report a missed move: $feedback / ${vm.notice}", feedback ?: vm.notice)

        // 2. Non-landing case: Claude stays on clipped unanswered Submit after Left -> report missed move cleanly.
        sent.clear()
        moveShouldLand = false
        frame = clippedSubmit
        recent = clippedSubmit
        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val chatClipped = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        feedback = null
        vm.notice = null
        vm.stepBackFromClippedSubmit(vm.cardTarget("p1"), chatClipped, feedback = { feedback = it })
        settle()
        assertEquals(listOf("left"), sent)
        val expectedMissed = "Claude did not move to the previous question. The card shows what is on screen now."
        assertEquals(expectedMissed, vm.notice)
        assertEquals(expectedMissed, feedback)
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-mq", name = "FixtureMQ", host = "127.0.0.1", port = 1, user = "fixmq", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var frame: String = "Idle"
        var recent: String? = null
        var onSendKeys: (() -> Unit)? = null
        val sent = mutableListOf<String>()
        var scrolled = 0

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = scrolled, terminalId = "t1")))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
            """.trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                val occupantNow = cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !cardGuardScreenMatches(frame, m.groupValues[2], "claude")) {
                    return ExecResult(CARD_CHANGED_EXIT, CARD_REFUSED_MARK + "\n", "")
                }
                var out = ""
                var last = ok("")
                for (part in m.groupValues[3].split(" && ")) {
                    last = if (part.startsWith("echo ")) ok(part.removePrefix("echo ") + "\n") else immediate(part, timeoutSeconds, expectedConnection)
                    out += last.out
                    if (last.exit != 0) break
                }
                return last.copy(out = out)
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$pane}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(recent ?: frame)
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    sent += command.substringAfter("'p1' ").replace("'", "")
                    onSendKeys?.invoke()
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":$scrolled}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }
}
