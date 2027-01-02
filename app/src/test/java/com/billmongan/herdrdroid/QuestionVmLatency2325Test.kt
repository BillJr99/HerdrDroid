package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.QuestionNavigation
import com.billmongan.herdrdroid.ui.QuestionEntryCard
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.EntryState
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real view model and answer sender, with a controllable reply at the Herdr command boundary. */
@RunWith(AndroidJUnit4::class)
class QuestionVmLatency2325Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val colors = listOf("Red", "Green", "Blue", "Gold")
    private val questions = listOf(LoggedQuestion("Colors", "Which colors?", true, colors),
        LoggedQuestion("Sizes", "Which size?", false, listOf("Large", "Small")))
    private fun dialog() = ClaudeAskSim(questions.map { q ->
        SimQ(checkNotNull(q.header), q.question, q.multi, q.labels.map { it to "" })
    })

    private class Link(val fixture: SuccessiveCardAnswerTest.Fixture) : Herdr.Commands by fixture {
        var block: CompletableDeferred<Unit>? = null
        var reads = 0
        var batches = 0
        var loseReceipt = false
        var receipt = ""
        var plan: JSONObject? = null

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (CLAUDE_BATCH_MARK in command) {
                batches++
                plan = JSONObject(command.substringAfterLast(" '{").let { "{$it" }.removeSuffix("'"))
                fixture.frame = receipt
                if (loseReceipt) throw java.io.IOException("Lost receipt")
                val proof = JSONArray(listOf(1, 2, 3))
                val result = JSONObject().put("ok", true).put("row", 0).put("keys", 1)
                    .put("herdrMs", 10).put("elapsedMs", 10).put("proof", proof).put("viewport", receipt)
                return ExecResult(0, CLAUDE_BATCH_MARK + result, "")
            }
            if (batches == 0) reads++ // Exclude the refresh after a confirmed visit.
            block?.await()
            return fixture.immediate(command, timeoutSeconds, expectedConnection)
        }
    }

    private fun exercise(screen: String, logged: List<LoggedQuestion> = questions, restart: Boolean = false,
                         test: (Link, AppViewModel.CardTarget, Prompt, StructuredQuestion) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            if (restart) f.status(Status.NEEDS_YOU, sessionId = "same-session")
            f.foreground(true)
            f.reconnected()
            f.vm.holdReconnectForTest()
            val link = Link(f)
            val client = Herdr(checkNotNull(f.vm.clientFor("fixture")).ssh, "/fixture/herdr", Backend.TUI, null, link)
            AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.set(f.vm, client)
            val target = checkNotNull(f.vm.cardTarget("p1"))
            val pane = target.pane
            f.vm.claudeAskTail.entries["fixture" to "p1"] =
                ClaudeAskTail.Entry(Occupant.of(pane), pane.namedSession, target.connection).apply { ask = LoggedAsk(logged); if (restart) callId = "original" }
            val ask = (f.vm.logQuestionState("fixture", "p1", "claude") as LogQuestionState.Open).question
            test(link, target, f.shown(), ask)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun nextWhileHerdrTakesFiveSeconds() = slowRead(true)
    @Test fun nextWhileHerdrNeverReplies() = slowRead(false)

    private fun slowRead(reply: Boolean) = exercise(dialog().screen()) { link, target, prompt, _ ->
        val vm = link.fixture.vm
        val blocked = CompletableDeferred<Unit>()
        link.block = blocked
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                QuestionNavigation(vm, target.server, target.pane, prompt, false,
                    { _, _ -> error("Unexpected fallback") }, target) { error("Missing question plan") }
            }
        }
        rule.onNodeWithTag("card-step-next").performScrollTo()
        rule.mainClock.autoAdvance = false
        val start = rule.mainClock.currentTime
        rule.onNodeWithTag("card-step-next").performClick()
        rule.mainClock.advanceTimeBy(80)
        rule.onNodeWithText("Which size?").assertExists()
        assertTrue(rule.mainClock.currentTime - start <= 100)
        val run = vm.questionRuns.getValue("fixture" to "p1")
        assertTrue(run.driving)
        assertEquals(1, link.reads)
        rule.mainClock.advanceTimeBy(5000)
        rule.onNodeWithText("Which size?").assertExists()
        assertTrue(link.fixture.sent.isEmpty())
        assertTrue(run.driving)
        if (reply) {
            link.fixture.afterKeys = { dialog().apply { press("right") }.screen() }
            rule.runOnUiThread { blocked.complete(Unit) }
            link.fixture.drainWithTime { !run.driving }
            assertEquals(listOf("right"), link.fixture.sent)
            assertEquals(1, run.plan?.remote)
        }
    }

    @Test fun reopenShowsUnsentPicksButDoesNotStartAnAnswer() {
        val seal = DraftSeal.seal
        val open = DraftSeal.open
        DraftSeal.seal = { it.reversedArray() }
        DraftSeal.open = { it.reversedArray() }
        try {
            exercise(dialog().screen(), restart = true) { link, target, prompt, ask ->
                val plan = AnswerPlan(ask, listOf(target.connection, Occupant.of(target.pane)), 0)
                plan.checks(0, colors.take(2))
                val run = QuestionRun().also { it.plan = plan }
                link.block = CompletableDeferred()
                rule.runOnUiThread { link.fixture.vm.driveQuestions(run, target, prompt) }
                assertTrue(run.driving)
                assertTrue(link.fixture.sent.isEmpty())
            }
            exercise(dialog().screen(), restart = true) { link, target, prompt, _ ->
                val vm = link.fixture.vm
                rule.setContent {
                    QuestionNavigation(vm, target.server, target.pane, prompt, false,
                        { _, _ -> error("Unexpected navigation") }, target) {}
                }
                rule.onNodeWithText("Send again").assertExists()
                rule.onNodeWithText("Red, Green", substring = true).assertExists()
                val run = vm.questionRuns.getValue("fixture" to "p1")
                assertFalse(run.owns)
                assertEquals(colors.take(2), run.plan?.answers?.get(0))
                assertEquals(0, link.batches)
                assertTrue(link.fixture.sent.isEmpty())
                vm.claudeDraftStore.clear("fixture", "p1")
            }
        } finally {
            DraftSeal.seal = seal
            DraftSeal.open = open
        }
    }

    @Test fun queuedSubmitReportsProgressThenReturnsPicksOnChangedQuestion() =
        exercise(dialog().screen()) { link, target, prompt, ask ->
            val vm = link.fixture.vm
            val blocked = CompletableDeferred<Unit>()
            link.block = blocked
            val binding = listOf(target.connection, Occupant.of(target.pane), prompt.shownParts().tabs.map { it.title })
            val plan = AnswerPlan(ask, binding, 0).apply {
                checks(0, colors.take(3))
                go(1, 0)
                choose(1, 0, 100)
            }
            val run = QuestionRun().also { it.plan = plan }
            vm.questionRuns["fixture" to "p1"] = run
            rule.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    QuestionNavigation(vm, target.server, target.pane, prompt, false, { _, _ -> }, target) {}
                }
            }
            rule.onNodeWithText("Submit answers").performScrollTo()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText("Submit answers").performClick()
            rule.mainClock.advanceTimeBy(1900)
            val progress = "0 of 2 answers sent"
            rule.onNodeWithText("Sending your answers to", substring = true).assertExists()
            rule.onNodeWithText(progress).assertDoesNotExist()
            assertTrue(plan.submitting && run.driving)
            assertEquals(Status.WORKING, vm.shownStatus(target.pane.copy(status = Status.NEEDS_YOU), target.server))
            assertEquals(1, link.reads)
            rule.mainClock.advanceTimeBy(200)
            rule.onNodeWithText(progress).assertExists()
            link.fixture.frame = dialog().screen().replace("Which colors?", "Which shades?")
            assertNotEquals(dialog().screen(), link.fixture.frame)
            rule.runOnUiThread { blocked.complete(Unit) }
            link.fixture.drainWithTime { !run.driving }
            rule.mainClock.advanceTimeBy(80)
            assertEquals(Status.NEEDS_YOU, vm.shownStatus(target.pane.copy(status = Status.NEEDS_YOU), target.server))
            assertEquals(0, link.batches)
            assertTrue(link.fixture.sent.isEmpty())
            assertFalse(plan.submitting || plan.finished)
            assertTrue(plan.returned.isNotEmpty())
            assertEquals(mapOf(0 to colors.take(3), 1 to listOf("Large")), plan.answers)
            rule.onNodeWithText(plan.returned).assertExists()
            rule.onNodeWithText(plan.words()).assertExists()
            rule.onNodeWithText(progress).assertDoesNotExist()
        }

    private fun send(link: Link, target: AppViewModel.CardTarget, shown: Prompt, plan: AnswerPlan) {
        val vm = link.fixture.vm
        val run = QuestionRun().also { it.plan = plan }
        vm.questionRuns["fixture" to "p1"] = run
        rule.runOnUiThread { vm.driveQuestions(run, target, shown) }
        link.fixture.drainWithTime { !run.driving }
        assertEquals(plan.returned, 1, link.batches)
        // Herdr.Commands uses two reads where SSH combines pane and viewport in cardRead.
        assertTrue("Expected at most two guard reads, got ${link.reads}", link.reads in 1..2)
        assertTrue(link.fixture.sent.isEmpty())
        assertEquals("", plan.returned)
    }

    private fun later(ms: Long, action: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ action() }, ms)
    }

    private fun delayedVisit(prepare: (Link, AppViewModel.CardTarget) -> Unit) =
        exercise(dialog().screen()) { link, target, shown, ask ->
            val vm = link.fixture.vm
            val plan = AnswerPlan(ask, emptyList(), 0)
            val run = QuestionRun().also { it.plan = plan }
            vm.questionRuns[target.server to target.pane.id] = run
            plan.checks(0, colors.take(1))
            plan.go(1, 0)
            link.receipt = dialog().apply { press("1"); press("right") }.screen()
            rule.runOnUiThread {
                prepare(link, target)
                vm.driveQuestions(run, target, shown)
            }
            link.fixture.drainWithTime { !run.driving }
            assertEquals("", plan.returned)
            assertEquals(1, plan.remote)
            assertEquals(1, link.batches)
            assertEquals(colors.take(1), plan.confirmed[0])
        }

    @Test fun fourSecondLaneWaitKeepsOneVisit() = delayedVisit { link, target ->
        val release = checkNotNull(link.fixture.vm.paneDispatch.tryAcquire(target.server to target.pane.id))
        later(4000, release)
    }

    @Test fun halfDrawnViewportRecoversAfterThreeSeconds() = delayedVisit { link, _ ->
        link.fixture.frame = "  Ask  Colors   Sizes   Submit"
        later(3000) { link.fixture.frame = dialog().screen() }
    }

    @Test fun missingScreenReturnsAfterEightSeconds() = delayedVisit { link, _ ->
        link.fixture.frame = ""
        later(8000) { link.fixture.frame = dialog().screen() }
    }

    @Test fun logBehindScreenCatchesUpBeforeWriting() = delayedVisit { link, target ->
        val entry = link.fixture.vm.claudeAskTail.entries.getValue(target.server to target.pane.id)
        val saved = entry.ask
        entry.retryAt = Long.MAX_VALUE
        entry.ask = null
        later(3000) { entry.ask = saved }
    }

    @Test fun replacedConnectionStopsBetweenStepsWithoutLosingChoices() =
        exercise(dialog().screen()) { link, target, shown, ask ->
            val f = link.fixture
            val plan = AnswerPlan(ask, emptyList(), 0)
            val run = QuestionRun().also { it.plan = plan }
            f.vm.questionRuns[target.server to target.pane.id] = run
            plan.go(1, 0)
            plan.choose(1, 0, 100)
            f.afterKeys = { f.swapConnection(); dialog().apply { press("right") }.screen() }
            rule.runOnUiThread { f.vm.driveQuestions(run, target, shown) }
            f.drainWithTime { !run.driving }
            assertEquals(listOf("right"), f.sent)
            assertEquals(0, link.batches)
            assertEquals(listOf("Large"), plan.answers[1])
            assertTrue(plan.returned, plan.returned.contains("connection", ignoreCase = true))
            assertFalse(plan.returned.contains("question changed", ignoreCase = true))
        }

    @Test fun lostReceiptReadsTheLiveStepWithoutRepeatingTheWrite() =
        exercise(dialog().screen()) { link, target, shown, ask ->
            val f = link.fixture
            val plan = AnswerPlan(ask, emptyList(), 0)
            val run = QuestionRun().also { it.plan = plan }
            f.vm.questionRuns[target.server to target.pane.id] = run
            plan.checks(0, colors.take(1))
            plan.go(1, 0)
            link.receipt = dialog().apply { press("1"); press("right") }.screen()
            link.loseReceipt = true
            rule.runOnUiThread { f.vm.driveQuestions(run, target, shown) }
            f.drainWithTime { !run.driving }
            assertEquals(1, link.batches)
            assertEquals(1, plan.remote)
            assertEquals(1, plan.drawn)
            assertEquals(colors.take(1), plan.answers[0])
            assertTrue(plan.returned.isNotEmpty())
            assertFalse(plan.returned.contains("question changed", ignoreCase = true))
        }

    @Test fun waitingCardShowsLoggedChoicesWhileViewportIsLate() =
        exercise(dialog().screen()) { link, target, _, _ ->
            val src = QuestionSource(target.server, "Fixture", true, target.pane)
            rule.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    QuestionEntryCard(QuestionEntry(src, EntryState.READING, 0, null, target), 0, false,
                        vm = link.fixture.vm, carried = null, onOpen = {}, onPress = {}, onChoice = { _, _ -> },
                        onKey = { _, _ -> }, onType = { _, _ -> }, onStep = { _, _ -> error("No live step") })
                }
            }
            rule.onNodeWithText("Which colors?").assertExists()
            rule.onNodeWithText("Red").assertExists()
            assertTrue(link.fixture.sent.isEmpty())
            assertEquals(0, link.batches)
        }

    @Test fun threeChecksAndNextUseOneBatch() = exercise(dialog().screen()) { link, target, shown, ask ->
        val plan = AnswerPlan(ask, emptyList(), 0)
        for (i in 1..3) plan.checks(0, colors.take(i))
        plan.go(1, 0)
        link.receipt = dialog().apply { press("1"); press("2"); press("3"); press("right") }.screen()
        send(link, target, shown, plan)
        val sent = checkNotNull(link.plan)
        assertTrue(sent.getBoolean("next"))
        val ticks = sent.getJSONObject("ticks")
        assertEquals(3, ticks.length())
        assertTrue((1..3).all { ticks.getBoolean(it.toString()) })
        assertEquals(1, plan.remote)
    }

    @Test fun returnedStepKeepsDraftAndPicksAcrossFreshTicks() =
        exercise(dialog().screen()) { link, target, shown, ask ->
            val f = link.fixture
            val identity = listOf(target.connection, Occupant.of(target.pane), shown.shownParts().tabs.map { it.title })
            val plan = AnswerPlan(ask, identity, 0)
            plan.checks(0, listOf("Red"))
            plan.fail("No receipt")
            val run = QuestionRun().also { it.plan = plan }
            f.vm.questionRuns[target.server to target.pane.id] = run
            val live = androidx.compose.runtime.mutableStateOf(shown)
            rule.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    QuestionNavigation(f.vm, target.server, target.pane, live.value, false, { _, _ -> }, target) {}
                }
            }
            val input = rule.onNode(hasSetTextAction())
            input.performScrollTo().performTextInput("Custom shade")
            rule.onNodeWithText("Custom shade").assertExists()
            rule.runOnIdle {
                f.frame = dialog().apply { press("2") }.screen()
                live.value = f.shown()
                assertNotEquals(shown, live.value)
            }
            rule.onNodeWithText("Custom shade").assertExists()
            rule.onNodeWithText("✓ Red").assertExists()
            assertEquals(0, link.batches)
            assertTrue(f.sent.isEmpty())
            link.block = CompletableDeferred()
            rule.onNodeWithText("Blue").performScrollTo().performClick()
            rule.runOnIdle {
                assertEquals(listOf("Green"), run.plan?.confirmed?.get(0))
                assertEquals(listOf("Red", "Blue"), run.plan?.answers?.get(0))
            }
        }

    @Test fun reviewRetryChecksTheCurrentAnswersWithoutSubmitting() {
        fun screen(name: String) = checkNotNull(javaClass.getResource(
            "/captures/hd2219/claude-other/q8-$name.visible.ansi")).readText()
        val logged = listOf(LoggedQuestion("Channel", "Choose channel", false, listOf("Internal testers only", "All")),
            LoggedQuestion("Notes", "Choose priority", false, listOf("Cost", "Quality")))
        exercise(screen("submit"), logged) { link, target, shown, ask ->
            val vm = link.fixture.vm
            val identity = listOf(target.connection, Occupant.of(target.pane), shown.shownParts().tabs.map { it.title })
            val plan = AnswerPlan(ask, identity, 2)
            plan.answers = mapOf(0 to listOf("Internal testers only"), 1 to listOf("Speed first"))
            plan.fail("No receipt")
            val run = QuestionRun().also { it.plan = plan }
            vm.questionRuns["fixture" to "p1"] = run
            rule.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    QuestionNavigation(vm, target.server, target.pane, shown, false, { _, _ -> }, target) {}
                }
            }
            rule.onNodeWithText("Send again").performScrollTo().performClick()
            link.fixture.drainWithTime { !run.driving }
            assertEquals(plan.answers, run.plan?.confirmed)
            assertTrue(link.reads > 0)
            assertEquals(0, link.batches)
            assertTrue(link.fixture.sent.isEmpty())
            assertFalse(checkNotNull(run.plan).submitting)
            rule.onNodeWithText("Submit answers").assertExists()
        }
    }

    @Test fun anotherCallNamesTheOldQuestionAndNeverOffersReplay() =
        exercise(dialog().screen()) { link, target, shown, ask ->
            val vm = link.fixture.vm
            val old = ask.copy(callId = "old", question = "Choose an old color")
            val plan = AnswerPlan(old, emptyList(), 0)
            plan.checks(0, colors.take(2))
            plan.fail("Not sent")
            vm.questionRuns["fixture" to "p1"] = QuestionRun().also { it.plan = plan }
            rule.setContent {
                QuestionNavigation(vm, target.server, target.pane, shown, false, { _, _ -> }, target) {}
            }
            rule.onNodeWithText("Earlier question: Choose an old color").assertExists()
            rule.onNodeWithText(plan.words()).assertExists()
            rule.onNodeWithText("Send again").assertDoesNotExist()
            assertTrue(link.fixture.sent.isEmpty())
        }

    @Test fun submitUsesOneBatch() {
        fun screen(name: String) = checkNotNull(javaClass.getResource(
            "/captures/hd2219/claude-other/q8-$name.visible.ansi")).readText()
        val logged = listOf(LoggedQuestion("Channel", "Choose channel", false, listOf("Internal testers only", "All")),
            LoggedQuestion("Notes", "Choose priority", false, listOf("Cost", "Quality")))
        exercise(screen("submit"), logged) { link, target, shown, ask ->
            val plan = AnswerPlan(ask, emptyList(), 2)
            plan.answers = mapOf(0 to listOf("Internal testers only"), 1 to listOf("Speed first"))
            plan.confirmed = plan.answers
            plan.submit()
            link.receipt = screen("after-done")
            send(link, target, shown, plan)
            assertTrue(checkNotNull(link.plan).getBoolean("submit"))
            assertTrue(plan.finished)
        }
    }

    @Test fun waitingBack() = backtrack(true, false)
    @Test fun chatBack() = backtrack(false, false)
    @Test fun waitingCompactBack() = backtrack(true, true)
    @Test fun chatCompactBack() = backtrack(false, true)

    private fun backtrack(waiting: Boolean, compact: Boolean) {
        val labels = listOf("First (Recommended)", "Second")
        val logged = listOf("Size", "Color", "Shape", "Style").map {
            LoggedQuestion(it, "Choose a $it", false, labels)
        }
        val sim = ClaudeAskSim(logged.map { q ->
            SimQ(checkNotNull(q.header), q.question, false, labels.map { it to "" })
        }, width = 100)
        fun screen(): String {
            val pick = sim.single.getOrNull(sim.tab) ?: return sim.screen()
            val marked = sim.screen().replace(". $pick\n", ". $pick ✔\n")
            return if (compact) marked.replace("    3. Type something else", "    ↓ 1 more") else marked
        }
        exercise(screen(), logged) { link, target, shown, _ ->
            val f = link.fixture
            // This fixture supplies the open call directly. Its fake transport has no transcript reader.
            f.vm.claudeAskTail.entries.getValue(target.server to target.pane.id).retryAt = Long.MAX_VALUE
            val blocked = CompletableDeferred<Unit>()
            link.block = blocked
            f.afterKeys = { key -> sim.press(key); screen() }
            val source = QuestionSource(target.server, "Fixture", true, target.pane)
            rule.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (waiting) QuestionEntryCard(QuestionEntry(source, EntryState.READY, 0, shown, target),
                        0, false, vm = f.vm, carried = null, onOpen = {}, onPress = {}, onChoice = { _, _ -> },
                        onKey = { _, _ -> }, onType = { _, _ -> }, onStep = { _, _ -> error("Fallback") })
                    else QuestionNavigation(f.vm, target.server, target.pane, shown, false,
                        { _, _ -> error("Fallback") }, target) { error("Missing plan") }
                }
            }
            fun tap(text: String) { rule.onNodeWithText(text).performScrollTo().performClick() }
            val run = f.vm.questionRuns.getValue(target.server to target.pane.id)
            fun drain() {
                f.drainWithTime { !run.driving }
                val plan = checkNotNull(run.plan)
                assertEquals("tab ${sim.tab}, keys ${f.sent}", "", plan.returned)
                assertEquals(sim.tab, plan.remote)
            }
            fun pick(row: Int) {
                sim.press(row.toString())
                link.receipt = screen()
                tap(labels[row - 1])
            }
            pick(1)
            tap("Back")
            rule.onNodeWithText("✓ " + labels.first()).assertExists()
            rule.runOnUiThread { blocked.complete(Unit) }
            drain()
            pick(2)
            drain()
            repeat(3) {
                pick(1)
                drain()
                tap("Back")
                drain()
                rule.onNodeWithText("✓ " + labels.first()).assertExists()
                rule.mainClock.advanceTimeBy(100)
                tap("Next")
                drain()
            }
            tap("✓ Color")
            drain()
            pick(2)
            drain()
            repeat(2) {
                rule.mainClock.advanceTimeBy(100)
                tap("Next")
                drain()
            }
            assertEquals(listOf(labels[1], labels[1], labels[0], labels[0]), sim.single.toList())
            assertEquals(sim.single.toList(), run.plan!!.confirmed.toSortedMap().values.flatten())
            sim.press("enter")
            link.receipt = sim.receipt()
            tap("Submit answers")
            drain()
            assertTrue(checkNotNull(link.plan).getBoolean("submit"))
            assertTrue(run.plan!!.finished)
        }
    }
}
