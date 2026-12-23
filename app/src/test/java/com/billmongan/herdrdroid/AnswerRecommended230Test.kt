package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.readyToSend
import com.billmongan.herdrdroid.questions.recommendations
import com.billmongan.herdrdroid.questions.seenWhole
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** One server's herdr: one pane "p1" whose screen is [frame]. */
private class RecSide(val id: String, val agent: String, var frame: String, var terminal: String) : Herdr.Commands {
    val server = Server(id = id, name = id, host = "127.0.0.1", port = 1, user = "fix$id", herdrPath = "/fixture/herdr")
    val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
    override var connection: Any? = Any()
    val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
    val sent = mutableListOf<String>()
    var cardChecks = 0
    var status = Status.NEEDS_YOU
    var onKeys: ((String) -> Unit)? = null

    fun pane() = Pane("p1", "tab", "w1", agent, status, "", "/fixture", tabLabel = agent, scrollOffset = 0, terminalId = terminal)

    private val paneJson get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"${if (status == Status.NEEDS_YOU) "blocked" else "idle"}","cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":0}}"""
    private fun ok(out: String) = ExecResult(0, out, "")

    override suspend fun bulk(command: String): ExecResult =
        if ("@@herdrdroid@@p1" in command) ok("@@herdrdroid@@p1\n$frame")
        else ok("""{"result":{"panes":[$paneJson]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin())

    override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
        if (expectedConnection != null) assertTrue("the send used this server's own connection", connection === expectedConnection)
        Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64}|-)'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
            cardChecks++
            val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(paneJson))
            if (occupantNow != m.groupValues[1] || (m.groupValues[2] != "-" && !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], agent))) {
                return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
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
            command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$paneJson}}""")
            command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(frame)
            command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
            command.contains("'pane' 'send-keys' 'p1' ") -> { val k = command.substringAfter("'p1' ").replace("'", ""); sent += k; onKeys?.invoke(k); ok("") }
            command.contains("'pane' 'send-text' 'p1' ") -> { sent += "text:" + command.substringAfter("'p1' ").removeSurrounding("'"); ok("") }
            else -> ok("")
        }
    }
}

/** The open server [a] and a watched server [b], one view model. */
private class RecRig(val agent: String, frame: String, secondFrame: String = frame) {
    val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    val a = RecSide("fixture-a", agent, frame, "t1")
    val b = RecSide("fixture-b", agent, secondFrame, "t2")

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    lateinit var fleet: Fleet

    init {
        field("herdr").set(vm, a.client)
        state("current", a.server)
        state("servers", listOf(a.server, b.server))
        state("panes", listOf(a.pane()))
        fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, { })
        seed(error = null)
        field("fleet").set(vm, fleet)
        field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
        field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
        vm.screen = Screen.Questions
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The watcher's last look at [b]: its panes, or why it could not be reached. */
    fun seed(error: String?) =
        fleet.seedForTest(b.server, b.ssh, b.client, FleetState(b.server, if (error == null) listOf(b.pane()) else emptyList(), error, System.currentTimeMillis()))

    fun read(): List<QuestionEntry> {
        runBlocking { vm.questionsFeed.refreshNow() }
        return vm.questionsFeed.entries
    }

    fun entry(side: RecSide) = vm.questionsFeed.entries.firstOrNull { it.source.serverId == side.id }

    fun settle(side: RecSide) {
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            if (!vm.answerInFlight(side.id, "p1") && vm.approveAllPending == null) return
            if (vm.approveAllPending != null) vm.confirmApproveAll()
            Thread.sleep(1)
        } while (System.nanoTime() < deadline)
        fail("Answer handler did not finish on ${side.id}")
    }

    fun close() {
        vm.questionsFeed.hide()
        vm.viewModelScope.cancel()
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun settleBoth() { settle(a); settle(b) }
}

/** 2.3.0: "Answer N as recommended" on Waiting on you. Two agents on two servers ask the same question. */
@RunWith(AndroidJUnit4::class)
class AnswerRecommended230Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val menu = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single-longq/longq-60.visible.txt")).readText()

    private fun rig(second: String = menu, test: RecRig.() -> Unit) {
        val r = RecRig("claude", menu, second)
        // The agent goes on once it has its answer.
        for (side in listOf(r.a, r.b)) side.onKeys = { if ("enter" in it) side.frame = "Done." }
        try { r.read(); r.test() } finally { r.close() }
    }

    /** As the bar does once a whole question was on the screen. */
    private fun RecRig.answer(drawn: List<com.billmongan.herdrdroid.questions.Recommended>) { drawn.forEach { vm.seenWhole(it) }; vm.answerRecommended(drawn) }

    @Test fun aQuestionThatWasNotWhollyOnTheScreenIsNotSent() = rig {
        val drawn = vm.recommendations().picks
        assertTrue("what the choice does is part of it", drawn.all { !it.effect.isNullOrBlank() })
        vm.answerRecommended(drawn)
        settleBoth()
        assertEquals(emptyList<String>(), a.sent + b.sent)
        vm.seenWhole(drawn.first { it.serverId == a.server.id })
        vm.answerRecommended(drawn)
        settleBoth()
        assertTrue(a.sent.isNotEmpty())
        assertEquals(emptyList<String>(), b.sent)
    }

    @Test fun theBarCountsAQuestionOnceItsEndWasReached() = rig {
        rule.setContent {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.width(360.dp).height(300.dp).testTag("list")) {
                item { com.billmongan.herdrdroid.ui.RecommendedBar(vm, vm.recommendations(), "list") }
            }
        }
        rule.waitForIdle()
        val drawn = vm.recommendations().picks
        assertEquals("the second is below the screen", 0, drawn.takeLast(1).count { vm.readyToSend(it) })
        repeat(40) { rule.onNodeWithTag("list").performTouchInput { swipe(Offset(centerX, bottom - 20f), Offset(centerX, bottom - 120f), 400) }; rule.waitForIdle() }
        assertTrue(drawn.all { vm.readyToSend(it) })
        rule.onNodeWithTag("answer-recommended").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Answer 2 as recommended").assertExists()
    }

    /** The line about the tap, once every answer of it is known to have gone or not. */
    private fun AppViewModel.line(): String? {
        repeat(600) {
            recommendedRun.line?.let { return it }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(2)
        }
        return null
    }

    @Test fun twoAgentsWithTheSameQuestionAreBothAnsweredByOneTap() = rig {
        val drawn = vm.recommendations()
        assertEquals(2, drawn.picks.size)
        assertEquals(0, drawn.others)
        assertTrue(drawn.picks.all { "(Recommended)" in it.answer && it.by == "claude".replaceFirstChar(Char::uppercase) })
        answer(drawn.picks)
        settleBoth()
        assertTrue("${a.sent}", a.sent.isNotEmpty())
        assertEquals(a.sent, b.sent)
        assertNull(vm.approveAllPending)
        assertEquals("2 answered", vm.line())
    }

    @Test fun aRecommendationThatChangesBetweenDrawAndTapIsNotSent() = rig {
        val drawn = vm.recommendations().picks
        b.frame = menu.replace("(Recommended)", "(Recommended) today")
        vm.questionsFeed.reread(entry(b)!!.key)
        read()
        answer(drawn)
        settleBoth()
        assertTrue(a.sent.isNotEmpty())
        assertEquals(emptyList<String>(), b.sent)
        assertEquals("1 answered, 1 changed: open", vm.line())
    }

    @Test fun aLockedPhoneOffersAndSendsNothing() = rig {
        val drawn = vm.recommendations().picks
        state("locked", true)
        assertEquals(0, vm.recommendations().picks.size)
        answer(drawn)
        settleBoth()
        assertEquals(emptyList<String>(), a.sent + b.sent)
    }

    /** A second tap stays for a permission that lasts: it is never part of the one tap. */
    @Test fun aRecommendedStandingPermissionIsLeftOut() =
        rig(second = menu.replace("Approve both (Recommended)", "Yes, allow all edits during this session (Recommended)")) {
            val now = vm.recommendations()
            assertEquals(listOf(a.server.id), now.picks.map { it.serverId })
            assertEquals(1, now.others)
        }
}
