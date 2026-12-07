package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QUESTION_CONTINUES_ABOVE_NOTE
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * H1 regression test (2.2.16 ADD3+ADD4 fix-r1):
 * A clipped Claude Ask dialog showing a guttered continuation without '?', focused "❯ 1. Alpha",
 * "2. Beta", "3. Type something.", divider, "4. Chat about this", and the normal Ask footer (with
 * no tab header and no "↑ N more lines") must both start scrollback recovery when history exists
 * and answer via checked keys in Chat when matching the live viewport.
 */
@RunWith(AndroidJUnit4::class)
class Add34FixR1Vm2216Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    internal class Fixture(private val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        private val herdrClient = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        val sent = mutableListOf<String>()
        var recentResult: ExecResult? = null
        var recentCapture: ((Int) -> String)? = null
        var afterSend: String? = null
        var beforeCheck: (() -> Unit)? = null
        var cardChecksRefused = 0
        var pythonChecks = 0
        var shellChecks = 0
        var terminal = "t1"
        var liveScrollOffset = 0
        private var statusNow = Status.NEEDS_YOU

        init {
            field("herdr").set(vm, herdrClient)
            state("current", server)
            state("link", Link.CONNECTED)
            status(Status.NEEDS_YOU)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun status(s: Status) {
            statusNow = s
            state("panes", listOf(Pane("p1", "tab", "w1", agent, s, "", "/fixture", terminalId = terminal, scrollOffset = liveScrollOffset)))
        }

        fun readSelectedPane() = runBlocking { vm.readPane("p1") }

        fun drainWithTime(done: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}""".trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (expectedConnection != null) assertEquals(connection, expectedConnection)
            if (command == "'/fixture/herdr' 'plugin' 'list' '--json'") {
                return ExecResult(0, """{"result":{"plugins":[]}}""", "")
            }
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)
                ?.takeIf { "herdrdroid-check" in command }
                ?.let { m ->
                    val python = "def identity():" in command
                    if (python) pythonChecks++ else shellChecks++
                    beforeCheck?.invoke()
                    val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                    if (occupantNow != m.groupValues[1] ||
                        !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], agent) ||
                        liveScrollOffset != 0
                    ) {
                        cardChecksRefused++
                        return ExecResult(
                            com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT,
                            com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n",
                            "",
                        )
                    }
                    var last = ok("")
                    var echoed = ""
                    for (part in m.groupValues[3].split(" && ")) {
                        if (part.startsWith("echo ")) {
                            echoed += part.removePrefix("echo ") + "\n"
                            continue
                        }
                        last = immediate(part, timeoutSeconds, expectedConnection)
                        if (last.exit != 0) break
                    }
                    return last.copy(out = echoed + last.out)
                }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$pane}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") ->
                    recentResult ?: ok(
                        recentCapture?.let { cap ->
                            val limit = checkNotNull(Regex("""'--lines' '(\d+)'""").find(command)).groupValues[1].toInt()
                            cap(limit)
                        } ?: frame,
                    )
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("def occupant():") && command.endsWith("'/fixture/herdr' 'p1' '$agent'") -> ok("")
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    val keys = command.substringAfter("'p1' ").replace("'", "")
                    sent += keys
                    afterSend?.let { frame = it }
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"${
            when (statusNow) {
                Status.IDLE -> "idle"
                Status.DONE -> "done"
                Status.WORKING -> "working"
                else -> "blocked"
            }
        }","cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":$liveScrollOffset}}"""

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    private companion object {
        val clippedGutteredWithoutQuestionMark = """
            │ Continued guidance for the deployment rollout.
            │ Choose which stage to promote first.
            ❯ 1. Alpha
                 First stage description
              2. Beta
                 Second stage description
              3. Type something.
            ────────────────────────────────────────────────────
              4. Chat about this

            Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()

        val fullScrollbackAboveClipped = """
            ────────────────────────────────────────────────────
            ☐ Deploy

            Which deployment stage should proceed?
            │ Rollout checklist details before options:
            $clippedGutteredWithoutQuestionMark
        """.trimIndent()
    }

    @Test
    fun clippedGutteredAskWithoutQuestionMarkReadsRecoversAndAnswersOnlyForMatchingViewport() {
        // Part A1: no scrollback header available -> card renders in Chat with QUESTION_CONTINUES_ABOVE_NOTE
        // and delivers "down enter" for Beta when the live viewport matches.
        fixture("claude", clippedGutteredWithoutQuestionMark) {
            recentResult = ExecResult(0, clippedGutteredWithoutQuestionMark, "")
            readSelectedPane()
            readSelectedPane()
            val card: Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertFalse("must stay answerable in Chat, not Terminal review", card.terminalReview)
            assertTrue(card.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
            assertEquals(listOf("Alpha", "Beta", "Type something.", "Chat about this"), card.choices.map { it.label })

            afterSend = "● Answered Claude's questions:\n  ⎿  · Deploy → Beta\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("delivered flag must be true: ${vm.notice}", delivered)
            assertEquals(listOf("down enter"), sent)
        }

        // Part A2: mismatched live viewport during computer check refuses and sends nothing.
        fixture("claude", clippedGutteredWithoutQuestionMark) {
            recentResult = ExecResult(0, clippedGutteredWithoutQuestionMark, "")
            readSelectedPane()
            readSelectedPane()
            val card: Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            beforeCheck = { frame = frame.replace("Alpha", "Gamma") }
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(1, cardChecksRefused)
            assertTrue("mismatched viewport must not receive keys: $sent", sent.isEmpty())
        }

        // Part B: scrollback contains the dialog header -> scrollback recovery triggers automatically and answers.
        fixture("claude", clippedGutteredWithoutQuestionMark) {
            recentCapture = { fullScrollbackAboveClipped }
            readSelectedPane()
            readSelectedPane()
            val card: Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertTrue("scrollback header must be recovered into question text", card.question.contains("Which deployment stage should proceed?"))
            assertEquals(listOf("Deploy"), card.shownParts().tabs.map { it.title })
            assertFalse(card.terminalReview)
            afterSend = "● Answered Claude's questions:\n  ⎿  · Deploy → Beta\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("recovered card answer must deliver: ${vm.notice}", delivered)
            assertEquals(listOf("down enter"), sent)
        }
    }
}
