package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuestionCaptures
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.WidgetState
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.ChatCodec
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.PaneAttention
import com.billmongan.herdrdroid.ui.Palette
import com.billmongan.herdrdroid.ui.TextQuestion
import com.billmongan.herdrdroid.ui.look
import com.billmongan.herdrdroid.ui.paneAttention
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** 2.2.33 (the user: "When an agent asks a question in prose in chat have it show as waiting on me"). Every message here is invented. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ProseQuestions2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val agents = listOf("claude", "codex", "pi", "omp", "opencode", "agy", "grok")

    /** A finished message that waits for you, and what its buttons send. */
    private val asks = mapOf(
        "The beds are dug. Want me to plant the beans now?" to listOf("Yes", "No"),
        "The beds are dug.\n\nShould I plant the beans now? I'll wait for your word." to listOf("Yes", "No"),
        "The beds are dug.\n\nShould I plant the beans now?\n\nNothing is planted until then." to listOf("Yes", "No"),
        "Both seed lists are ready. Should I order the beans or the peas?" to listOf("Order the beans", "The peas"),
        "The gate is primed. Do you want it red, green, or blue? Either is fine." to emptyList(),
        "The gate is primed. Would you prefer red, green, or blue?" to listOf("Red", "Green", "Blue"),
        "Should I water today or wait for the rain?" to listOf("Water today", "Wait for the rain"),
        "Two ways to do it.\n\n1. Dig by hand\n2. Rent a tiller\n\nWhich do you want?" to listOf("1. Dig by hand", "2. Rent a tiller"),
        "Which bed first?\n\n1. The north bed\n2. The south bed\n3. Neither" to listOf("1. The north bed", "2. The south bed", "3. Neither"),
        "Which bed first?\n\n1. The north bed\n2. The south bed\n\nLet me know." to listOf("1. The north bed", "2. The south bed"),
        "I need two answers from you:\n\n1. How deep should the trench be?\n2. Is gravel fine for the path?" to emptyList(),
        "The pump is in. How long should it run each day?" to emptyList(),
        "The pump is in. How long should it run each day? Should it stop at night?" to emptyList(),
        "The shed is painted. Is it fine to hang the door before it is fully dry?" to listOf("Yes", "No"),
        "Once the paint is dry, should the second load come on Friday?" to listOf("Yes", "No"),
        "Can you send me the name of the rose by the gate?" to emptyList(),
        "What should I call the new bed? My suggestion is \"North\"." to emptyList(),
        "The timer is set to six. OK to switch the pump on?" to listOf("Yes", "No"),
        // 2.2.33: the last sentence of a long paragraph, plain or in bold, wrapped on a narrow screen.
        "I dug the three beds, raked out the stones, mixed in the compost from the far heap and watered everything twice before noon. Should I plant the beans along the north fence now?" to listOf("Yes", "No"),
        "The beds are dug, raked and watered, and the compost from the far heap is mixed in. **Should I plant the beans along the north fence now?**" to listOf("Yes", "No"),
        // 2.3.0: the last paragraph of a long report, alone or with one short line after it.
        REPORT + "Should I choose \"Allow once\" on the pump's prompt so the full watering can start?" to listOf("Yes", "No"),
        REPORT + "Want me to split the beds into eight parts, balanced by size?" to listOf("Yes", "No"),
        REPORT + "Do you want me to add these to the plan, in this order: beans, peas, leeks, then kale?" to listOf("Yes", "No"),
        REPORT + "Want me to split the beds into eight parts?\n\nNothing changes until you say so." to listOf("Yes", "No"),
    )

    /** Ends without a question that waits for you. */
    private val quiet = listOf(
        "The beds are dug and the beans are in.",
        "Why did the pump stop? The filter was full, so I cleaned it.",
        "Why did the pump stop?",
        "You asked \"Should I plant the beans now?\" and I did.",
        "Want me to plant the beans? I went ahead, since you said so earlier.",
        "All the beds are watered. Anything else?",
        "All the beds are watered. Is there anything else you would like me to do?",
        "The plan is written. Does that help?",
        "The plan is written. Any questions?",
        "The roof is done. What would you like to work on next?",
        "Can this pump lift water that high? Yes, it can, with the longer hose.",
        "[FROM:north] The beds are dug. Should I plant the beans now?",
        "[TO:south] Which bed do you want first?",
        "A pump that runs without water, who knows? It went well today.",
        "Things I looked at:\n\n- Does the pump start?\n- Does the hose leak?\n\nBoth are fine.",
        "Should I plant now? The rain came first, so the beans went in on Monday.",
        "The question was whether to dig or to till. I dug.",
    )
    /** Marks that only a log has. */
    private val quietInLog = listOf(
        "The sign says:\n\n```\nShould I water the beds?\n```",
        "The note on the door said:\n\n> Should I water the beds?",
        "I ran this:\n\n```\necho \"continue?\"\n```\n\nIt printed one line.",
    )

    private companion object {
        /** A long answer: headings, a table, bullets. */
        const val REPORT = "## The beds\n\nAll three were measured today.\n\n| Bed | Size |\n|---|---|\n| North | 4 m |\n| South | 6 m |\n\n" +
            "### What is left\n\n- The hose leaks at the tap.\n- The south bed needs compost.\n\nThe rest is done.\n\n"
    }

    private fun drawn(text: String, width: Int): List<String> = text.split("\n").flatMap { line ->
        val indent = if (line.matches(Regex("""\d\. .*"""))) "   " else if (line.startsWith("- ")) "  " else ""
        val out = mutableListOf<String>()
        var row = ""
        for (word in line.split(" ")) {
            if (row.isNotEmpty() && row.length + word.length + 1 > width - 4) { out += row; row = indent + word } else row = if (row.isEmpty()) word else "$row $word"
        }
        out + row
    }

    /** [message] as [agent] leaves it on its screen (simulated), over the agent's recorded input box. */
    private fun screen(agent: String, message: String, width: Int, before: String = ""): String {
        val mark = when (agent) { "claude" -> "● "; "codex" -> "• "; "muse" -> "◆ "; else -> "  " }
        val rows = (if (before.isEmpty()) emptyList() else listOf("❯ $before", "")) + drawn(message, width).mapIndexed { i, r -> if (r.isEmpty()) "" else (if (i == 0) mark else "  ") + r }
        val rule = "─".repeat(width)
        if (agent == "claude") return (rows + listOf("", "✻ Baked for 41s", "", rule, "❯ ", rule, "  ⏵⏵ auto mode on")).joinToString("\n")
        val live = checkNotNull(javaClass.getResource("/screens/$agent/live-2026-11-20-composer/empty.ansi")).readText().replace("\r", "").trimEnd().lines()
        val plain = live.map { stripAnsi(it).trimEnd() }
        fun ruleRow(n: Int) = plain.indices.filter { plain[it].startsWith("─".repeat(20)) }.let { it[it.size - n] }
        val from = when (agent) {
            "codex" -> plain.indexOfLast { it.startsWith("›") }
            "opencode" -> plain.indexOfLast { it.contains("377.3 tok/s") }
            "grok" -> plain.indexOfLast { it.trimStart().startsWith("╭──") }
            "omp" -> plain.indexOfLast { it.startsWith(" π ") }
            "copilot" -> plain.indexOfLast { it.startsWith("╻") }
            "kiro" -> ruleRow(1)
            else -> ruleRow(2)
        }
        // OpenCode's side panel stands right of the chat; cut off above, it is no longer the one the app knows.
        return (rows + "" + if (agent == "opencode") plain.drop(from).map { it.take(94).trimEnd() } else live.drop(from)).joinToString("\n")
    }

    private fun pane(agent: String = "claude", status: Status = Status.DONE, id: String = "w1:p2", terminal: String = "t2") =
        Pane(id, "w1:t2", "w1", agent, status, "", "/garden", tabLabel = "beds", terminalId = terminal)

    @Test fun everyAgentsQuestionIsFoundInItsLogAndOnItsScreen() {
        val failures = mutableListOf<String>()
        for (agent in agents) for ((message, sends) in asks) {
            val items = listOf(UserItem("u", "go on"), TextItem("t", message))
            val seen = mapOf("log" to TextQuestion.inLog(items)) + listOf(60, 120).associate { w -> "screen $w" to ProseQuestions.questionOf(null, screen(agent, message, w), pane(agent)).first }
            for ((where, q) in seen) if (q?.waits != true || q.choices.map { it.send } != sends) failures += "$agent $where \"${message.take(60)}\": ${q?.waits} ${q?.questions} ${q?.choices?.map { it.send }}"
        }
        assertTrue("${failures.size} missed\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun theOtherAgentsInputBoxesAreNoPartOfTheMessage() {
        val message = "The beds are dug.\n\nShould I plant the beans now?"
        val missed = listOf("copilot", "hermes", "kiro", "muse", "vibe").filter { ProseQuestions.questionOf(null, screen(it, message, 100), pane(it)).first?.question != "Should I plant the beans now?" }
        assertEquals(emptyList<String>(), missed)
    }

    @Test fun noAgentIsSaidToWaitForAnythingElse() {
        val failures = mutableListOf<String>()
        for (agent in agents) {
            for (message in quiet + quietInLog) TextQuestion.inLog(listOf(UserItem("u", "go on"), TextItem("t", message)))?.takeIf { it.waits }?.let { failures += "$agent log \"${message.take(60)}\": ${it.questions}" }
            for (message in quiet) for (w in listOf(60, 120))
                ProseQuestions.questionOf(null, screen(agent, message, w), pane(agent)).first?.takeIf { it.waits }?.let { failures += "$agent screen $w \"${message.take(60)}\": ${it.questions}" }
        }
        assertTrue("${failures.size} false\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** Another agent started the turn: it gets the answer, not you. The card may show, nobody is said to wait. */
    @Test fun aQuestionBackToAnotherAgentIsNotYours() {
        val message = asks.keys.first()
        val q = TextQuestion.inLog(listOf(UserItem("u", "[FROM:north] dig the beds"), TextItem("t", message)))
        assertFalse(checkNotNull(q).waits)
        assertFalse(checkNotNull(TextQuestion.onScreen(screen("claude", message, 80, before = "[FROM:north] dig the beds"), "claude")).waits)
        assertTrue(checkNotNull(TextQuestion.onScreen(screen("claude", message, 80, before = "dig the beds"), "claude")).waits)
    }

    @Test fun severalQuestionsAreOneCardWithoutOneTapAnswers() {
        val q = checkNotNull(TextQuestion.of("The pump is in. How long should it run each day? Should it stop at night?"))
        assertEquals(listOf("How long should it run each day?", "Should it stop at night?"), q.questions)
        assertEquals("How long should it run each day?", q.words)
        assertTrue(q.choices.isEmpty())
    }

    /** The log of a pane that was not open can be old: what its screen shows counts. */
    @Test fun anOldLogDoesNotDecide() {
        val old = listOf(UserItem("u", "dig"), TextItem("t1", "The beds are dug. Want me to plant the beans now?"))
        val now = screen("claude", "The beans are in.", 80)
        assertNull(ProseQuestions.questionOf(old, now, pane()).first)
        val (q, item) = ProseQuestions.questionOf(old, screen("claude", "The beds are dug. Want me to plant the beans now?", 80), pane())
        assertEquals("t1", item)
        assertNotNull(q)
        assertNull("answered in the log", ProseQuestions.questionOf(old + UserItem("u2", "yes"), screen("claude", "The beds are dug. Want me to plant the beans now?", 80), pane()).first)
    }

    // ---- where it shows, and when it goes ----

    private val server = Server(id = "far", name = "Far", host = "127.0.0.1", port = 3, user = "demo", herdrPath = "herdr")

    private class Far(server: Server) : Herdr.Commands {
        override var connection: Any = Any()
        var screen = ""
        /** What its log reader answers; null: it can't be read. */
        var log: String? = null
        var inputs = 0
        /** The connection breaks on every read. */
        var broken = false
        val run = mutableListOf<String>()
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, "herdr", Backend.TUI, null, this)
        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)
        /** Runs while a read waits for its slot, as [HerdrSsh.execInput] has it. */
        var queued: () -> Unit = {}
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            queued()
            if (kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.StillWanted]?.ok?.invoke() == false) throw com.billmongan.herdrdroid.ssh.StillWanted.No()
            inputs++; return ExecResult(if (log == null) 1 else 0, log.orEmpty(), "")
        }
        /** Runs while a screen that was read is on its way back. */
        var onTheWay: (() -> Unit)? = null
        private fun answer(command: String): ExecResult {
            run += command
            if (broken) throw java.io.IOException("broken")
            val read = screen
            if ("'pane' 'read'" in command) onTheWay?.also { onTheWay = null }?.invoke()
            return ExecResult(0, read, "")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun away(panes: List<Pane>, test: (AppViewModel, Far, (List<Pane>) -> Unit) -> Unit) {
        val vm = AppViewModel(app)
        try {
            val far = Far(server)
            val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
            (Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }.get(fleet) as MutableMap<String, Pair<HerdrSsh, Herdr>>)[server.id] = far.ssh to far.client
            val states = Fleet::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }.get(fleet) as MutableState<Map<String, FleetState>>
            AppViewModel::class.java.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
            (AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>).value = listOf(server)
            val list = { now: List<Pane> -> states.value = mapOf(server.id to FleetState(server, now, null, 0L, complete = true)); vm.prose.listed(server.id, now, complete = true) }
            list(panes)
            test(vm, far, list)
        } finally {
            vm.clearForTest()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private val question = "The beds are dug. Want me to plant the beans now?"

    @Test fun aPaneOnAnotherServerThatWasNeverOpenedShowsInEveryList() = away(listOf(pane())) { vm, _, list ->
        assertEquals(0, vm.openQuestionCount())
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        val s = vm.sessions().single()
        assertEquals("Waiting on you: Want me to plant the beans now?", s.asks)
        assertEquals("herdr's own status stays: it decides how messages go out", Status.DONE, s.status)
        assertEquals(1, vm.openQuestionCount())
        assertEquals(1, vm.prose.open().size)
        assertEquals(AppViewModel.Health.NEEDS_YOU, vm.healthFor(server.id)?.health ?: AppViewModel.Health.NEEDS_YOU)
        val widget = WidgetState().seen("far", "Far", listOf(pane()), 5, asks = { vm.prose.of(server.id, it) != null }) { false }
        assertEquals(1, widget.waiting)
        // 2.3.0: it works again by itself, and has said something else since: he has not answered yet.
        list(listOf(pane(status = Status.WORKING)))
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
        assertEquals(Status.WORKING, vm.sessions().single().status)
        assertEquals(1, vm.openQuestionCount())
        list(listOf(pane()))
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", "The hose is mended.", 80, before = "[FROM:north] mend the hose")) }
        assertEquals(1, vm.openQuestionCount())
        // 2.3.24: another message at the computer leaves it, and the one that names it ends it.
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", "The hose is mended.", 80, before = "mend the hose")) }
        assertEquals(1, vm.openQuestionCount())
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", "The beans are in.", 80, before = TextQuestion.named(checkNotNull(TextQuestion.of(question)), "yes"))) }
        assertNull(vm.sessions().single().asks)
        assertEquals(0, vm.openQuestionCount())
    }

    /** 2.3.5: a panel over the chat hid the question, and the card said that the agent had gone on. */
    @Test fun aQuestionThatTheScreenHidesStillWaitsWhenTheLogSaysSo() {
        fun item(kind: String, key: String, text: String) = org.json.JSONObject().put("t", kind).put("k", key).put("text", text)
        fun log(vararg items: org.json.JSONObject) = org.json.JSONObject().put("ok", true).put("reset", true).put("items", org.json.JSONArray(items.toList())).toString()
        val hidden = screen("claude", "Usage today: 12%", 80)
        away(listOf(pane())) { vm, far, _ ->
            far.log = log(item("user", "u", "dig the beds"), item("text", "t1", question))
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
            repeat(3) {
                runBlocking { vm.prose.read(server.id, pane(), hidden) }
                assertFalse(vm.prose.open().single().moved)
            }
        }
        away(listOf(pane())) { vm, far, _ ->
            far.log = log(item("user", "u", "dig the beds"), item("text", "t1", question), item("user", "u2", "[FROM:north] mend the hose"), item("text", "t2", "The hose is mended."))
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)); vm.prose.read(server.id, pane(), hidden) }
            assertTrue("its log says that it went on", vm.prose.open().single().moved)
        }
        away(listOf(pane())) { vm, _, _ ->
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)); vm.prose.read(server.id, pane(), hidden) }
            assertTrue("no log to ask", vm.prose.open().single().moved)
        }
    }

    /** 2.3.6 row 63: the log read for a command happens on every connected server, not only the open one. */
    @Test fun aCommandToRunIsLookedForOnAServerThatIsNotOpen() {
        fun item(kind: String, key: String, text: String) = org.json.JSONObject().put("t", kind).put("k", key).put("text", text).put("ts", System.currentTimeMillis())
        val said = "The pump needs a restart. Run it yourself:\n\n! touch pump.txt"
        val log = org.json.JSONObject().put("ok", true).put("reset", true)
            .put("items", org.json.JSONArray(listOf(item("user", "u", "mend the pump"), item("text", "t1", said)))).toString()
        away(listOf(pane())) { vm, far, _ ->
            vm.herdr = far.client
            vm.panes = listOf(pane())
            far.log = log
            // The server is watched, not open: no current server, so its pane is not on screen.
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals(listOf("touch pump.txt"), vm.bangCards.cards.map { it.request.command })
        }
    }

    /**
     * 2.3.6 row 63: a private pane (the server's own `never_open` agent) is never read for a command,
     * on any server. The probe's answer arrives through its delegate field, as the other tests set state.
     */
    @Test fun aPrivatePaneIsNeverReadForACommand() {
        val said = "The pump needs a restart. Run it yourself:\n\n! touch pump.txt"
        val log = org.json.JSONObject().put("ok", true).put("reset", true).put("items", org.json.JSONArray(
            listOf(org.json.JSONObject().put("t", "user").put("k", "u").put("text", "mend the pump")
                .put("ts", System.currentTimeMillis()),
                org.json.JSONObject().put("t", "text").put("k", "t1").put("text", said).put("ts", System.currentTimeMillis())))).toString()
        away(listOf(pane(agent = "hermes"))) { vm, far, _ ->
            vm.herdr = far.client
            vm.panes = listOf(pane(agent = "hermes"))
            setProbe(vm, TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = listOf("hermes"))))
            far.log = log
            runBlocking { vm.prose.read(server.id, pane(agent = "hermes"), screen("hermes", said, 80)) }
            assertEquals("a private pane's log was read", 0, far.inputs)
            assertTrue(vm.bangCards.cards.isEmpty())
        }
    }

    /** Sets the temporary-pane probe of [vm] the way the other tests do, by its delegate field. */
    private fun setProbe(vm: AppViewModel, answer: TmpProbeResult) {
        val field = AppViewModel::class.java.getDeclaredField("tmpProbeServerId\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val id = field.get(vm) as MutableState<Any?>
        id.value = server.id
        val result = AppViewModel::class.java.getDeclaredField("tmpProbeResult\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val value = result.get(vm) as MutableState<Any?>
        value.value = answer
    }

    /** 2.3.5: "Run ! ..." was listed only once the chat had been open. The log is read for it once a turn, and only then. */
    @Test fun aCommandToRunIsListedWithoutItsChatHavingBeenOpen() {
        fun item(kind: String, key: String, text: String) = org.json.JSONObject().put("t", kind).put("k", key).put("text", text).put("ts", System.currentTimeMillis())
        fun set(vm: AppViewModel, far: Far, panes: List<Pane> = listOf(pane())) {
            vm.herdr = far.client
            vm.panes = panes
            (AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = server
        }
        val said = "The pump needs a restart. Run it yourself:\n\n! touch pump.txt"
        val log = org.json.JSONObject().put("ok", true).put("reset", true)
            .put("items", org.json.JSONArray(listOf(item("user", "u", "mend the pump"), item("text", "t1", said)))).toString()
        away(listOf(pane())) { vm, far, _ ->
            set(vm, far)
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertTrue("no log: asked again at the next look", vm.bangCards.cards.isEmpty())
            far.log = log
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals(listOf("touch pump.txt"), vm.bangCards.cards.map { it.request.command })
            far.inputs = 0
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals("once for each finished turn", 0, far.inputs)
        }
        away(listOf(pane())) { vm, far, _ ->
            set(vm, far); far.log = log
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", "The pump is mended.", 80)) }
            assertEquals("nothing on the screen looks like a command", 0, far.inputs)
        }
        // At work, with only its background shell running: its turn may not be over.
        away(listOf(pane())) { vm, far, _ ->
            val busy = pane(status = Status.WORKING).copy(backgroundBusy = true)
            set(vm, far, listOf(busy)); far.log = log
            runBlocking { vm.prose.read(server.id, busy, screen("claude", said, 80)) }
            assertEquals("only a finished turn", 0, vm.bangCards.cards.size)
            assertEquals(0, far.inputs)
        }
        // No client during a reconnect: the turn is not used up.
        away(listOf(pane())) { vm, far, _ ->
            set(vm, far); far.log = log
            vm.herdr = null
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            vm.herdr = far.client
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals(listOf("touch pump.txt"), vm.bangCards.cards.map { it.request.command })
        }
        // What changes while the read waits behind others: nothing is read, and the next look may.
        for ((why, change) in listOf<Pair<String, (AppViewModel, Far) -> Unit>>(
            "it works again" to { vm, _ -> vm.panes = listOf(pane(status = Status.WORKING)) },
            "another agent" to { vm, _ -> vm.panes = listOf(pane().copy(terminalId = "t9", sessionId = "other")) },
            "the pane is gone" to { vm, _ -> vm.panes = emptyList() },
            "another connection" to { vm, _ -> vm.herdr = Far(server).client },
        )) away(listOf(pane())) { vm, far, _ ->
            set(vm, far); far.log = log
            far.queued = { change(vm, far) }
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals(why, 0, far.inputs)
            assertTrue(why, vm.bangCards.cards.isEmpty())
            far.queued = {}
            set(vm, far)
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals("$why: read at the next look", 1, vm.bangCards.cards.size)
        }
    }

    /** The read for one finished turn waited behind others until the next turn had finished too: it is not read for that one. */
    @Test fun aLogReadThatWaitedForItsSlotBelongsToItsOwnTurn() {
        fun item(kind: String, key: String, text: String) = org.json.JSONObject().put("t", kind).put("k", key).put("text", text).put("ts", System.currentTimeMillis())
        val said = "The pump needs a restart. Run it yourself:\n\n! touch pump.txt"
        away(listOf(pane())) { vm, far, list ->
            vm.herdr = far.client
            vm.panes = listOf(pane())
            (AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = server
            far.log = org.json.JSONObject().put("ok", true).put("reset", true)
                .put("items", org.json.JSONArray(listOf(item("user", "u", "mend the pump"), item("text", "t1", said)))).toString()
            far.queued = { far.queued = {}; list(listOf(pane(status = Status.WORKING))); list(listOf(pane())) }
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals("not read for the turn before", 0, far.inputs)
            assertTrue(vm.bangCards.cards.isEmpty())
            runBlocking { vm.prose.read(server.id, pane(), screen("claude", said, 80)) }
            assertEquals("its own turn", 1, vm.bangCards.cards.size)
        }
    }

    @Test fun aNewerQuestionWaitsBehindTheOldOne() = away(listOf(pane())) { vm, _, list ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        list(listOf(pane(status = Status.WORKING)))
        list(listOf(pane()))
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", "The shed is painted. Should I hang the door now?", 80)) }
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
        assertEquals(listOf("Want me to plant the beans now?", "Should I hang the door now?"), vm.prose.open().map { it.question.question })
    }

    @Test fun aQuestionIsYoursOnceYouWroteInTheSession() {
        val message = asks.keys.first()
        val both = listOf(UserItem("u", "dig the beds"), TextItem("t0", "Dug."), UserItem("u2", "[FROM:north] is it done?"), TextItem("t", message))
        assertTrue(checkNotNull(TextQuestion.inLog(both)).waits)
        assertFalse(checkNotNull(TextQuestion.inLog(both.drop(1))).waits)
        val rows = "❯ dig the beds\n\n● Dug.\n\n" + screen("claude", message, 80, before = "[FROM:north] is it done?")
        assertTrue(checkNotNull(TextQuestion.onScreen(rows, "claude")).waits)
    }

    @Test fun anAnswerFromTheListGoesOnceAndTheCardGoesAtOnce() = away(listOf(pane())) { vm, _, _ ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        val w = vm.prose.open().single()
        val sent = mutableListOf<String>()
        val gate = kotlinx.coroutines.CompletableDeferred<String?>()
        vm.prose.deliver = { _, text, _ -> sent += text; gate.await() }
        vm.prose.answer(w, "Yes")
        vm.prose.answer(w, "Yes")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf("Yes"), sent)
        assertTrue(vm.prose.open().isEmpty())
        assertNull(vm.sessions().single().asks)
        gate.complete("it is working on a turn")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Not sent: it is working on a turn. Your answer: Yes", vm.prose.failed(vm.prose.open().single()))
        assertEquals(com.billmongan.herdrdroid.herdr.Arrival.NOT_SENT, answerHistory(app).single().arrival)
        vm.prose.deliver = { _, text, _ -> sent += text; null }
        vm.prose.answer(vm.prose.open().single(), "No")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf("Yes", "No"), sent)
        assertTrue(vm.prose.open().isEmpty())
        // The same screen read again is the message already answered.
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        assertTrue(vm.prose.open().isEmpty())
    }

    @Test fun anAnswerNeedsTheSameQuestionStillOnTheScreen() = away(listOf(pane())) { vm, _, _ ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        val w = vm.prose.open().single()
        assertTrue(vm.prose.stillAsks(w, screen("claude", question, 60)))
        assertFalse(vm.prose.stillAsks(w, screen("claude", "The beans are in.", 80)))
        assertFalse(vm.prose.stillAsks(w, screen("claude", "The shed is painted. Should I hang the door now?", 80)))
    }

    /** Two questions with the same long end are two questions. */
    @Test fun anAnswerDoesNotGoToAnotherQuestionWithTheSameEnd() = away(listOf(pane())) { vm, _, _ ->
        val end = "the backup of the garden plan from last week before I water the beds?"
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", "Should I delete $end", 80)) }
        val w = vm.prose.open().single()
        assertTrue(vm.prose.stillAsks(w, screen("claude", "Should I delete $end", 60)))
        assertFalse(vm.prose.stillAsks(w, screen("claude", "Should I keep $end", 80)))
        assertFalse("one more question than the card had", vm.prose.stillAsks(w, screen("claude", "Should I pick the beans?\n\nShould I delete $end", 80)))
    }

    @Test fun anAnswerThatMayHaveArrivedIsNotCalledUnsent() = away(listOf(pane())) { vm, _, _ ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        vm.prose.deliver = { _, _, _ -> ProseQuestions.UNSURE }
        vm.prose.answer(vm.prose.open().single(), "Yes")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Not sure it arrived. Check the chat before you send it again. Your answer: Yes", vm.prose.failed(vm.prose.open().single()))
        assertEquals(com.billmongan.herdrdroid.herdr.Arrival.UNCONFIRMED, answerHistory(app).single().arrival)
    }

    /** A shell still running under an agent at its prompt shows the pane as working; its question still waits. */
    @Test fun backgroundWorkDoesNotHideTheQuestion() = away(emptyList()) { vm, _, list ->
        val busy = pane(status = Status.WORKING).copy(backgroundBusy = true)
        list(listOf(busy))
        runBlocking { vm.prose.read(server.id, busy, screen("claude", question, 80)) }
        list(listOf(busy))
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
        assertEquals(1, vm.prose.open().size)
    }

    @Test fun aBackgroundNoticeUnderTheMessageDoesNotHideIt() {
        val rows = listOf("● The beds are dug. Want me to plant the beans now?", "", "● Background command \"count the trays\" completed (exit code 0)", "",
            "✻ Baked for 4s", "", "─".repeat(70), "❯ ", "─".repeat(70), "  ⏵⏵ auto mode on")
        assertNotNull(TextQuestion.onScreen(rows.joinToString("\n"), "claude"))
    }

    @Test fun itIsReadOnceForAFinishedTurnAndNotAgain() = away(emptyList()) { vm, far, list ->
        far.screen = screen("claude", question, 80)
        val idle = { ms: Long -> repeat(4) { Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms)); Thread.sleep(50) } }
        far.run.clear()
        repeat(3) { list(listOf(pane())); idle(10_000) }
        assertEquals(far.run.toString(), 1, far.run.count { "'pane' 'read'" in it })
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
        // One that still asks is looked at again, seldom.
        idle(ProseQuestions.AGAIN_MS)
        far.screen = screen("claude", "The beans are in.", 80, before = TextQuestion.named(checkNotNull(TextQuestion.of(question)), "yes"))
        list(listOf(pane())); idle(10_000)
        assertEquals(2, far.run.count { "'pane' 'read'" in it })
        assertNull(vm.sessions().single().asks)
    }

    /** 2.3.5: a connection that broke during that one look hid the question for good. */
    @Test fun aLookThatFailedIsDoneAgain() = away(emptyList()) { vm, far, list ->
        far.screen = screen("claude", question, 80)
        val idle = { repeat(4) { Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10_000)); Thread.sleep(50) } }
        far.broken = true
        list(listOf(pane())); idle()
        assertNull(vm.sessions().single().asks)
        // A computer that can't be read is asked ever more seldom, not with every list.
        repeat(60) { list(listOf(pane())); Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5)) }
        val tries = far.run.count { "'pane' 'read'" in it }
        assertTrue("$tries tries in five and a half minutes", tries in 3..8)
        far.broken = false
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ProseQuestions.AGAIN_MS))
        list(listOf(pane())); idle()
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
    }

    /** 2.3.5: the agent worked and finished again while its screen was on its way back: that screen is the turn before's. */
    @Test fun aLookFromTheTurnBeforeIsThrownAway() = away(emptyList()) { vm, far, list ->
        val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
        far.screen = screen("claude", "The hose is mended.", 80)
        far.onTheWay = { list(listOf(pane(status = Status.WORKING))); list(listOf(pane())); far.screen = screen("claude", question, 80) }
        // Much less time than until a finished turn is looked at again.
        repeat(12) { list(listOf(pane())); main.idleFor(java.time.Duration.ofSeconds(2)); Thread.sleep(50) }
        assertNull("the look was made", far.onTheWay)
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
    }

    /** The wait after failed looks is for one computer that can't be read now: a new connection or a new turn is looked at at once. */
    @Test fun aNewConnectionOrTurnIsLookedAtAtOnceAfterFailedLooks() {
        for (turn in listOf(false, true)) away(emptyList()) { vm, far, list ->
            far.screen = screen("claude", question, 80)
            val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
            far.broken = true
            repeat(60) { list(listOf(pane())); main.idleFor(java.time.Duration.ofSeconds(5)) }
            assertNull(vm.sessions().single().asks)
            far.broken = false
            if (turn) list(listOf(pane(status = Status.WORKING))) else far.connection = Any()
            // Lists keep coming, for much less time than the wait after so many failures.
            repeat(6) { list(listOf(pane())); main.idleFor(java.time.Duration.ofSeconds(2)); Thread.sleep(50) }
            assertEquals("a new turn: $turn", "Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
        }
    }

    @Test fun theListChecksAgainOnlyOnceAndOnlyBeforeWriting() = runBlocking {
        val p = pane(status = Status.WORKING).copy(sessionId = "first")
        val ask = checkNotNull(TextQuestion.of(question))
        val w = ProseWait(server.id, server.label, p, ask, ProseQuestions.markOf(ask, "one"), 0)
        val same = screen("claude", question, 80)
        val different = screen("claude", "Should I water the peas?", 80)
        val items = listOf(TextItem("one", question, ends = true), TextItem("later", "Checking the weather."))
        var reads = 0
        val check = TypedProseCheck(w, "After lunch", { true }, { reads++; same }, { items })
        assertEquals("2.3.24: another question waits there, so it goes by name", TextQuestion.named(ask, "After lunch"), check.over(p, different).first)
        assertEquals("at work, so it goes by name", TextQuestion.named(ask, "After lunch"), check.over(p, same).first)
        assertEquals(0, reads)
        val gone = TypedProseCheck(w, "After lunch", { true }, { same }, { items + UserItem("u", "Done") })
        // 2.3.24: the log no longer has it open, so the card is only late; the answer still goes by name.
        assertEquals(TextQuestion.named(ask, "After lunch"), gone.over(p, same).first)
        assertNull("another session", gone.over(p.copy(sessionId = "next"), same).first)
    }

    @Test fun aConfirmedReplySurvivesRestartOnlyForThatMessageAndSession() {
        val original = pane().copy(sessionId = "first")
        val ask = checkNotNull(TextQuestion.of(question))
        away(listOf(original)) { vm, _, _ -> vm.prose.received(server.id, original, ask, "one") }
        away(listOf(original)) { vm, _, _ ->
            vm.prose.note(server.id, original, ask, "one")
            assertTrue(vm.prose.open().isEmpty())
            vm.prose.note(server.id, original, ask, "two")
            assertEquals(1, vm.prose.open().size)
        }
        val other = original.copy(sessionId = "second")
        away(listOf(other)) { vm, _, _ ->
            vm.prose.note(server.id, other, ask, "one")
            assertEquals(1, vm.prose.open().size)
        }
    }

    @Test fun aNewQuestionKeepsTheWordsWithoutSendingThem() {
        val p = pane().copy(sessionId = "first")
        away(listOf(p)) { vm, _, _ ->
            val next = checkNotNull(TextQuestion.of("Should I water the peas?"))
            vm.prose.note(server.id, p, checkNotNull(TextQuestion.of(question)), "one")
            vm.prose.deliver = { _, _, _ ->
                vm.prose.note(server.id, p, next, "two")
                ProseQuestions.CHANGED
            }
            vm.prose.answer(vm.prose.open().single(), "After lunch")
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            // 2.3.24: the old card stays and keeps the words; the new question waits behind it.
            val cards = vm.prose.open()
            assertEquals(2, cards.size)
            assertEquals("Want me to plant the beans now?", cards[0].question.question)
            assertEquals("After lunch", cards[0].draft)
            assertEquals(next, cards[1].question)
        }
    }

    @Test fun dismissingClearsThatMessageOnlyAndAlsoAfterARestart() {
        fun ask(vm: AppViewModel, text: String) = runBlocking { vm.prose.read(server.id, pane(), screen("claude", text, 80)) }
        away(listOf(pane())) { vm, _, _ ->
            ask(vm, question)
            vm.prose.dismiss(vm.prose.open().single())
            assertTrue(vm.prose.open().isEmpty())
            assertNull(vm.sessions().single().asks)
        }
        assertFalse("no words are kept", AppPrefs(app).dismissedQuestions.any { "beans" in it })
        away(listOf(pane())) { vm, _, _ ->
            ask(vm, question)
            assertTrue("after a restart", vm.prose.open().isEmpty())
            assertTrue(vm.prose.dismissed(server.id, pane().id, checkNotNull(TextQuestion.of(question)), "t9"))
            ask(vm, "The peas are in. Should I water them now?")
            assertEquals(1, vm.prose.open().size)
        }
    }

    @Test fun anotherAgentInThePaneTakesNothingOver() = away(listOf(pane())) { vm, _, list ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        list(listOf(pane(terminal = "t9")))
        assertNull(vm.sessions().single().asks)
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        list(emptyList())
        assertTrue(vm.prose.open().isEmpty())
    }

    /** Only text ever goes to such a pane: nothing that guards or sends keys takes it for a menu. */
    @Test fun itIsNoMenuAndNeverRed() = away(listOf(pane())) { vm, _, _ ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        assertTrue(vm.visibleQuestions().isEmpty())
        val s = vm.sessions().single()
        assertEquals(PaneAttention.QUESTION, paneAttention(s.status, command = s.asks != null))
        assertEquals(Palette.OrangeInk, look(s.status, command = s.asks != null).ink)
    }

    @Test fun theWaitingNoticeCountsAndNamesIt() {
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val agg = com.billmongan.herdrdroid.questions.QuestionsAggregator { 0L }
        fun body(locked: Boolean) = checkNotNull(Notify.waitingSummary(app, agg, locked = locked, asked = listOf("Claude · Far: Want me to plant the beans now?")))
        assertEquals("1 waiting", body(false).extras.getCharSequence("android.title").toString())
        assertTrue("plant the beans" in body(false).extras.getCharSequence("android.bigText").toString())
        assertFalse("plant the beans" in body(true).extras.toString())
    }

    /** A dialog the app shows a card for is never also a question in prose, on any recorded screen. */
    @Test fun noRecordedDialogIsTakenForProse() = runBlocking {
        val both = mutableListOf<String>()
        val waits = mutableListOf<String>()
        var screens = 0
        for (c in QuestionCaptures.all()) {
            screens++
            val text = c.screen.readText()
            val q = ProseQuestions.questionOf(null, text, pane(c.agent)).first ?: continue
            waits += "${c.id}: ${q.waits} ${q.words}"
            // "neg-" are recorded screens without a dialog; one of them ends with a real question in a message.
            if ("neg-" !in c.id && QuestionCaptures.card(c) != null) both += waits.last()
        }
        println("2.2.33 prose on recorded screens: $screens screens, ${waits.size} questions\n" + waits.joinToString("\n") { "PROSE $it" })
        assertTrue("${both.size} of $screens\n" + both.joinToString("\n"), both.isEmpty())
    }

    // ---- 2.3.0: from the log ----

    private val ask = TextItem("t1", question)
    private val tool = ToolItem("k1", "c1", "Bash", "count the trays", "bash", null, null, null, "3", ToolState.OK)

    @Test fun nothingButYourOwnMessageOrANewerQuestionEndsItInTheLog() {
        fun open(vararg after: Item, first: Item = ask, over: Boolean = true) = TextQuestion.openInLog(listOf(UserItem("u", "dig the beds"), first, *after), over)
        val last = checkNotNull(open())
        assertFalse(last.moved)
        assertEquals("t1", last.item)
        val notices = listOf("[FROM:north] the hose is mended", "[TO:south] done", "[SYSTEM NOTIFICATION - NOT USER INPUT] a task ended", "<task-notification>x</task-notification>",
            "<agent-message from=\"a1\">done</agent-message>", "<system-reminder>x</system-reminder>", "This session is being continued from a previous conversation that ran out of context.", "! make",
            com.billmongan.herdrdroid.herdr.ApprovalNotice.QUESTIONS, "Recommend only. Never answer a request or ask for or use a code. x",
            com.billmongan.herdrdroid.questions.ADVICE_FROM + "Recommend only.")
        for (n in notices) {
            val q = open(UserItem("u2", n), tool, TextItem("t2", "The hose is mended."))
            assertEquals(n, "Want me to plant the beans now?", q?.question?.question)
            assertTrue(n, q!!.moved)
        }
        // Claude's own notices are not in the chat's log at all: the record says that the turn ended.
        val ended = TextItem("t1", question, ends = true)
        assertEquals("t1", open(tool, TextItem("t2", "Counted."), first = ended)?.item)
        assertEquals("t1", open(TextItem("t2", "The build still runs.", ends = true), first = ended)?.item)
        assertNull("a question in the middle of its work is to itself", open(tool, TextItem("t2", "Counted.")))
        assertNull(open(UserItem("u2", "yes")))
        assertNull(open(UserItem("u2", "yes"), tool, TextItem("t2", "Planted.")))
        assertNull("it may go on with a tool", open(over = false))
        assertEquals("t3", open(UserItem("u2", "[FROM:north] hi"), TextItem("t3", "The shed is painted. Should I hang the door now?"))?.item)
        assertEquals("good manners take no question's place", "t1", open(UserItem("u2", "[FROM:north] hi"), TextItem("t3", "Mended. Anything else?"))?.item)
        assertNull("only agents have written", TextQuestion.openInLog(listOf(UserItem("u", "[FROM:north] dig"), ask), true))
        assertNotNull("nothing says who began", TextQuestion.openInLog(listOf(ask), true))
        assertNull("an earlier session's", TextQuestion.openInLog(listOf(ask, NoteItem("new:x", "New session"), TextItem("t2", "Hello.")), true))
    }

    @Test fun theEndOfATurnIsReadAndKept() {
        val raw = org.json.JSONObject().put("t", "text").put("k", "t1").put("text", question).put("ends", true)
        val item = checkNotNull(Transcript.toItem(raw))
        assertEquals(TextItem("t1", question, ends = true), item)
        assertEquals(item, Transcript.toItem(checkNotNull(ChatCodec.toJson(item))))
        assertFalse(checkNotNull(ChatCodec.toJson(ask)).has("ends"))
    }

    @Test fun aLogReadWhileItWorksAgainShowsWhatItAsked() = away(listOf(pane(status = Status.WORKING))) { vm, _, _ ->
        val busy = pane(status = Status.WORKING)
        val log = listOf(UserItem("u", "dig the beds"), ask, UserItem("u2", "[FROM:north] mend the hose"), tool)
        val asked = System.currentTimeMillis() - 12 * 60_000
        runBlocking { vm.prose.logged(server.id, busy, log, mapOf("t1" to asked - 5_000), 5_000) }
        val w = vm.prose.open().single()
        assertEquals("Asked 12m ago; working again", w.movedOn(asked + 12 * 60_000))
        assertEquals("Waiting on you: Want me to plant the beans now?", vm.sessions().single().asks)
        assertEquals(1, vm.openQuestionCount())
        runBlocking { vm.prose.logged(server.id, busy, log + UserItem("u3", "yes"), emptyMap(), 0) }
        assertEquals("2.3.24: another message leaves the card", 1, vm.prose.open().size)
        runBlocking {
            vm.prose.logged(server.id, busy, log + UserItem("u3", TextQuestion.named(w.question, "yes")), emptyMap(), 0)
        }
        assertTrue("only the answer that names it ends it", vm.prose.open().isEmpty())
    }

    /** 2.3.5: each read measures the clocks anew, a few ms off, and two cards asked at one time changed places in the list. */
    @Test fun aQuestionKeepsItsTimeWhenTheClocksAreMeasuredAgain() = away(listOf(pane())) { vm, _, _ ->
        val log = listOf(UserItem("u", "dig the beds"), ask)
        val asked = System.currentTimeMillis() - 12 * 60_000
        fun since(offset: Long) = runBlocking { vm.prose.logged(server.id, pane(), log, mapOf("t1" to asked), offset) }.let { vm.prose.open().single().since }
        assertEquals(asked + 40, since(40))
        assertEquals(asked + 40, since(-25))
        assertEquals("a clock that was set right counts", asked - 60_000, since(-60_000))
    }

    /** The log can lag behind the answer, and a queued answer reaches it only when the agent takes it. */
    @Test fun anAnsweredQuestionDoesNotComeBackFromAnOldLog() = away(listOf(pane().copy(sessionId = "s1"))) { vm, _, list ->
        val there = pane().copy(sessionId = "s1")
        val log = listOf(UserItem("u", "dig the beds"), TextItem("c10.0", question))
        runBlocking { vm.prose.logged(server.id, there, log, emptyMap(), 0) }
        vm.prose.said(server.id, there.id, "[FROM:north] hi", System.currentTimeMillis())
        assertEquals(1, vm.prose.open().size)
        // 2.3.24: a message that is not the card's own answer leaves it active.
        vm.prose.said(server.id, there.id, "yes", System.currentTimeMillis())
        assertEquals(1, vm.prose.open().size)
        list(listOf(there.copy(status = Status.WORKING)))
        runBlocking { vm.prose.logged(server.id, there.copy(status = Status.WORKING), log + UserItem("u2", "[FROM:north] hi"), emptyMap(), 0) }
        assertEquals(1, vm.prose.open().size)
        // The same words in a later message are a new question.
        runBlocking { vm.prose.logged(server.id, there, log + UserItem("u2", "wait") + TextItem("c50.0", question), emptyMap(), 0) }
        assertEquals(1, vm.prose.open().size)
        // A message that names the question is its answer: the card goes and an old log does not bring it back.
        val named = TextQuestion.named(checkNotNull(TextQuestion.of(question)), "yes")
        vm.prose.said(server.id, there.id, named, System.currentTimeMillis())
        assertTrue(vm.prose.open().isEmpty())
        runBlocking { vm.prose.logged(server.id, there, log, emptyMap(), 0) }
        assertTrue("the old log does not bring it back", vm.prose.open().isEmpty())
    }

    @Test fun anotherSessionInThePaneEndsIt() = away(listOf(pane().copy(sessionId = "s1"))) { vm, _, list ->
        runBlocking { vm.prose.read(server.id, pane().copy(sessionId = "s1"), screen("claude", question, 80)) }
        assertEquals(1, vm.prose.open().size)
        list(listOf(pane().copy(sessionId = "s2")))
        assertTrue(vm.prose.open().isEmpty())
    }

    @Test fun aLateAnswerSaysWhatItAnswers() = away(listOf(pane())) { vm, _, _ ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        val w = vm.prose.open().single()
        fun out(screen: String, p: Pane = pane(), log: List<Item>? = null) = runBlocking { vm.prose.outgoing(w, p, screen, "Yes") { log } }
        val named = "Answer to your question \"Want me to plant the beans now?\": Yes"
        assertEquals("still its last words", "Yes", out(screen("claude", question, 80)).first)
        assertEquals(named, out(screen("claude", "The hose is mended.", 80, before = "[FROM:north] mend the hose")).first)
        assertEquals(named, out(screen("claude", question, 80), pane(status = Status.WORKING)).first)
        val user = UserItem("u", "dig the beds")
        assertEquals(named, out(screen("claude", "Mended.", 80), log = listOf(user, ask, UserItem("u2", "[FROM:north] mend"), TextItem("t2", "Mended."))).first)
        val changed = null to ProseQuestions.CHANGED
        assertEquals("another question waits", named, out(screen("claude", "The shed is painted. Should I hang the door now?", 80)).first)
        assertEquals("a plain message leaves it late, so the answer names it", named, out(screen("claude", "The beans are in.", 80, before = "yes")).first)
        assertEquals("a plain message in the log leaves it late", named, out(screen("claude", "The beans are in.", 80), log = listOf(user, ask, UserItem("u2", "yes"), TextItem("t2", "Planted."))).first)
        assertEquals("a dialog is open", null to ProseQuestions.DIALOG, out(screen("claude", question, 80), pane(status = Status.NEEDS_YOU)))
    }

    /** 2.3.5: what Answer all may type, whatever the log says. The log here is one turn behind, so it still has the question open. */
    @Test fun answerAllTypesNothingUnlessTheScreenEndsWithThatQuestion() = away(listOf(pane())) { vm, _, _ ->
        runBlocking { vm.prose.read(server.id, pane(), screen("claude", question, 80)) }
        val w = vm.prose.open().single().copy(mustShow = true)
        val behind = listOf(UserItem("u", "dig the beds"), ask)
        fun out(screen: String, p: Pane = pane()) = runBlocking { vm.prose.outgoing(w, p, screen, "Yes") { behind } }
        assertEquals("Yes", out(screen("claude", question, 80)).first)
        assertNull("an empty box and nothing else", out(screen("claude", "", 80)).first)
        assertNull("a panel", out(screen("claude", "Usage today: 12%", 80)).first)
        assertNull("another question", out(screen("claude", "The shed is painted. Should I hang the door now?", 80)).first)
        assertNull("answered at the computer", out(screen("claude", "The beans are in.", 80, before = "yes")).first)
        assertNull("at work again", out(screen("claude", question, 80), pane(status = Status.WORKING)).first)
        assertNull("a dialog", out(screen("claude", question, 80), pane(status = Status.NEEDS_YOU)).first)
        assertNull("nothing read", out("").first)
    }

    @Test fun theNamedAnswerIsShortAndPlain() {
        val q = checkNotNull(TextQuestion.of("Should I choose \"Allow once\" on the **pump's** prompt, " + "and then water every bed along the fence ".repeat(6) + "today?"))
        val out = TextQuestion.named(q, "Yes")
        assertTrue(out, out.startsWith("Answer to your question \"Should I choose 'Allow once' on the pump's prompt, ") && out.endsWith("…\": Yes") && out.length < 180)
        val two = checkNotNull(TextQuestion.of("How long should it run each day? Should it stop at night?"))
        assertEquals("Answers to your earlier questions (first: \"How long should it run each day?\"):\n2. Should it stop at night? Yes", TextQuestion.named(two, TextQuestion.reply(two.questions, listOf("", "Yes"))))
    }

    /** Your own message may quote the question. */
    @Test fun aNamedAnswerOnTheScreenIsYourAnswer() {
        val q = checkNotNull(TextQuestion.of(question))
        val answer = TextQuestion.named(q, "Yes")
        for (w in listOf(40, 100)) {
            val rows = drawn(question, w).mapIndexed { i, r -> (if (i == 0) "● " else "  ") + r } + "" + drawn(answer, w).mapIndexed { i, r -> (if (i == 0) "❯ " else "  ") + r }
            assertTrue("$w", TextQuestion.answeredOnScreen(rows.joinToString("\n") + "\n\n" + screen("claude", "Planted.", w), "claude", q))
            assertFalse("the app's own notice", TextQuestion.answeredOnScreen("● $question\n\n❯ HerdrDroid notice, for information only. No reply is needed", "claude", q))
            assertFalse("$w", TextQuestion.answeredOnScreen("❯ dig the beds\n\n" + screen("claude", question, w), "claude", q))
        }
    }

    // ---- 2.3.24: the same question asked again is the same question ----

    /** the user's log: one question four times, alone and under a lead-in, with an advice notice and a "!" line between. */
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

    /** The card asked at [card] stays one card through every later message, and its typed or tapped answer goes once. */
    private fun theCardAskedAgain(card: Int, later: Int, tap: Boolean) = away(listOf(pane())) { vm, far, _ ->
        far.screen = screen("claude", calibreMessages[later].second, 80)
        runBlocking { vm.prose.logged(server.id, pane(), calibreLog(card), emptyMap(), 0) }
        assertEquals(1, vm.prose.open().size)
        runBlocking { vm.prose.logged(server.id, pane(), calibreLog(later), emptyMap(), 0) }
        assertEquals("one card through message ${later + 1}", 1, vm.prose.open().size)
        val w = vm.prose.open().single()
        val sent = mutableListOf<String>()
        vm.prose.deliver = { _, text, _ -> sent += text; null }
        if (tap) vm.prose.answer(w, w.question.choices[0].send, w.question.choices[0]) else vm.prose.answer(w, "Yes")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("card from message ${card + 1}, log through ${later + 1}", listOf("Yes"), sent)
        assertTrue(vm.prose.open().isEmpty())
    }

    @Test fun theSameQuestionAskedAgainTakesTheTypedAnswerFromWaitingOnYou() {
        for (card in 0..3) for (later in card + 1..3) theCardAskedAgain(card, later, tap = false)
    }

    @Test fun theSameQuestionAskedAgainTakesATapFromWaitingOnYou() {
        for (card in 0..3) for (later in card + 1..3) theCardAskedAgain(card, later, tap = true)
    }

    /** Really another question keeps its words on the card that was asked, and the new one waits behind it. */
    @Test fun anotherQuestionInTheLogKeepsTheWordsOnItsOwnCard() = away(listOf(pane())) { vm, far, _ ->
        val deleteA = "Delete the old backup?"
        val deleteB = "Delete the new backup?"
        far.screen = screen("claude", deleteA, 80)
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", deleteA)), emptyMap(), 0) }
        val w = vm.prose.open().single()
        val sent = mutableListOf<String>()
        vm.prose.deliver = { _, _, _ -> sent += "went"; ProseQuestions.CHANGED }
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", deleteA), TextItem("m2", deleteB)), emptyMap(), 0) }
        vm.prose.answer(w, "Yes")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("the send itself decides", listOf("went"), sent)
        assertEquals(listOf("Yes"), vm.prose.open().map { it.draft }.filter { it.isNotEmpty() })
    }

    /** The same words over another list of choices are another question: nothing goes and the words stay. */
    @Test fun theSameWordsOverAnotherListOfChoicesKeepTheWordsOnTheirCard() = away(listOf(pane())) { vm, far, _ ->
        val first = "Which one should I do first?\n\n  1. Docs\n  2. Tests"
        val other = "Which one should I do first?\n\n  1. Docs\n  2. Delete"
        far.screen = screen("claude", first, 80)
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", first)), emptyMap(), 0) }
        val w = vm.prose.open().single()
        val sent = mutableListOf<String>()
        vm.prose.deliver = { _, _, _ -> sent += "went"; ProseQuestions.CHANGED }
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", first), TextItem("m2", other)), emptyMap(), 0) }
        vm.prose.answer(w, "1. Docs")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("the send itself decides", listOf("went"), sent)
        assertEquals(listOf("1. Docs"), vm.prose.open().map { it.draft }.filter { it.isNotEmpty() })
    }

    /** Two questions wait on one pane: both cards stay, and an answer to the older one always says which it answers. */
    @Test fun anAnswerToTheOlderCardNamesItWhileANewerWaits() = away(listOf(pane())) { vm, _, _ ->
        val a = "Should I water the peas?"
        val b = "Should I plant the beans?"
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", a)), emptyMap(), 0) }
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", a), TextItem("m2", b)), emptyMap(), 0) }
        assertEquals("the older card stays in front", listOf(a, b), vm.prose.open().map { it.question.question })
        val old = vm.prose.open().first()
        val named = "Answer to your question \"$a\": Yes" to ""
        val both = listOf(TextItem("m1", a), TextItem("m2", b))
        for (pick in listOf(null, old.question.choices.first { it.label == "Yes" })) {
            fun out(screen: String, log: List<Item>) = runBlocking {
                if (pick == null) TypedProseCheck(old, "Yes", { true }, { screen }, { log }).over(pane(), screen)
                else vm.prose.outgoing(old.copy(pick = pick), pane(), screen, "Yes") { log }
            }
            assertEquals("the newer one ends the screen", named, out(screen("claude", b, 80), both))
            assertEquals("the screen was read before the newer one came", named, out(screen("claude", a, 80), both))
            assertEquals("the newer one is only in the log", named, out(screen("claude", "Checking the weather.", 80), both + TextItem("m3", "Checking the weather.")))
        }
    }

    /** A tap that could do harm is too late once another question waits; your own words still go, by name. */
    @Test fun aRiskyTapOnTheOlderCardIsTooLate() = away(listOf(pane())) { vm, _, _ ->
        val a = "Should I delete the old backup?"
        val b = "Should I plant the beans?"
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", a)), emptyMap(), 0) }
        val old = vm.prose.open().single()
        fun out(pick: TextQuestion.Choice?) = runBlocking { vm.prose.outgoing(old.copy(pick = pick), pane(), screen("claude", b, 80), "Yes") { listOf(TextItem("m1", a), TextItem("m2", b)) } }
        assertEquals(null to ProseQuestions.TOO_LATE, out(old.question.choices.first { it.label == "Yes" }))
        assertEquals("Answer to your question \"$a\": Yes" to "", out(null))
    }

    /** What the screen's other question and this one would both take as theirs goes to neither. */
    @Test fun theSameWordsAboutSomethingElseTakeNoAnswer() = away(listOf(pane())) { vm, _, _ ->
        val first = "Which one should I do first?\n\n  1. Docs\n  2. Tests"
        val other = "Which one should I do first?\n\n  1. Delete\n  2. Publish"
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", first)), emptyMap(), 0) }
        val w = vm.prose.open().single()
        for (text in listOf("the docs", "1. Docs")) assertEquals(null to ProseQuestions.CHANGED, runBlocking {
            TypedProseCheck(w, text, { true }, { screen("claude", other, 80) }, { listOf(TextItem("m1", first), TextItem("m2", other)) }).over(pane(), screen("claude", other, 80)) })
    }

    /** A send that arrived and was not confirmed is not sent again; any other message of yours leaves the card. */
    @Test fun onlyTheSameWordsRightUnderTheQuestionAreTheAnswerAlreadySent() {
        val q = checkNotNull(TextQuestion.of(question))
        fun on(said: String, between: String = "") = TextQuestion.ownAnswerOnScreen("● $question\n\n$between❯ $said\n\n" + screen("claude", "Noted.", 80), "claude", q, listOf("Yes"))
        assertTrue(on("Yes"))
        assertFalse("another message", on("How is 2.3.24 coming?"))
        assertFalse("an answer to what came after it", on("Yes", "● Should I pick the peas?\n\n"))
        assertFalse("the question is off the screen", TextQuestion.ownAnswerOnScreen("❯ Yes\n\n" + screen("claude", "Noted.", 80), "claude", q, listOf("Yes")))
    }

    /** A mark of 2.3.23 had another form; its message stays dismissed, and a pane keeps a bounded number of marks. */
    @Test fun dismissedMarksOfTheVersionBeforeStillCountAndStayFew() = away(listOf(pane())) { vm, _, _ ->
        val ask = checkNotNull(TextQuestion.of(question))
        AppPrefs(app).dismissedQuestions = setOf("${server.id}|${pane().id}|12.345/old", "other|w9:p9|1.1/x")
        val again = ProseQuestions(vm)
        assertTrue(again.dismissed(server.id, pane().id, ask, "old"))
        assertFalse(again.dismissed(server.id, pane().id, ask, "new"))
        repeat(70) { again.dismiss(server.id, pane().id, checkNotNull(TextQuestion.of("Should I plant row $it?")), "r$it") }
        val kept = AppPrefs(app).dismissedQuestions
        assertEquals(50, kept.count { it.startsWith("${server.id}|${pane().id}|") })
        assertTrue("another pane's mark stays", "other|w9:p9|1.1/x" in kept)
        assertTrue("the newest one stays", again.dismissed(server.id, pane().id, checkNotNull(TextQuestion.of("Should I plant row 69?")), "r69"))
    }

    /** A screen that begins in the middle of the list or of the question, and the log that has it all, are one card with its draft. */
    @Test fun theScreensPartAndTheLogsWholeQuestionAreOneCard() = away(listOf(pane())) { vm, _, _ ->
        val whole = checkNotNull(TextQuestion.of("1. Review\n2. Publish\n3. Wait\n\nWhich one first?"))
        val part = checkNotNull(TextQuestion.of("2. Publish\n3. Wait\n\nWhich one first?"))
        assertFalse(part.wholeList)
        vm.prose.note(server.id, pane(), part, null)
        vm.prose.note(server.id, pane(), whole, "m1")
        assertEquals(listOf("Review", "Publish", "Wait"), vm.prose.open().single().question.choices.map { it.label })
        vm.prose.note(server.id, pane(), part, null)
        assertEquals(listOf("Review", "Publish", "Wait"), vm.prose.open().single().question.choices.map { it.label })
        vm.prose.answered(server.id, pane().id, part, null, "3. Wait")
        assertTrue("answering either reading ends the one card", vm.prose.open().isEmpty())
    }

    /** 2.3.24 review F5: a screen that starts after a list above the question reads it with no list; the log has the
     *  list. One question, one card. */
    @Test fun aScreenAfterTheListAboveAndTheLogsWholeQuestionAreOneCard() = away(listOf(pane())) { vm, _, _ ->
        val whole = "1. Review\n2. Publish\n\nWhich one first?"
        // The screen starts after the list: its first row is the question with no message mark, so the reading is
        // clipped and has no choices.
        val full = screen("claude", whole, 80).lines()
        val q = full.indexOfFirst { it.contains("Which one first?") }
        val cut = (listOf(full[q]) + full.drop(q + 1)).joinToString("\n")
        val part = checkNotNull(TextQuestion.onScreen(cut, "claude"))
        assertEquals("Which one first?", part.question)
        assertTrue("the list is off the screen, so the reading has no choices", part.choices.isEmpty())
        assertTrue("the top of the message is off the screen", part.clipped)
        vm.prose.note(server.id, pane(), part, null)
        assertEquals(1, vm.prose.open().size)
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", whole)), emptyMap(), 0) }
        assertEquals("one card for the two readings", 1, vm.prose.open().size)
        assertEquals(listOf("Review", "Publish"), vm.prose.open().single().question.choices.map { it.label })
    }

    /** The same words over a different list are another question: the two cards stay. */
    @Test fun theSameWordsOverADifferentListStayTwoCards() = away(listOf(pane())) { vm, _, _ ->
        val first = "Which one first?\n\n1. Review\n2. Publish"
        val second = "Which one first?\n\n1. Delete\n2. Publish"
        val part = checkNotNull(TextQuestion.onScreen(screen("claude", first, 80), "claude"))
        assertEquals(listOf("Review", "Publish"), part.choices.map { it.label })
        vm.prose.note(server.id, pane(), part, null)
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", second)), emptyMap(), 0) }
        assertEquals(2, vm.prose.open().size)
    }

    /** A question that truly has no list stays its own card beside a reading that has one. */
    @Test fun aQuestionWithNoListStaysItsOwnCard() = away(listOf(pane())) { vm, _, _ ->
        val listless = "Which one first?"
        val listed = "Which one first?\n\n1. Review\n2. Publish"
        val part = checkNotNull(TextQuestion.onScreen(screen("claude", listless, 80), "claude"))
        assertTrue(part.choices.isEmpty())
        assertFalse("the whole message is on the screen", part.clipped)
        vm.prose.note(server.id, pane(), part, null)
        runBlocking { vm.prose.logged(server.id, pane(), listOf(TextItem("m1", listed)), emptyMap(), 0) }
        assertEquals(2, vm.prose.open().size)
    }
}
