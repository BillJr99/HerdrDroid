package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.ADVICE_BUSY
import com.billmongan.herdrdroid.questions.ADVICE_LATE
import com.billmongan.herdrdroid.questions.AdviceMode
import com.billmongan.herdrdroid.questions.ADVICE_LEFT_OUT
import com.billmongan.herdrdroid.questions.ADVICE_OFF
import com.billmongan.herdrdroid.questions.ADVICE_OWN
import com.billmongan.herdrdroid.questions.ADVICE_PAUSED
import com.billmongan.herdrdroid.questions.ADVICE_QUIET
import com.billmongan.herdrdroid.questions.ADVICE_QUOTA
import com.billmongan.herdrdroid.questions.ADVICE_SOON
import com.billmongan.herdrdroid.questions.ADVICE_WAITING
import com.billmongan.herdrdroid.questions.NONE_SET
import com.billmongan.herdrdroid.questions.NO_COORDINATOR
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.adviceLead
import com.billmongan.herdrdroid.questions.adviceQuestions
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.hintTime
import com.billmongan.herdrdroid.questions.hintsCommand
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.questions.questionNote
import com.billmongan.herdrdroid.questions.recommendations
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.ApprovalForm
import com.billmongan.herdrdroid.ui.PromptCard
import com.billmongan.herdrdroid.ui.QuestionsScreen
import com.billmongan.herdrdroid.ui.WithQuestionAdvice
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A made-up server with a queue, a worker whose screen can hold a question, and a coordinator that takes messages. */
internal class AdviceSide(id: String) : AskSide(id) {
    class Row(val id: String, val tab: String, val label: String, var status: String, var frame: String, var title: String = "")
    var workerAgent = "claude"
    val worker = Row("p1", "tab", "worker", "idle", "Done.\n❯ ")
    val lead = Row("p9", "t9", "lead", "working", "✳ Working… (12s)\n❯ ", "◑ A long turn")
    var coordinator = lead
    private val rows get() = listOf(worker, lead, coordinator).distinctBy { it.id }
    /** Whether the coordinator's file is there. */
    var named = true
    var settings = JSONObject()
    /** The names this computer keeps private; another phone can change them. */
    var privateNames = listOf("hermes")
    val prompts = mutableListOf<String>()
    val keys = mutableListOf<String>()
    /** So many times the computer has no free channel for an answer: it never runs. */
    var noPlace = 0
    var askedForAPlace = 0
    /** Runs right after such a refusal. */
    var afterNoPlace: (() -> Unit)? = null
    /** Runs before the pane is looked up, the last thing before an answer is written. */
    var onGet: (() -> Unit)? = null
    /** Runs after each read of a screen: what it changes shows from the next read on. */
    var onRead: (() -> Unit)? = null
    /** 2.3.5: what the agent's log reader prints; null: this computer has none. */
    var log: (() -> String?)? = null
    var logReads = 0
    private fun refused(): ExecResult? = if (noPlace <= 0) null else {
        noPlace--; askedForAPlace++; afterNoPlace?.invoke()
        ExecResult(com.billmongan.herdrdroid.herdr.NO_CHANNEL, "", "The computer is busy.")
    }
    private fun json(r: Row) = """{"pane_id":"${r.id}","workspace_id":"w1","tab_id":"${r.tab}","agent":"${if (r === worker) workerAgent else "claude"}","agent_status":"${r.status}","terminal_title":"${r.title}","cwd":"/work","terminal_id":"t-${r.id}-${server.id}","scroll":{"offset_from_bottom":0}}"""
    private fun ok(out: String) = ExecResult(0, out, "")
    fun panes(): List<Pane> = runBlocking { client.panes() }

    override suspend fun bulk(command: String): ExecResult = if ("@@herdrdroid@@" in command)
        ok(rows.filter { "@@herdrdroid@@${it.id}" in command }.joinToString("\n") { "@@herdrdroid@@${it.id}\n${it.frame}" })
    else ok("""{"result":{"panes":[${rows.joinToString(",", transform = ::json)}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[${rows.joinToString(",") { """{"tab_id":"${it.tab}","label":"${it.label}"}""" }}]}}""")

    override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = when {
        command.endsWith(" - privacy") -> ok(JSONObject().put("ok", true).put("agents", JSONArray()).put("tmp", JSONArray()).put("private", JSONArray(privateNames)).toString())
        "coordinator.json" in command -> ok(if (named) """{"version":1,"coordinator":"${coordinator.label}","pane_id":"${coordinator.id}","settings":$settings}""" else "null")
        "__workcounts__" in command -> ok("""{"ok":true,"busy":{"p1":0,"p9":0}}""")
        log != null && "transcript.py" in command -> { logReads++; log?.invoke()?.let(::ok) ?: ExecResult(1, "", "the log can't be read") }
        " 'answer' " in command -> refused() ?: super.input(command, input, expectedConnection)
        else -> super.input(command, input, expectedConnection)
    }

    override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
        if (" 'decide' " in command) refused()?.let { return it }
        val r = rows.firstOrNull { "'${it.id}'" in command } ?: return super.immediate(command, timeoutSeconds, expectedConnection)
        Regex("""(?s)'${r.id}' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64}|-)'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
            if ("'send-keys'" in m.groupValues[3]) refused()?.let { return it }
            if (cardOccupantDigest(JSONObject(json(r))) != m.groupValues[1] || m.groupValues[2] != "-" && !cardGuardScreenMatches(r.frame, m.groupValues[2], "claude"))
                return ExecResult(CARD_CHANGED_EXIT, "$CARD_REFUSED_MARK\n", "")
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
            "'agent' 'prompt'" in command -> { prompts += command.substringAfter("'${r.id}' '").removeSuffix("'").replace("'\\''", "'").replace("'\"'\"'", "'"); ok("") }
            "'pane' 'get'" in command -> { onGet?.invoke(); ok("""{"result":{"pane":${json(r)}}}""") }
            "'pane' 'read'" in command -> ok(r.frame).also { onRead?.invoke() }
            "'pane' 'send-keys'" in command -> {
                keys += command.substringAfter("'${r.id}' ").replace("'", "")
                if ("enter" in keys.last()) { r.frame = "Done.\n❯ "; r.status = "idle" }
                ok("")
            }
            else -> super.immediate(command, timeoutSeconds, expectedConnection)
        }
    }

    /** What the coordinator does with a notice: it writes [answer] for every question or request in it whose text has [about]. */
    fun leadAnswers(about: String, answer: String, reason: String = "It fits the plan.", by: String = "lead"): Int {
        val folder = java.io.File(hints, "coordinator").apply { mkdirs() }
        val asked = prompts.flatMap { it.lines() }.filter { it.startsWith("{\"") && about in it }.map(::JSONObject)
        for (o in asked) java.io.File(folder, "${o.getString("id")}.json").writeText(
            JSONObject().put("v", 1).put("id", o.getString("id")).put("digest", o.getString("digest")).put("answer", answer).put("reason", reason).put("by", by).toString())
        return asked.size
    }
}

/** Two such servers and the app that reads them. */
internal class AdviceRig(val a: AdviceSide = AdviceSide("fixture-a"), val b: AdviceSide = AdviceSide("fixture-b")) {
    val ask = AskRig(a, b)
    val vm = ask.vm
    init { look(); vm.agentMessagingForeground = true }
    /** The app's own reads of both servers: panes, coordinator files, questions, queues; then what the advice does. */
    fun look() {
        ask.state("panes", a.panes())
        val field = ask.field("fleet").get(vm) as com.billmongan.herdrdroid.fleet.Fleet
        field.seedForTest(b.server, b.ssh, b.client, com.billmongan.herdrdroid.fleet.FleetState(b.server, b.panes(), null, System.currentTimeMillis()))
        vm.coordinatorSync.refresh(a.server.id)
        runBlocking { vm.coordinatorSync.readPeer(b.server.id, b.client, b.panes()); vm.questionsFeed.refreshNow() }
        ask.idle()
        round()
    }
    fun round() {
        runBlocking { vm.waiting.round() }
        // The script is read off the main thread.
        repeat(20) { ask.idle(); Thread.sleep(5) }
    }
    fun later(seconds: Long = 21) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds)); look() }
    fun entry(side: AdviceSide) = vm.questionsFeed.entries.single { it.source.serverId == side.server.id && it.source.pane.id == "p1" }
    fun question(side: AdviceSide, frame: String) { side.worker.status = "blocked"; side.worker.frame = frame }
    fun settle(until: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000L
        while (!until() && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(1) }
    }
}

internal fun adviceRig(test: AdviceRig.() -> Unit) {
    // A previous composer test can leave the process-wide typing pause active for 20 seconds.
    com.billmongan.herdrdroid.cogload.TypingHold.reset()
    val r = AdviceRig()
    try { r.test() } finally { r.ask.close(); r.a.home.deleteRecursively(); r.b.home.deleteRecursively() }
}

internal val cleanupMenu: String get() = checkNotNull(AdviceRig::class.java.getResource("/screens/claude/captured-2.1.332-single-longq/longq-60.visible.txt")).readText()

/**
 * 2.3.4 (the user: "Make sure 2.3.4 has coordinator recommendations on question and approval cards in chat and in waiting for
 * you panes and a button to send the recommended answers to each"): the whole way, from a question or a request to the
 * notice, the coordinator's file, the mark and the button.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp")
class Advice234Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val menu = cleanupMenu
    private val permission = (listOf("● Listing the parts", "", "─".repeat(94), " Bash command", " List the parts", "", "╌".repeat(94), " ls part1 part2", "╌".repeat(94), "",
        " Rule Bash from command line arguments says to ask.", " /permissions to update rules", "", " Do you want to proceed?", " ❯ 1. Yes", "   2. No", "",
        " tab to amend · ctrl+x r to report unwanted prompt · esc to cancel")).joinToString("\n")

    /** 2.3.5: a question in the agent's own words with buttons under it needed its own tap, although its answer was recommended. */
    @Test fun answerAllTakesAQuestionInWordsWhoseButtonIsRecommendedAndNotARiskyOne() = adviceRig {
        val beans = checkNotNull(com.billmongan.herdrdroid.ui.TextQuestion.of("The beds are dug.\n\nShall I plant the beans now?\n\n1. Yes, plant them\n2. No, wait for rain"))
        val push = checkNotNull(com.billmongan.herdrdroid.ui.TextQuestion.of("The branch is ready.\n\nShall I force-push it now?\n\n1. Yes, force-push it\n2. No, wait"))
        val sent = mutableListOf<Pair<String, String>>()
        vm.prose.deliver = { w, text, _ -> assertTrue("only while its screen shows it", w.mustShow); sent += w.serverId to text; null }
        fun wait() { for ((side, q) in listOf(a to beans, b to push)) vm.prose.note(side.server.id, side.panes().single { it.id == "p1" }, q, null) }
        wait(); look(); wait(); later()
        assertEquals("no advice yet", emptyList<String>(), vm.recommendations().coordinator.map { it.answer })
        assertEquals(1, a.leadAnswers("plant the beans", "Yes, plant them")); assertEquals(1, b.leadAnswers("force-push", "Yes, force-push it"))
        later()
        val drawn = vm.recommendations()
        assertEquals(listOf("Yes, plant them"), drawn.coordinator.map { it.answer })
        assertEquals(listOf("can't be undone, or could do harm"), drawn.left.map { it.why.said })
        vm.answerRecommended(drawn.coordinator)
        settle { vm.recommendedRun.line != null }
        assertEquals(listOf(a.server.id to beans.choices.first().send), sent)
        assertEquals("1 answered", vm.recommendedRun.line)
        vm.answerRecommended(drawn.coordinator)
        settle { vm.recommendedRun.line?.contains("still open") == true }
        assertEquals("a second tap sends nothing", 1, sent.size)
    }

    /** 2.3.7: a request in the approval queue and a question in words put their agent under "Needs you", also while it works on. */
    @Test fun theMenuShowsWhoWaitsForYouInTheQueueOrInWords() = adviceRig {
        fun row(side: AdviceSide) = vm.sessions().single { it.server.id == side.server.id && it.pane.id == "p1" }
        a.worker.status = "working"; b.worker.status = "working"; look()
        assertEquals(listOf(null, null), listOf(row(a).asks, row(b).asks))
        a.ask("Q-1"); look()
        assertEquals(listOf("Waiting on you: Makes Q-1.", null), listOf(row(a).asks, row(b).asks))
        val beans = checkNotNull(com.billmongan.herdrdroid.ui.TextQuestion.of("The beds are dug.\n\nShall I plant the beans now?"))
        vm.prose.note(b.server.id, b.panes().single { it.id == "p1" }, beans, null)
        assertEquals("Waiting on you: Shall I plant the beans now?", row(b).asks)
        rule.setContent { com.billmongan.herdrdroid.ui.SessionDrawer(vm) }
        rule.onNodeWithText("NEEDS YOU").assertExists()
        rule.onNodeWithText("Waiting on you: Shall I plant the beans now?").assertExists()
        rule.onNodeWithText("Waiting on you: Makes Q-1.").assertExists()
        vm.prose.dismiss(b.server.id, "p1", beans, null)
        a.items.clear(); look()
        assertEquals("both marks go", listOf(null, null), listOf(row(a).asks, row(b).asks))
    }

    /** 2.3.5: the log may say that a question waits, but Answer all types nothing unless the screen shows that question. */
    @Test fun answerAllLeavesAQuestionInWordsThatItsScreenDoesNotShow() = adviceRig {
        val beans = checkNotNull(com.billmongan.herdrdroid.ui.TextQuestion.of("The beds are dug.\n\nShall I plant the beans now?\n\n1. Yes, plant them\n2. No, wait for rain"))
        fun wait() = vm.prose.note(a.server.id, a.panes().single { it.id == "p1" }, beans, null)
        wait(); look(); wait(); later()
        assertEquals(1, a.leadAnswers("plant the beans", "Yes, plant them"))
        later()
        val before = a.prompts.size
        val drawn = vm.recommendations().coordinator
        assertEquals(1, drawn.size)
        // The pane shows no such question: the rig's own screen.
        vm.answerRecommended(drawn)
        settle { vm.recommendedRun.line != null }
        assertTrue(vm.recommendedRun.line, vm.recommendedRun.line!!.startsWith("0 answered, 1 still open"))
        assertEquals("nothing was typed", before, a.prompts.size)
        val left = vm.prose.open().single()
        assertTrue(vm.prose.failed(left), "Not sent" in vm.prose.failed(left).orEmpty())
    }

    /** Why nothing ever showed: a coordinator in a turn was never asked. No plugin is installed on either server here. */
    @Test fun aQuestionReachesAWorkingCoordinatorOnceAndItsAnswerComesBack() = adviceRig {
        question(a, menu); question(b, menu)
        look()
        assertEquals(EntryState.READY, entry(a).state)
        assertEquals("both servers asked on the first look", 2, (a.prompts + b.prompts).size)
        later()
        for (side in listOf(a, b)) {
            assertEquals(side.server.id, 1, side.prompts.size)
            assertTrue(side.prompts.single(), "Which cleanup action should" in side.prompts.single() && "Keep everything" in side.prompts.single())
            val p = checkNotNull(entry(side).prompt)
            assertEquals(ADVICE_WAITING, vm.questionNote(side.server.id, "p1", p))
            assertEquals(1, side.leadAnswers("Which cleanup", "Keep everything"))
        }
        later()
        for (side in listOf(a, b)) {
            val p = checkNotNull(entry(side).prompt)
            assertEquals("Keep everything", vm.questionAdvice(side.server.id, "p1", p)?.answer)
            assertNull(vm.questionNote(side.server.id, "p1", p))
            // The chat reads the pane by itself, with other rows around the dialog.
            assertNotNull(vm.questionAdvice(side.server.id, "p1", p.copy(region = listOf("another row"))))
            assertNull(vm.questionAdvice(side.server.id, "p1", p.copy(question = "Something else?")))
            assertEquals("once for each question", 1, side.prompts.size)
        }
    }

    @Test fun adviceStaysOnTheOpenCardInBothModes() = adviceRig {
        for ((side, mode) in listOf(a to AdviceMode.ALWAYS, b to AdviceMode.IDLE)) {
            vm.changeCoordinatorAdvice(side.server.id, mode)
            side.lead.status = "idle"
            side.lead.title = ""
            side.lead.frame = "❯ "
            question(side, menu)
        }
        look(); later()
        for (side in listOf(a, b)) assertEquals(1, side.leadAnswers("Which cleanup", "Keep everything"))
        repeat(2) {
            later()
            for (side in listOf(a, b)) {
                val p = checkNotNull(entry(side).prompt)
                assertEquals("Keep everything", vm.waiting.batch.questionHints.lookup(side.server.id) {
                    it.matches(side.server.id, "p1", p)
                }?.answer)
            }
        }
    }

    @Test fun aReopenedShortCommandCannotReceiveAnApproval() = adviceRig {
        val boxes = com.billmongan.herdrdroid.questions.AdviceChatMatch237Test()
        a.workerAgent = "omp"
        question(a, boxes.shortenedBox("2m"))
        look(); later()
        assertEquals(0, a.leadAnswers("garden", "Approve"))
        later()
        fun advice() = vm.questionAdvice(a.server.id, "p1", checkNotNull(entry(a).prompt))
        assertNull(advice())
        a.worker.status = "idle"
        a.worker.frame = "Done.\n❯ "
        look(); later()
        // "Answered" stands for a moment by the real clock, which later() does not move.
        val end = System.nanoTime() + 8_000_000_000L
        while (vm.questionsFeed.entries.any { it.source.serverId == a.server.id && it.source.pane.id == "p1" } && System.nanoTime() < end) { Thread.sleep(100); look() }
        question(a, boxes.shortenedBox("9m"))
        look(); later(); later()
        assertNull(advice())
        val requests = a.prompts.flatMap { it.lines() }.filter { it.startsWith("{") && "garden" in it }
        val open = vm.adviceQuestions(a.server.id, checkNotNull(vm.adviceLead(a.server.id)))
        assertEquals("notices ${a.prompts.size}, open ${open.map { "${it.shortened} ${it.id.take(6)}" }}, entry ${entry(a).state}, note ${vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt))}",
            0, requests.size)
    }

    @Test fun aCoordinatorThatCannotTakeAMessageIsLeftAlone() = adviceRig {
        question(a, menu); a.ask("Q-1")
        a.lead.frame = "✳ Working…\n❯ half a sentence"
        look(); later(); later()
        assertEquals("a draft", emptyList<String>(), a.prompts)
        a.lead.status = "blocked"; a.lead.frame = menu
        later()
        assertEquals("a question of its own", emptyList<String>(), a.prompts)
        a.lead.status = "idle"; a.lead.frame = "❯ "
        later(); later()
        assertEquals("both kinds, once it is free", 2, a.prompts.size)
    }

    @Test fun theFirstListUsesTheSavedChoiceWithoutWaiting() {
        val prefs = com.billmongan.herdrdroid.store.AppPrefs(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        prefs.coordinatorAdviceOff = setOf("fixture-b")
        val rig = AdviceRig(AdviceSide("fixture-a").apply { ask("Q-1") }, AdviceSide("fixture-b").apply { ask("Q-2") })
        with(rig) {
            try {
                look()
                assertEquals(1, a.prompts.size)
                assertTrue("\"Q-1\"" in a.prompts.single())
                assertTrue(b.prompts.isEmpty())
                later(60)
                assertTrue(b.prompts.isEmpty())
            } finally { ask.close(); a.home.deleteRecursively(); b.home.deleteRecursively() }
        }
    }

    @Test fun choosingNeverWhileTheWriteWaitsStopsTheNotice() = adviceRig {
        var reached = false
        vm.waiting.batch.advice.beforeWriteForTest = {
            reached = true
            vm.changeCoordinatorAdvice(a.server.id, AdviceMode.NEVER)
        }
        a.ask("Q-1"); look()
        assertTrue(reached)
        later(60)
        assertTrue(a.prompts.isEmpty())
    }

    @Test fun whatComesWhileTheCoordinatorWorksGoesInOneMessage() = adviceRig {
        a.ask("Q-1")
        look()
        assertEquals(1, a.prompts.size)
        a.ask("Q-2"); look()
        a.ask("Q-3"); look()
        later(9)
        assertEquals("less than ten seconds after the first", 1, a.prompts.size)
        later(2)
        assertEquals(2, a.prompts.size)
        assertTrue(a.prompts.last(), "\"Q-2\"" in a.prompts.last() && "\"Q-3\"" in a.prompts.last() && "\"Q-1\"" !in a.prompts.last())
    }

    @Test fun nothingIsAskedWithoutACoordinatorOrWithTheSwitchOffAndItSaysWhy() = adviceRig {
        a.named = false
        question(a, menu); a.ask("Q-1")
        b.ask("Q-2"); vm.changeCoordinatorAdvice(b.server.id, AdviceMode.NEVER)
        look(); later(); later()
        assertEquals(emptyList<String>(), a.prompts + b.prompts)
        assertEquals(NONE_SET, vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
        assertEquals(listOf(NONE_SET, null), vm.waiting.open().sortedBy { it.item.id }.map(vm.waiting.batch.advice::note))
        assertEquals("the bar says it", NONE_SET, vm.recommendations().note)
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) {
            WithQuestionAdvice(vm, a.server.id, "p1") { PromptCard(checkNotNull(entry(a).prompt), "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}) }
            ApprovalForm(vm, "chat", vm.waiting.open(), 1900.dp)
        } }
        rule.onNodeWithTag("send-recommended").assertTextContains("Send recommended: Approve both")
        for (tag in listOf("question-advice", "ask-advice")) rule.onAllNodesWithTag(tag).assertCountEquals(0)
        // One is set, and no pane of it is there: both cards say so.
        rule.runOnUiThread { vm.coordinatorSync.files[a.server.id] = CoordinatorFile(name = "gone") }
        rule.waitForIdle()
        for (tag in listOf("question-advice", "ask-advice")) rule.onNodeWithTag(tag).assertTextContains(NO_COORDINATOR)
        rule.onAllNodesWithTag("recommended-soon").assertCountEquals(0)
    }

    @Test fun aPaneMadePrivateOnAnotherPhoneLosesTheCoordinatorsHint() = adviceRig {
        a.ask("Q-1"); look(); later()
        a.leadAnswers("Q-1", "no"); later(); later()
        fun shown() = vm.waiting.hintOf(vm.waiting.open().single { it.item.id == "Q-1" })?.coordinator == true
        assertTrue("public", shown())
        a.privateNames = listOf("hermes", "worker")
        later(31); later()
        assertFalse("private now, on the same connection", shown())
        a.privateNames = listOf("hermes")
        later(31); later()
        assertTrue("public again", shown())
    }

    /** The request goes as it is listed: a hidden part stays hidden, and the coordinator is told so. */
    @Test fun aRequestIsAskedAboutWithItsMaskedPartStillMasked() = adviceRig {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.1.0", true, "/srv/approvals")
        a.ask("Q-1", command = "tool --key [masked] run"); a.items.getValue("Q-1").put("masked", true)
        a.ask("Q-2", tab = "t9")
        look(); later()
        val line = JSONObject(a.prompts.single().lines().single { it.startsWith("{\"id\":\"Q-1\"") })
        assertEquals("tool --key [masked] run", line.getString("command"))
        assertEquals(true, line.getBoolean("masked"))
        assertEquals(listOf("", "", a.items.getValue("Q-1").getString("digest")), listOf("cwd", "summary", "digest").map(line::getString))
        assertFalse(line.has("note"))
        val own = JSONObject(a.prompts.single().lines().single { it.startsWith("{\"id\":\"Q-2\"") })
        assertEquals("This is your own request", own.getString("note"))
        assertEquals(1, a.leadAnswers("Q-2", "no"))
        a.leadAnswers("Q-1", "yes")
        later()
        assertEquals(1, a.prompts.size)
        assertEquals(true, vm.waiting.hintOf(vm.waiting.open().single { it.item.id == "Q-2" })?.coordinator)
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { ApprovalForm(vm, "chat", vm.waiting.open().filter { it.item.id == "Q-1" }, 1900.dp) } }
        rule.onAllNodesWithTag("send-recommended").assertCountEquals(0)
    }

    @Test fun theApprovalCardSendsItInOneTapAndItsAnswersStayWhereTheyAre() = approvalCard(alone = true) { r, place ->
        rule.setContent { Column { ApprovalForm(r.vm, place, r.vm.waiting.open(), 1900.dp) } }
    }

    @Test fun theApprovalCardInTheListDoesTheSame() = approvalCard(alone = false) { r, _ -> rule.setContent { Box(Modifier.width(360.dp).height(1900.dp)) { QuestionsScreen(r.vm) } } }

    private fun approvalCard(alone: Boolean, show: (AdviceRig, String) -> Unit) = adviceRig {
        a.ask("Q-1")
        look()
        show(this, "chat")
        rule.waitForIdle()
        val deny = rule.onNodeWithTag("ask-deny")
        val before = deny.getUnclippedBoundsInRoot()
        later(); rule.waitForIdle()
        rule.onNodeWithTag("ask-advice").assertTextContains(ADVICE_WAITING)
        rule.onNodeWithTag("recommended-soon").assertIsNotEnabled()
        a.leadAnswers("Q-1", "no", "It is not needed.")
        later(); rule.waitForIdle()
        val button = rule.onNodeWithTag("send-recommended")
        rule.onNodeWithText("Send recommended: Deny", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("ask-recommend").assertTextContains("It is not needed.", substring = true)
        val after = deny.getUnclippedBoundsInRoot()
        // In the list "Answer all" comes above the card.
        if (alone) assertEquals(before, after) else assertEquals(before.bottom - before.top, after.bottom - after.top)
        rule.mainClock.advanceTimeBy(600); rule.waitForIdle()
        button.performScrollTo().performClick()
        rule.waitForIdle(); ask.idle()
        assertEquals(listOf("Q-1" to "deny"), a.decided.map { it[0] to it[1] })
    }

    /** The same button on a question, with the option's own keys. The card's caller sends it as a tap on the option. */
    @Test fun theQuestionCardInTheChatGivesExactlyTheRecommendedOption() = adviceRig {
        question(a, menu)
        look(); later()
        a.leadAnswers("Which cleanup", "Keep everything")
        later()
        val p = checkNotNull(entry(a).prompt)
        val got = mutableListOf<String>()
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { WithQuestionAdvice(vm, a.server.id, "p1") {
            PromptCard(p, "Claude", onChoice = { got += it.label }, onKey = { error("key") }, onTypeAnswer = {})
        } } }
        rule.mainClock.advanceTimeBy(600); rule.waitForIdle()
        rule.onNodeWithTag("send-recommended").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("Keep everything"), got)
    }

    @Test fun theQuestionInTheListIsAnsweredInOneTap() = adviceRig {
        question(a, menu)
        look(); later()
        a.leadAnswers("Which cleanup", "Keep everything")
        later()
        rule.setContent { Box(Modifier.width(360.dp).height(1900.dp)) { QuestionsScreen(vm) } }
        rule.waitForIdle(); rule.mainClock.advanceTimeBy(600); rule.waitForIdle()
        rule.onNodeWithTag("send-recommended").performScrollTo().performClick()
        rule.waitForIdle()
        settle { a.keys.any { "enter" in it } }
        assertEquals("three rows down", "down down down enter", a.keys.joinToString(" "))
    }

    @Test fun aCommandThatMayHoldASecretIsNeverCalledOnItsWay() = adviceRig {
        question(a, permission.replace("ls part1 part2", "deploy --token sample-value"))
        look(); later(); look()
        assertEquals(ADVICE_LEFT_OUT, vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
        assertTrue(a.prompts.none { "sample-value" in it })
    }

    @Test fun agyToolRecommendationMatchesOnlyTheOpenPermission() = adviceRig {
        a.workerAgent = "agy"
        fun frame(tool: String) = """
            |Tool
            |────────────────────────────────────────────────────────────────────────────────────
            |
            |Reason: The agent decides
            |tool:$tool
            |
            |Grant requested permission?
            |> 1. Yes, grant permission
            |  2. Yes, and always grant permission for 'tool:$tool' in this conversation
            |  3. Yes, and always grant permission for 'tool:$tool' (Persist to settings.json)
            |  4. No, deny permission
            |  5. No, and always deny permission for 'tool:$tool' in this conversation
            |  6. No, and always deny permission for 'tool:$tool' (Persist to settings.json)
            |
            |  ↑/↓ Navigate · tab Amend
            |esc to cancel                 accept-edits · Gemini · medium · ⚑ 1 needs you
        """.trimMargin()
        question(a, frame("search_web"))
        look(); later()
        val deny = "No, deny permission"
        assertEquals(1, a.leadAnswers("search_web", deny))
        later()
        val p = checkNotNull(entry(a).prompt)
        assertEquals(6, p.choices.size)
        assertEquals(deny, vm.questionAdvice(a.server.id, "p1", p)?.answer)
        assertTrue(a.keys.isEmpty())
        question(a, frame("another_tool"))
        vm.questionsFeed.reread(entry(a).key)
        look()
        assertNull(vm.questionAdvice(a.server.id, "p1", checkNotNull(entry(a).prompt)))
    }

    @Test fun exactPermissionReadKeepsMillisecondsWithinTheOpeningSecond() = adviceRig {
        val id = "a".repeat(32)
        val file = java.io.File(a.hints, "coordinator/$id.json")
        file.parentFile!!.mkdirs()
        file.writeText("{}")
        val saved = 1_700_000_000_789L
        assertTrue(file.setLastModified(saved))
        val result = runBlocking { a.immediate(hintsCommand(listOf(id)), 5L, null) }
        assertEquals(saved, result.out.trim().hintTime())
    }

    @Test fun museStageAdviceIsVisibleOutsideTheBatchAndExpiresWithTheStage() = adviceRig {
        a.workerAgent = "muse"
        fun stage(number: Int) = """
            |◇ Calling tools (21s · esc to interrupt)
            |
            |${"─".repeat(100)}
            |Would you like to run the following command?
            |
            |  $ git status && git log
            |  Stage $number/2
            |  Current argv: ["git","status"]
            |  Reviewer: Read the working tree status.
            |
            |⟩ 1. Allow this stage once (y)
            |  2. Always allow in this workspace: git status ... (p)
            |  3. Abort the entire command (esc)
            |Change approval defaults in /permissions
            |${"─".repeat(100)}
            |  muse-spark-1.3 · medium · [home] · Launch overrides
        """.trimMargin()
        question(a, stage(1))
        look(); later()
        val once = "Allow this stage once (y)"
        val open = checkNotNull(entry(a).prompt)
        val requests = a.prompts.size
        assertNull(vm.questionAdvice(a.server.id, "p1", open))
        assertEquals(1, a.leadAnswers("git status", once))
        // No navigation, feed refresh, or approval queue round between the write and the read.
        runBlocking { vm.waiting.batch.questionHints.refreshPermission(a.server.id, "p1", open) }
        assertEquals(once, vm.questionAdvice(a.server.id, "p1", open)?.answer)
        assertEquals(requests, a.prompts.size)
        assertTrue(a.keys.isEmpty())
        later()
        val drawn = vm.recommendations()
        assertTrue(drawn.picks.isEmpty())
        assertEquals(once, drawn.left.single().advice?.answer)
        question(a, stage(2))
        vm.questionsFeed.reread(entry(a).key)
        look()
        assertTrue(vm.recommendations().left.none { it.advice != null })
    }

    /** An agent's own permission dialog is an approval too. The advice is for this command and no other. */
    @Test fun aPermissionIsAdvisedOnWithItsWholeCommandAndNeverGoesWithTheOthers() = adviceRig {
        question(a, permission)
        look(); later()
        assertTrue(a.prompts.single(), "ls part1 part2" in a.prompts.single())
        assertEquals(1, a.leadAnswers("ls part1", "Yes"))
        later()
        val p: Prompt = checkNotNull(entry(a).prompt)
        assertEquals("Yes", vm.questionAdvice(a.server.id, "p1", p)?.answer)
        assertEquals("a yes to a permission is a tap of its own", 0, vm.recommendations().picks.size)
        question(a, permission.replace("ls part1 part2", "rm -r part1 part2"))
        vm.questionsFeed.reread(entry(a).key)
        look()
        assertNull("the next command", vm.questionAdvice(a.server.id, "p1", checkNotNull(entry(a).prompt)))
    }

    /** Two servers, one with a code: questions and requests, one Deny, one that changed, one without advice. */
    @Test fun oneTapAnswersQuestionsAndRequestsOnBothServers() = adviceRig {
        b.decideExit = 5
        question(a, menu); question(b, menu)
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3")
        b.ask("Q-4"); b.ask("Q-5")
        look(); later(); later()
        for (side in listOf(a, b)) side.leadAnswers("Which cleanup", "Keep everything")
        a.leadAnswers("Q-1", "yes"); a.leadAnswers("Q-2", "yes")
        b.leadAnswers("Q-4", "yes"); b.leadAnswers("Q-5", "no")
        later()
        val drawn = vm.recommendations()
        assertEquals(listOf("Approve", "Approve", "Approve", "Deny", "Keep everything", "Keep everything"), drawn.coordinator.map { it.answer }.sorted())
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { com.billmongan.herdrdroid.ui.RecommendedBar(vm, drawn, "list") } }
        rule.onNodeWithTag("recommended-count").assertTextContains("The coordinator recommends an answer to 2 questions and 4 approval requests.")
        rule.onNodeWithTag("recommended-others").assertTextContains("Makes Q-3. (no recommendation)", substring = true)
        a.ask("Q-2", command = "touch other.txt")
        vm.answerRecommended(drawn.coordinator)
        settle { listOf(a, b).all { s -> s.keys.any { "enter" in it } } && a.decided.isNotEmpty() && vm.waiting.batch.pending.size == 2 }
        assertEquals("no question waits for the code", listOf("down down down enter", "down down down enter"), listOf(a, b).map { it.keys.joinToString(" ") })
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        assertEquals(setOf("Q-4", "Q-5"), vm.waiting.batch.pending.map { it.row.item.id }.toSet())
        assertEquals("nothing was decided there yet", listOf("open", "open"), b.items.values.map { it.getString("status") })
        vm.waiting.batch.code("123456")
        settle { vm.recommendedRun.line != null }
        assertEquals("one code for both", 1, b.answers.size)
        assertEquals(listOf("approved", "denied"), listOf("Q-4", "Q-5").map { b.items.getValue(it).getString("status") })
        assertEquals(listOf("open", "open"), listOf("Q-2", "Q-3").map { a.items.getValue(it).getString("status") })
        assertTrue("${vm.recommendedRun.line}", vm.recommendedRun.line!!.let { it.startsWith("5 answered, 1 still open:") && "Makes Q-2." in it })
    }

    private fun AdviceRig.bar() = rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { com.billmongan.herdrdroid.ui.RecommendedBar(vm, vm.recommendations(), "list") } }
    private fun answerAll(of: String) = rule.onNodeWithTag("answer-coordinator").assertTextContains("Answer all with the coordinator's recommendations ($of)")

    /** The user: "I have yet to see this option in waiting for you". It is there before there is any advice, and advice moves it nowhere. */
    @Test fun theButtonIsThereFromTheFirstRequestAndStaysInItsPlace() = adviceRig {
        look(); bar()
        rule.onAllNodesWithTag("answer-coordinator").assertCountEquals(0)
        question(a, menu); a.ask("Q-1"); a.ask("Q-2")
        look(); rule.waitForIdle()
        answerAll("0 of 3 ready").assertIsNotEnabled()
        rule.onNodeWithTag("recommended-advice").assertTextContains(ADVICE_WAITING)
        val before = rule.onNodeWithTag("answer-coordinator").getUnclippedBoundsInRoot()
        later(); later(); rule.waitForIdle()
        rule.onNodeWithTag("recommended-advice").assertTextContains(ADVICE_WAITING)
        assertEquals(before, rule.onNodeWithTag("answer-coordinator").getUnclippedBoundsInRoot())
        a.leadAnswers("Which cleanup", "Keep everything"); a.leadAnswers("Q-1", "no")
        later(); rule.waitForIdle()
        answerAll("2 of 3, 1 left for you").assertIsEnabled()
        assertEquals(before, rule.onNodeWithTag("answer-coordinator").getUnclippedBoundsInRoot())
    }

    /** hd236 B2/M3: the card is already on screen when the minute ends, so the words must change with no touch and no new data. */
    @Test fun anOpenCardStopsPromisingWhenTheMinuteEnds() = adviceRig {
        question(a, menu); a.ask("Q-1")
        look(); later()
        vm.waiting.batch.advice.asked(a.server.id, setOf(vm.waiting.open().single().key))
        bar()
        rule.onNodeWithTag("recommended-advice").assertTextContains(ADVICE_WAITING)
        // Nothing else happens: only the clock moves past the minute (shifted, not idled for a real one).
        vm.waiting.batch.advice.clockShiftForTest = 61_000L
        rule.mainClock.advanceTimeBy(61_000)
        rule.waitForIdle()
        // The card on screen changes by itself: no touch, no new data, no other state.
        rule.onNodeWithTag("recommended-advice").assertTextContains("No recommendation yet", substring = true)
        val shown = vm.waiting.batch.advice.note(vm.waiting.open().single())
        assertTrue("the VM says so: $shown", shown != ADVICE_WAITING && shown != ADVICE_SOON)
    }

    /** hd236 B7: a recommendation the phone kept shows at once in Chat and in Waiting on you, also after the app starts again. */
    @Test fun savedAdviceShowsAtOnceInTheChatAndWaitingOnYouAfterARestart() {
        val seal = DraftSeal.seal
        val open = DraftSeal.open
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        val first = AdviceRig()
        try {
            first.question(first.a, menu); first.a.ask("Q-1")
            first.look(); first.later()
            assertEquals(1, first.a.leadAnswers("Which cleanup", "Keep everything"))
            first.later()
            val p = checkNotNull(first.entry(first.a).prompt)
            assertEquals("Keep everything", first.vm.questionAdvice(first.a.server.id, "p1", p)?.answer)
            // The server's own copy is gone: only what the phone kept is left.
            first.a.hints.deleteRecursively()
        } finally { first.ask.close() }
        val second = AdviceRig(first.a, first.b)
        try {
            second.look(); second.later()
            val p = checkNotNull(second.entry(second.a).prompt)
            assertEquals("the phone's saved advice", "Keep everything", second.vm.questionAdvice(second.a.server.id, "p1", p)?.answer)
            assertTrue("Waiting on you", second.vm.recommendations().coordinator.any { it.answer == "Keep everything" })
            rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) {
                WithQuestionAdvice(second.vm, second.a.server.id, "p1") {
                    PromptCard(p, "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
                }
                com.billmongan.herdrdroid.ui.RecommendedBar(second.vm, second.vm.recommendations(), "list")
            } }
            rule.onNodeWithText("Coordinator recommends: Keep everything").assertExists()
            rule.onNodeWithTag("recommended-count").assertTextContains("1 question", substring = true)
        } finally {
            second.ask.close()
            first.a.home.deleteRecursively(); first.b.home.deleteRecursively()
            DraftSeal.seal = seal; DraftSeal.open = open
        }
    }

    @Test fun agyFileAdviceWithWorkerInChat() = agyFileAdvice(true)
    @Test fun agyFileAdviceWithWorkerInWaiting() = agyFileAdvice(false)

    private fun agyFileAdvice(chat: Boolean) = adviceRig {
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.ALWAYS)
        a.workerAgent = "agy"
        a.plugins.listWorks = true
        a.plugins.herdr["herdrdroid.advice"] = FakePlugins.Entry("1.4.0", true, "/srv/advice")
        a.plugins.script = { command, _ ->
            val result = JSONObject().put("ok", true)
            if (command == "info") result.put("interface", 1).put("version", "1.4.0")
                .put("running", true).put("last_round", System.currentTimeMillis() / 1000)
            result
        }
        val screen = checkNotNull(AdviceRig::class.java.getResource("/screens/agy/captured-2.2.13-live/file-access.txt"))
            .readText().trimEnd() + " · 1 task(s) · /tasks"
        question(a, screen)
        look(); later()
        val prompt = checkNotNull(entry(a).prompt)
        val label = prompt.choices.first().label
        assertEquals(a.prompts.toString(), 1, a.leadAnswers("readme-probe.txt", label))
        later()
        assertEquals(label, vm.questionAdvice(a.server.id, "p1", prompt)?.answer)
        rule.setContent {
            if (chat) Column(Modifier.verticalScroll(rememberScrollState())) {
                WithQuestionAdvice(vm, a.server.id, "p1") {
                    PromptCard(prompt, "Agy", onChoice = {}, onKey = {}, onTypeAnswer = {})
                }
            } else Box(Modifier.width(360.dp).height(1900.dp)) { QuestionsScreen(vm) }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Coordinator recommends: $label").assertExists()
        assertTrue(a.keys.isEmpty())
    }

    @Test fun identicalWordsGetSeparateRequestsButAnUnknownPaneDoesNot() = adviceRig {
        for (id in listOf("Q-1", "Q-2", "Q-3")) {
            a.ask(id, command = "list files", digest = "a".repeat(64))
        }
        a.ask("Q-4", tab = "gone")
        look(); later()
        val lines = a.prompts.flatMap { it.lines() }.filter { it.startsWith("{\"id\":") }
        assertEquals(listOf("Q-1", "Q-2", "Q-3"), lines.map { JSONObject(it).getString("id") }.sorted())
        val missing = vm.waiting.open().single { it.item.id == "Q-4" }
        assertEquals(com.billmongan.herdrdroid.questions.ADVICE_UNSHARED, vm.waiting.batch.advice.note(missing))
        assertTrue(a.keys.isEmpty())
    }

    private fun AdviceRig.startAdvicePlugin(keys: JSONObject = JSONObject(), times: JSONObject = JSONObject(),
                                            stalled: JSONObject = JSONObject()) {
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.ALWAYS)
        a.plugins.listWorks = true
        a.plugins.herdr["herdrdroid.advice"] = FakePlugins.Entry("1.6.0", true, "/srv/advice")
        a.plugins.script = { command, _ ->
            JSONObject().put("ok", true).apply {
                if (command == "info") put("id", "herdrdroid.advice").put("interface", 1)
                    .put("version", "1.6.0").put("keys", keys).put("times", times).put("stalled", stalled)
                    .put("running", true).put("last_round", System.currentTimeMillis() / 1000)
            }
        }
        val service = vm.pluginChecks.recommendations
        service.refresh(a.server.id, force = true)
        settle { service.active(a.server.id) }
        assertTrue(service.active(a.server.id))
        assertTrue(a.prompts.isEmpty())
    }

    @Test fun thePhoneTakesOverOnlyRequestsTheWorkerNeverSent() = adviceRig {
        val keys = JSONObject()
        val times = JSONObject()
        val now = System.currentTimeMillis() / 1000
        for (id in listOf("Q-stalled", "Q-asked", "Q-answered")) {
            a.ask(id)
            val source = id + ":" + a.items.getValue(id).getString("digest")
            val hash = com.billmongan.herdrdroid.plugins.adviceHash(source)
            keys.put(hash, hash)
            times.put(hash, JSONArray().put(now).put(if (id == "Q-asked") now else 0L)
                .put(if (id == "Q-answered") now else 0L))
        }
        startAdvicePlugin(keys, times)
        look(); later(35)
        assertTrue(a.prompts.isEmpty())
        later(30); later(1)
        settle { a.prompts.isNotEmpty() }
        assertEquals(1, a.leadAnswers("Q-stalled", "no"))
        assertEquals(0, a.leadAnswers("Q-asked", "no"))
        assertEquals(0, a.leadAnswers("Q-answered", "no"))
        assertTrue(a.keys.isEmpty())
    }

    @Test fun theStallLineNamesTheCoordinatorAndTheSeconds() = adviceRig {
        question(a, menu)
        look()
        val prompt = checkNotNull(entry(a).prompt)
        val source = "p1:" + prompt.question.trim().replace(Regex("""[\s\p{Z}]+"""), " ")
        val hash = com.billmongan.herdrdroid.plugins.adviceHash(source)
        // The look above already asked the lead once; the plugin takes over from a clean slate.
        a.prompts.clear()
        startAdvicePlugin(JSONObject().put(hash, hash),
            JSONObject(), JSONObject().put(hash, JSONObject().put("reason", "busy").put("pane", "lead")
                .put("since", System.currentTimeMillis() / 1000 - 65)))
        assertTrue(vm.pluginChecks.recommendations.active(a.server.id))
        val note = vm.questionNote(a.server.id, "p1", prompt)
        assertTrue("the card says which coordinator and for how long, not the item's words: $note",
            note?.matches(Regex("The lead is busy \\(\\d+ s\\)\\.")) == true)
    }

    @Test fun aTrackedApprovalStaysWithThePlugin() = adviceRig {
        a.ask("Q-1")
        val source = "Q-1:" + a.items.getValue("Q-1").getString("digest")
        val hash = com.billmongan.herdrdroid.plugins.adviceHash(source)
        startAdvicePlugin(JSONObject().put(hash, hash))
        look(); later(35); later(1)
        assertEquals("Q-1", vm.waiting.open().single().item.id)
        assertTrue(vm.pluginChecks.recommendations.active(a.server.id))
        assertTrue(a.prompts.isEmpty())
        assertTrue(a.keys.isEmpty())
    }

    @Test fun fourUntrackedCardsGetAdviceOnceWithoutReopeningOrAnswering() = adviceRig {
        startAdvicePlugin()
        question(a, menu)
        for (id in 1..3) a.ask("Q-$id")
        look()
        assertEquals(3, vm.waiting.open().size)
        assertTrue(a.prompts.isEmpty())
        later(35); later(1)
        settle { a.prompts.size >= 2 }
        assertTrue(vm.pluginChecks.recommendations.active(a.server.id))
        assertEquals(1, a.leadAnswers("Which cleanup", "Keep everything"))
        for (id in 1..3) assertEquals(1, a.leadAnswers("Q-$id", "no"))
        later(2); later(2)
        assertEquals("Keep everything", vm.questionAdvice(a.server.id, "p1", checkNotNull(entry(a).prompt))?.answer)
        assertEquals(3, vm.waiting.open().count { vm.waiting.hintOf(it)?.coordinator == true })
        assertEquals(2, a.prompts.size)
        assertTrue(a.keys.isEmpty())
    }

    @Test fun workingClaudeQuestionInWordsGetsAdviceOnce() = adviceRig {
        startAdvicePlugin()
        a.worker.status = "working"
        look()
        val beans = checkNotNull(com.billmongan.herdrdroid.ui.TextQuestion.of(
            "The beds are dug.\n\nShall I plant the beans now?\n\n1. Yes, plant them\n2. No, wait for rain"))
        val pane = a.panes().single { it.id == "p1" }
        vm.prose.note(a.server.id, pane, beans, null)
        look(); later()
        assertEquals(1, a.leadAnswers("plant the beans", "Yes, plant them"))
        later()
        assertEquals(listOf("Yes, plant them"), vm.questionAdvice(a.server.id, pane.id, beans)?.answers)
        assertEquals(1, a.prompts.size)
        assertTrue(a.keys.isEmpty())
    }

    @Test fun activePluginWithoutTimingReportsTheMissingStatus() = adviceRig {
        startAdvicePlugin()
        a.ask("Q-1")
        look(); later()
        assertTrue(vm.pluginChecks.recommendations.active(a.server.id))
        val row = vm.waiting.open().single()
        assertEquals(com.billmongan.herdrdroid.questions.ADVICE_UNTRACKED, vm.waiting.batch.advice.note(row))
        assertTrue(a.keys.isEmpty())
    }

    @Test fun workingCodexQueueGetsOneNoticeEvenWithThePluginRunning() = adviceRig {
        startAdvicePlugin()
        val checkedWaiting = java.util.concurrent.atomic.AtomicBoolean()
        a.plugins.raw = { command, _ ->
            if (command == "waiting") checkedWaiting.set(true)
            null
        }
        a.workerAgent = "codex"
        a.worker.status = "working"
        a.worker.frame = """
            |? Which fruit should we plant?
            |  • Apples
            |  • Pears
            |
            |• Queued follow-up inputs
            |  ? 1 question · 8s
            |    shift+← to answer
        """.trimMargin()
        look(); later()
        assertTrue(vm.pluginChecks.recommendations.active(a.server.id))
        val prompt = checkNotNull(entry(a).prompt)
        assertTrue(prompt.codexQueued)
        val pane = checkNotNull(vm.paneOn(a.server.id, "p1"))
        assertEquals(com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU, pane.status)
        assertEquals(com.billmongan.herdrdroid.herdr.Status.WORKING, pane.sendStatus)
        assertEquals(EntryState.READY, entry(a).state)
        checkNotNull(vm.questionNote(a.server.id, "p1", prompt))
        settle { a.prompts.isNotEmpty() }
        assertEquals(1, a.leadAnswers("Which fruit", "Pears"))
        later()
        assertEquals(listOf("Pears"), vm.questionAdvice(a.server.id, "p1", prompt)?.answers)
        assertEquals(1, a.prompts.size)
        assertTrue("The scanner skips working panes", !checkedWaiting.get())
        assertTrue(a.keys.isEmpty())
    }

    /** hd236 "he is looking at it": a card with no recommendation pulls the running plugin, and the answer shows without a touch. */
    @Test fun aCardWithNoAdvicePullsThePluginAndShowsTheAnswerWithoutATouch() = adviceRig {
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.ALWAYS)
        a.plugins.listWorks = true
        a.plugins.herdr["herdrdroid.advice"] = FakePlugins.Entry("1.2.0", true, "/srv/advice")
        val pid = "P-" + "a".repeat(16)
        val digest = "a".repeat(64)
        val pulls = mutableListOf<String>()
        lateinit var asked: String
        a.plugins.raw = { command, _ -> if (command == "waiting")
            "```json\n" + JSONObject().put("id", pid).put("pane", "p1").put("question", asked).put("digest", digest) + "\n```" else null }
        a.plugins.script = { command, body -> when (command) {
            "info" -> JSONObject().put("ok", true).put("interface", 1).put("running", true).put("last_round", System.currentTimeMillis() / 1000)
            "now" -> {
                pulls += body.optString("id")
                val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
                java.io.File(folder, "$pid.json").writeText(JSONObject().put("v", 2).put("id", pid).put("digest", digest)
                    .put("pane", "p1").put("question", asked).put("answer", "Keep everything").put("reason", "It fits the plan.").put("by", "lead").toString())
                JSONObject().put("ok", true)
            }
            else -> JSONObject().put("ok", true)
        } }
        question(a, menu); look()
        asked = checkNotNull(entry(a).prompt).question
        assertEquals(ADVICE_WAITING, vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
        // The same card in the same minute pulls nothing again.
        vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt))
        settle { vm.questionAdvice(a.server.id, "p1", checkNotNull(entry(a).prompt)) != null }
        assertEquals(listOf(pid), pulls)
        val p = checkNotNull(entry(a).prompt)
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) {
            WithQuestionAdvice(vm, a.server.id, "p1") { PromptCard(p, "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}) }
        } }
        rule.onNodeWithText("Coordinator recommends: Keep everything").assertExists()
    }

    /** hd236: a plugin with no `now` answers nothing, and the card is no worse for it. */
    @Test fun anOlderPluginWithoutNowIsLeftAlone() = adviceRig {
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.ALWAYS)
        a.plugins.listWorks = true
        a.plugins.herdr["herdrdroid.advice"] = FakePlugins.Entry("1.1.0", true, "/srv/advice")
        val pid = "P-" + "a".repeat(16)
        lateinit var asked: String
        a.plugins.raw = { command, _ -> if (command == "waiting")
            "```json\n" + JSONObject().put("id", pid).put("pane", "p1").put("question", asked).put("digest", "a".repeat(64)) + "\n```" else null }
        question(a, menu); look()
        asked = checkNotNull(entry(a).prompt).question
        assertEquals(ADVICE_WAITING, vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
        // Let the pull run, but do not idle far enough to make the question late.
        repeat(3) { ask.idle(); Thread.sleep(20) }
        assertEquals(ADVICE_WAITING, vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
    }

    /** Bill 2026-12-26: "It shouldn't say on the way except for that brief moment when it is considering." Sixty seconds, not five minutes; after that the card says who holds it and still asks once more. */
    @Test fun onTheWayLastsOnlySixtySecondsThenSaysWhoHoldsIt() = adviceRig {
        question(a, menu); a.ask("Q-1")
        look(); later()
        val row = vm.waiting.open().single()
        // Sent for certain: Answers232Test marks it the same way, so the card's words depend only on the clock.
        vm.waiting.batch.advice.asked(a.server.id, setOf(row.key))
        assertEquals(ADVICE_WAITING, vm.waiting.batch.advice.note(row))
        later(38)
        assertEquals("still inside the minute", ADVICE_WAITING, vm.waiting.batch.advice.note(row))
        // Re-reads must not restart the minute: the clock is the first read, not this one.
        var late: String? = null
        repeat(12) { later(10); late = vm.waiting.batch.advice.note(row) }
        assertTrue("gone by two minutes of reads, was [$late]", late != ADVICE_WAITING && late != ADVICE_SOON)
        assertTrue("the promise is gone after the minute: $late", late != ADVICE_WAITING && late != ADVICE_SOON)
        assertTrue("says who holds it: $late", late!! == ADVICE_LATE || late.startsWith("No recommendation yet: "))
        assertEquals(2, a.prompts.size)
    }

    @Test fun afterFiveMinutesItSaysSoAndAsksOnceMore() = adviceRig {
        question(a, menu); a.ask("Q-1")
        look(); later(); later()
        assertEquals(2, a.prompts.size)
        val row = vm.waiting.open().single()
        val p = checkNotNull(entry(a).prompt)
        /** The card may say the late word or the plain state; what it may not do at either minute is promise "on its way". */
        fun honest() = vm.waiting.batch.advice.note(row).let { it != ADVICE_WAITING && it != ADVICE_SOON } &&
            vm.questionNote(a.server.id, "p1", p).let { it == null || it != ADVICE_WAITING && it != ADVICE_SOON }
        later(200)
        assertTrue("the promise is gone after the minute", honest())
        later(120); later(30); later(70)
        assertTrue(honest())
        assertEquals("each once more", 4, a.prompts.size)
        later(400); later(400)
        assertEquals("and no more", 4, a.prompts.size)
        assertTrue(honest())
        assertEquals("a late answer still counts", 2, a.leadAnswers("Which cleanup", "Keep everything"))
        later()
        assertEquals("Keep everything", vm.recommendations().coordinator.single().answer)
    }

    @Test fun reviewNamesTheCoordinatorAsTheAgentThatFiledTheRequest() = adviceRig {
        a.ask("Q-1", tab = "t9")
        look(); later()
        assertEquals(1, a.leadAnswers("Q-1", "no"))
        later()
        bar()
        rule.onNodeWithText("the agent that asks", substring = true).assertExists()
        assertTrue(a.decided.isEmpty())
    }

    @Test fun aSingleMissingRoundDoesNotForgetTheBackupOrRepeatTheNotice() = adviceRig {
        val server = a.server.id
        val prefs = vm.getApplication<android.app.Application>().getSharedPreferences("question-advice", 0)
        val key = "question:digest"
        prefs.edit().putStringSet(server, setOf(key, "again $key")).putString("$server:$key", "worker").apply()
        val hints = vm.waiting.batch.questionHints
        hints.forgetClosed(server, emptySet())
        hints.forgetClosed(server, setOf(key))
        hints.forgetClosed(server, emptySet())
        assertEquals("worker", prefs.getString("$server:$key", null))
        assertEquals(setOf(key, "again $key"), prefs.getStringSet(server, null))
        hints.forgetClosed(server, emptySet())
        assertFalse(prefs.contains("$server:$key"))
        assertTrue(prefs.getStringSet(server, null).orEmpty().isEmpty())
    }

    @Test fun backupReplySurvivesHandoffOnlyForTheOpenQuestion() = adviceRig {
        a.settings = JSONObject("""{"order":["lead","worker"]}""")
        a.lead.status = "blocked"
        a.lead.frame = menu.replace("(Recommended)", "")
        look(); later()
        val p = checkNotNull(vm.questionsFeed.entries.single { it.source.pane.id == "p9" }.prompt)
        val prefs = vm.getApplication<android.app.Application>().getSharedPreferences("question-advice", 0)
        val key = prefs.all.keys.single { it.startsWith("${a.server.id}:") }
        assertEquals("worker", prefs.getString(key, null))
        a.coordinator = AdviceSide.Row("p8", "t8", "next", "idle", "Done.\n❯ ")
        assertEquals(1, a.leadAnswers("Which cleanup", "Keep everything", by = "worker"))
        later()
        val reply = checkNotNull(vm.questionAdvice(a.server.id, "p9", p))
        assertEquals("Keep everything", reply.answer)
        assertTrue(reply.reason.startsWith("worker recommends"))
        a.lead.status = "idle"
        a.lead.frame = "Done.\n❯ "
        look(); later()
        assertFalse(prefs.contains(key))
    }

    @Test fun aPublicOnlyWorkerNeverGetsTheCoordinatorsDialog() = adviceRig {
        a.settings = JSONObject("""{"order":["lead","worker"],"public_only":["worker"]}""")
        a.lead.status = "blocked"
        a.lead.frame = menu.replace("(Recommended)", "")
        look(); later()
        val p = checkNotNull(vm.questionsFeed.entries.single { it.source.pane.id == "p9" }.prompt)
        assertEquals(ADVICE_OWN, vm.questionNote(a.server.id, "p9", p))
        assertTrue(a.prompts.isEmpty())
    }

    @Test fun eachReasonForNoAdviceHasItsWords() = adviceRig {
        a.ask("Q-1"); a.ask("Q-2", tab = "t9")
        question(a, menu); look()
        val (other, own) = vm.waiting.open().sortedBy { it.item.id }
        fun note() = vm.waiting.batch.advice.note(other)
        val p = checkNotNull(entry(a).prompt)
        assertEquals(ADVICE_WAITING, note())
        assertEquals("what stops one does not hide what the others wait for", ADVICE_WAITING, vm.recommendations().note)
        assertEquals(ADVICE_WAITING, vm.waiting.batch.advice.note(own))
        assertNotNull(vm.questionAdvice(a.server.id, "p9", p))
        assertNull(vm.questionNote(a.server.id, "p9", p))
        val unmarked = p.copy(choices = p.choices.map { it.copy(label = it.label.replace("(Recommended)", "")) })
        assertEquals(ADVICE_OWN, vm.questionNote(a.server.id, "p9", unmarked))
        assertEquals(ADVICE_LEFT_OUT, vm.questionNote(a.server.id, "p1", p.copy(question = "Enter the 6 digit code")))
        val file = vm.coordinatorSync.files.getValue(a.server.id)
        vm.coordinatorSync.files[a.server.id] = file.copy(paused = true)
        assertEquals(ADVICE_PAUSED, note())
        vm.coordinatorSync.files[a.server.id] = file
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(app, true)
        assertEquals(ADVICE_QUIET, note())
        com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(app, false)
        ask.state("panes", a.panes().map { if (it.id == "p9") it.copy(quotaHold = com.billmongan.herdrdroid.herdr.PaneQuotaHold(null, java.time.Instant.EPOCH)) else it })
        assertEquals(ADVICE_QUOTA, note())
        assertEquals(ADVICE_QUOTA, vm.questionNote(a.server.id, "p1", p))
    }

    /** "Only when it isn't busy", as before 2.3.4: it waits, says so, and a tap on the line leads to the setting. */
    @Test fun inTheSecondModeOnlyAnIdleCoordinatorIsAsked() = adviceRig {
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.IDLE)
        a.ask("Q-1"); question(a, menu)
        look(); later(); later(400)
        assertEquals(emptyList<String>(), a.prompts)
        assertEquals("also after five minutes: nobody asked it yet", ADVICE_BUSY, vm.recommendations().note)
        assertEquals(ADVICE_BUSY, vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) {
            com.billmongan.herdrdroid.ui.RecommendedBar(vm, vm.recommendations(), "list")
            ApprovalForm(vm, "chat", vm.waiting.open(), 1900.dp)
        } }
        for (tag in listOf("recommended-advice", "ask-advice")) {
            vm.screen = Screen.Tabs
            rule.onNodeWithTag(tag).performScrollTo().assertTextContains(ADVICE_BUSY).performClick()
            rule.waitForIdle()
            val opened = rule.runOnIdle { vm.screen }
            assertTrue("$tag opened a screen", opened is Screen.Plugin)
            assertEquals("the Coordinator recommendations page", com.billmongan.herdrdroid.plugins.AppPlugin.ADVICE.key,
                (opened as? Screen.Plugin)?.plugin)
        }
        a.lead.status = "idle"; a.lead.frame = "❯ "; a.lead.title = ""
        later(); later()
        assertEquals("both kinds, now that it is idle", 2, a.prompts.size)
    }

    /** Never: nothing is asked and nothing shows, also of advice that is there already. The agents' own suggestions stay. */
    @Test fun neverAsksNothingShowsNothingAndCanBeChangedWhileSomethingWaits() = adviceRig {
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.NEVER)
        a.ask("Q-1"); a.ask("Q-2"); a.suggest("Q-2"); question(a, menu)
        look(); later(); later()
        assertEquals(emptyList<String>(), a.prompts)
        fun quiet() {
            val r = vm.recommendations()
            assertEquals("no button or line of the coordinator's; the agents' own may stay", Triple(0, 0, null), Triple(r.total, r.coordinator.size, r.note))
            assertEquals(listOf(null, null), vm.waiting.open().map(vm.waiting.batch.advice::note))
            assertNull(vm.questionNote(a.server.id, "p1", checkNotNull(entry(a).prompt)))
        }
        quiet()
        assertNotNull("the agent's own", vm.waiting.hintOf(vm.waiting.open().single { it.item.id == "Q-2" }))
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { ApprovalForm(vm, "chat", vm.waiting.open().filter { it.item.id == "Q-1" }, 1900.dp) } }
        rule.onAllNodesWithTag("ask-advice").assertCountEquals(0)
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.ALWAYS)
        later(); later()
        assertEquals("asked at once after the change", 2, a.prompts.size)
        rule.waitForIdle()
        rule.onNodeWithTag("ask-advice").assertTextContains(ADVICE_WAITING)
        a.leadAnswers("Q-1", "no"); a.leadAnswers("Which cleanup", "Keep everything")
        later()
        assertEquals(2, vm.recommendations().coordinator.size)
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.NEVER)
        quiet()
        assertEquals(0, vm.recommendations().coordinator.size)
        vm.changeCoordinatorAdvice(a.server.id, AdviceMode.ALWAYS)
        later()
        assertEquals("not asked again", listOf(2, 2), listOf(a.prompts.size, vm.recommendations().coordinator.size))
    }

    /** One server off and one on: the line of the bar leads to the setting. */
    @Test fun theBarNamesAServerThatIsSwitchedOff() = adviceRig {
        a.ask("Q-1"); b.ask("Q-2")
        vm.changeCoordinatorAdvice(b.server.id, AdviceMode.NEVER)
        look(); later()
        a.leadAnswers("Q-1", "no")
        later(); bar()
        answerAll("1 of 1")
        vm.screen = Screen.Tabs
        rule.onNodeWithTag("recommended-advice").performScrollTo().assertTextContains(ADVICE_OFF).performClick()
        rule.waitForIdle()
        // 2.3.6: the recommendations have their own page now.
        val opened = rule.runOnIdle { vm.screen }
        assertTrue(opened is Screen.Plugin)
        assertEquals(com.billmongan.herdrdroid.plugins.AppPlugin.ADVICE.key, (opened as Screen.Plugin).plugin)
    }

    /** The old switch, turned off by hand, is Never now. On or untouched is Always. */
    @Test fun theOldSwitchKeepsItsMeaning() {
        com.billmongan.herdrdroid.store.AppPrefs(androidx.test.core.app.ApplicationProvider.getApplicationContext()).coordinatorAdviceOff = setOf("fixture-b")
        adviceRig {
            assertEquals(listOf(AdviceMode.ALWAYS, AdviceMode.NEVER), listOf(a, b).map { vm.coordinatorAdvice(it.server.id) })
        }
    }

    @Test fun theQuestionCardSaysWhyThereIsNoButtonYet() = adviceRig {
        question(a, menu); look()
        val p = checkNotNull(entry(a).prompt)
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { WithQuestionAdvice(vm, a.server.id, "p1") {
            PromptCard(p, "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
        } } }
        rule.onNodeWithTag("question-advice").assertTextContains(ADVICE_WAITING)
        later(); rule.waitForIdle()
        rule.onNodeWithTag("question-advice").assertTextContains(ADVICE_WAITING)
    }
}
