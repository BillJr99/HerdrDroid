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
import com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.questions.ADVICE_WAITING
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.answerRecommended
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    val worker = Row("p1", "tab", "worker", "idle", "Done.\n❯ ")
    val lead = Row("p9", "t9", "lead", "working", "✳ Working… (12s)\n❯ ", "◑ A long turn")
    private val rows = listOf(worker, lead)
    /** Whether the coordinator's file is there. */
    var named = true
    val prompts = mutableListOf<String>()
    val keys = mutableListOf<String>()
    /** So many times the computer has no free channel for an answer: it never runs. */
    var noPlace = 0
    var askedForAPlace = 0
    /** Runs right after such a refusal. */
    var afterNoPlace: (() -> Unit)? = null
    private fun refused(): ExecResult? = if (noPlace <= 0) null else {
        noPlace--; askedForAPlace++; afterNoPlace?.invoke()
        ExecResult(com.billmongan.herdrdroid.herdr.NO_CHANNEL, "", "The computer is busy.")
    }
    private fun json(r: Row) = """{"pane_id":"${r.id}","workspace_id":"w1","tab_id":"${r.tab}","agent":"claude","agent_status":"${r.status}","terminal_title":"${r.title}","cwd":"/work","terminal_id":"t-${r.id}-${server.id}","scroll":{"offset_from_bottom":0}}"""
    private fun ok(out: String) = ExecResult(0, out, "")
    fun panes(): List<Pane> = runBlocking { client.panes() }

    override suspend fun bulk(command: String): ExecResult = if ("@@herdrdroid@@" in command)
        ok(rows.filter { "@@herdrdroid@@${it.id}" in command }.joinToString("\n") { "@@herdrdroid@@${it.id}\n${it.frame}" })
    else ok("""{"result":{"panes":[${rows.joinToString(",", transform = ::json)}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[${rows.joinToString(",") { """{"tab_id":"${it.tab}","label":"${it.label}"}""" }}]}}""")

    override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = when {
        command.endsWith(" - privacy") -> ok("""{"ok":true,"agents":[],"tmp":[],"private":["hermes"]}""")
        "coordinator.json" in command -> ok(if (named) """{"version":1,"coordinator":"lead","pane_id":"p9"}""" else "null")
        "__workcounts__" in command -> ok("""{"ok":true,"busy":{"p1":0,"p9":0}}""")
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
            "'agent' 'prompt'" in command -> { prompts += command.substringAfter("'${r.id}' '").removeSuffix("'").replace("'\\''", "'"); ok("") }
            "'pane' 'get'" in command -> ok("""{"result":{"pane":${json(r)}}}""")
            "'pane' 'read'" in command -> ok(r.frame)
            "'pane' 'send-keys'" in command -> {
                keys += command.substringAfter("'${r.id}' ").replace("'", "")
                if ("enter" in keys.last()) { r.frame = "Done.\n❯ "; r.status = "idle" }
                ok("")
            }
            else -> super.immediate(command, timeoutSeconds, expectedConnection)
        }
    }

    /** What the coordinator does with a notice: it writes [answer] for every question or request in it whose text has [about]. */
    fun leadAnswers(about: String, answer: String, reason: String = "It fits the plan."): Int {
        val folder = java.io.File(hints, "coordinator").apply { mkdirs() }
        val asked = prompts.flatMap { it.lines() }.filter { it.startsWith("{\"") && about in it }.map(::JSONObject)
        for (o in asked) java.io.File(folder, "${o.getString("id")}.json").writeText(
            JSONObject().put("v", 1).put("id", o.getString("id")).put("digest", o.getString("digest")).put("answer", answer).put("reason", reason).put("by", "lead").toString())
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

    /** Why nothing ever showed: a coordinator in a turn was never asked. No plugin is installed on either server here. */
    @Test fun aQuestionReachesAWorkingCoordinatorOnceAndItsAnswerComesBack() = adviceRig {
        question(a, menu); question(b, menu)
        look()
        assertEquals(EntryState.READY, entry(a).state)
        assertEquals("not at once", emptyList<String>(), a.prompts + b.prompts)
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

    @Test fun whatComesWhileTheCoordinatorWorksGoesInOneMessage() = adviceRig {
        a.ask("Q-1")
        look(); later()
        assertEquals(1, a.prompts.size)
        a.ask("Q-2"); look()
        a.ask("Q-3"); look()
        later()
        assertEquals("less than a minute after the first", 1, a.prompts.size)
        later(45)
        assertEquals(2, a.prompts.size)
        assertTrue(a.prompts.last(), "\"Q-2\"" in a.prompts.last() && "\"Q-3\"" in a.prompts.last() && "\"Q-1\"" !in a.prompts.last())
    }

    @Test fun nothingIsAskedOrSaidWithoutACoordinatorOrWithTheSwitchOff() = adviceRig {
        a.named = false
        question(a, menu); a.ask("Q-1")
        b.ask("Q-2"); vm.changeCoordinatorAdvice(b.server.id, false)
        look(); later(); later()
        assertEquals(emptyList<String>(), a.prompts + b.prompts)
        assertNull(vm.recommendations().note)
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { ApprovalForm(vm, "chat", vm.waiting.open(), 1900.dp) } }
        rule.onAllNodesWithTag("ask-advice").assertCountEquals(0)
        rule.onAllNodesWithTag("send-recommended").assertCountEquals(0)
    }

    /** The request goes as it is listed: a hidden part stays hidden, and the coordinator is told so. */
    @Test fun aRequestIsAskedAboutWithItsMaskedPartStillMasked() = adviceRig {
        a.ask("Q-1", command = "tool --key [masked] run"); a.items.getValue("Q-1").put("masked", true)
        a.ask("Q-2", tab = "t9")
        look(); later()
        val line = JSONObject(a.prompts.single().lines().single { it.startsWith("{\"id\":\"Q-1\"") })
        assertEquals("tool --key [masked] run", line.getString("command"))
        assertEquals(true, line.getBoolean("masked"))
        assertEquals(listOf("/work/demo", "Makes Q-1.", a.items.getValue("Q-1").getString("digest")), listOf("cwd", "summary", "digest").map(line::getString))
        assertTrue("its own request is not for it", "Q-2" !in a.prompts.single())
        a.leadAnswers("Q-1", "yes")
        later()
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
}
