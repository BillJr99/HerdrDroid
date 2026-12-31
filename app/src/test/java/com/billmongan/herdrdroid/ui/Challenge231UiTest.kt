package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.CHALLENGE_PRIVATE
import com.billmongan.herdrdroid.CHALLENGE_PRIVATE_UNKNOWN
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OCCUPANT_REFUSAL
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.checkersFor
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.doneWhenOf
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Challenge
import com.billmongan.herdrdroid.herdr.DoneWhen
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.Turn
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.keepDoneWhen
import com.billmongan.herdrdroid.noteDoneWhen
import com.billmongan.herdrdroid.sendChallenge
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.store.Server
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.1: a second agent checks the work: who may, what it gets, and what its answer shows. At 320dp, as ChangesScreen231UiTest says why. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h2400dp")
class Challenge231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "challenge231", name = "C", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val made = mutableListOf<AppViewModel>()
    private val message = "Fix it\n\nDone when:\n1. Tests pass\n2. README is right"

    /** What the checking agent's log holds. */
    private var log: List<Pair<String, String>> = emptyList()

    @Before fun plainSeal() { DraftSeal.seal = { it }; DraftSeal.open = { it }; app.getSharedPreferences("done-when", 0).edit().clear().commit() }
    @After fun close() { rule.runOnUiThread { made.forEach { it.clearForTest() } } }

    private inner class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("transcript.py" !in command || "'codex'" !in command) return ExecResult(0, "", "")
            val items = JSONArray(log.mapIndexed { i, (kind, text) -> JSONObject().put("k", "i$i").put("t", kind).put("text", text) })
            return ExecResult(0, JSONObject().put("ok", true).put("cur", JSONObject()).put("items", items).toString(), "")
        }
    }

    private fun pane(id: String, agent: String, status: Status = Status.IDLE, tab: String = "", terminal: String = "t-$id") =
        Pane(id, "tab-$id", "w1", agent, status, "", "/work", tabLabel = tab, terminalId = terminal, scrollOffset = 0)

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(v) as MutableState<Any?>).value = value
    }

    private fun vm(vararg panes: Pane, private: List<String>? = emptyList()) = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            made += v
            v.holdReconnectForTest()
            AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
                .set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, Computer()))
            state(v, "current", server)
            state(v, "link", Link.CONNECTED)
            state(v, "panes", panes.toList())
            state(v, "tmpProbeServerId", server.id)
            state(v, "tmpProbeResult", TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = private)))
            v.screen = Screen.Challenge("p1")
        }
    }

    private fun show(v: AppViewModel) = rule.setContent { (v.screen as? Screen.Challenge)?.let { ChallengeScreen(v, it) } }
    private fun waitFor(tag: String) = rule.waitUntil(20_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = rule.waitUntil(20_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun AppViewModel.sent() = queued.map { it.paneId to it.text } + pendingSends.map { it.paneId to it.text }

    @Test fun nothingGoesOutBeforeSendAndTheAnswerComesBackByCriterion() {
        val claude = pane("p1", "claude")
        val v = vm(claude, pane("p2", "claude"), pane("p3", "codex", Status.WORKING))
        rule.runOnIdle { v.noteDoneWhen(server.id, claude, message, 1_000, during = false) }
        show(v)
        // The free one is chosen; the other kind works, so the user picks it.
        rule.onNodeWithTag("checker-p2").assertIsSelected()
        rule.onNodeWithTag("checker-p1").assertDoesNotExist()
        rule.onNodeWithText("It is working. The message goes when it is done.").assertIsDisplayed()
        rule.onNodeWithTag("checker-p3").performClick()
        rule.onNodeWithTag("challenge-review").performClick()
        waitFor("challenge-message")
        rule.onNodeWithTag("challenge-message").assertTextContains("1. Tests pass\n2. README is right", substring = true)
        rule.onNodeWithTag("challenge-message").assertTextContains("Folder: /work", substring = true)
        rule.onNodeWithTag("challenge-message").assertTextContains("another: not known", substring = true)
        rule.runOnIdle { assertEquals("nothing goes before Send", emptyList<Any>(), v.sent()); assertNull(v.doneWhenOf("p1").single().challenge) }
        rule.onNodeWithTag("challenge-send").performClick()
        val asked = rule.runOnIdle {
            val c = v.doneWhenOf("p1").single().challenge!!
            assertEquals("p3", c.pane)
            val (to, text) = v.sent().single()
            assertEquals("p3", to)
            assertTrue(text, "CHECK ${c.id}" in text)
            text to c
        }
        rule.onNodeWithTag("challenge-note").assertTextContains("The message waits until", substring = true)

        log = listOf("user" to asked.first, "text" to "CHECK ${asked.second.id}\n1. met: 5 passed\n2. not met: no such part")
        rule.runOnIdle { state(v, "queued", emptyList<Any>()); state(v, "panes", listOf(claude, pane("p2", "claude"), pane("p3", "codex"))) }
        waitForText("no such part")
        rule.onNodeWithText("Not met").assertIsDisplayed()
        rule.onNodeWithTag("challenge-back").performScrollTo().performClick()
        rule.onNodeWithTag("challenge-message").assertTextContains("1. README is right\n> no such part", substring = true)
        rule.onNodeWithTag("challenge-message").assert(!hasText("Tests pass", substring = true))
        rule.runOnIdle { assertEquals(emptyList<Any>(), v.queued.map { it.text }) }
        // Another agent in the first pane gets nothing.
        rule.runOnIdle { state(v, "panes", listOf(pane("p1", "claude", terminal = "new"), pane("p3", "codex"))) }
        rule.onNodeWithTag("challenge-send").performClick()
        rule.onNodeWithTag("review-refused").assertTextContains(OCCUPANT_REFUSAL)
    }

    @Test fun sendBackQueuesOnlyTheUnmetPointOnceForTheOriginalAgent() {
        val author = pane("p1", "claude", Status.WORKING)
        val v = vm(author, pane("p2", "codex"))
        rule.runOnIdle {
            val work = checkNotNull(DoneWhen.sent(message, author, 500, during = false))
            val reply = "CHECK abc\n1. met: tests passed\n2. not met: missing example"
            v.keepDoneWhen("p1", work.copy(challenge = Challenge("abc", "p2", "codex", "Codex", "t-p2", 2_000, work.live, reply)))
        }
        show(v)
        rule.onNodeWithTag("challenge-back").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(v.sent().isEmpty()) }
        rule.onNodeWithTag("challenge-send").performClick()
        rule.runOnIdle {
            val (to, text) = v.sent().single()
            assertEquals("p1", to)
            assertEquals("1. README is right\n> missing example", text.substringAfter("\n\n"))
            assertEquals(Screen.Agent("p1"), v.screen)
        }
    }

    @Test fun criteriaWrittenAfterTheWorkSaySo() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        show(v)
        rule.onNodeWithTag("challenge-no-criteria").assertIsDisplayed()
        rule.onNodeWithTag("challenge-review").assertIsNotEnabled()
        rule.onNodeWithTag("challenge-write").performClick()
        rule.onNodeWithTag("done-when-text").performTextReplacement("It builds")
        rule.onNodeWithText("Save").performClick()
        rule.onNode(hasText("after the work began. The agent was not given it.", substring = true)).assertIsDisplayed()
        rule.onNodeWithTag("challenge-review").performClick()
        waitFor("challenge-message")
        rule.onNodeWithTag("challenge-message").assertTextContains("1. It builds (written after the work began)", substring = true)
        // Another start of the app still has them.
        val again = vm(pane("p1", "claude"))
        rule.runOnIdle { assertTrue(again.doneWhenOf("p1").single().criteria.single().late) }
    }

    @Test fun aPrivatePaneIsNeitherCheckedNorAsked() {
        val claude = pane("p1", "claude")
        val secret = pane("p2", "opencode", tab = "opencode-private")
        val v = vm(claude, secret, pane("p3", "hermes"), pane("p4", "codex"), private = listOf("opencode-private"))
        val d = DoneWhen.late(listOf("A"), claude, 1)
        rule.runOnIdle {
            assertEquals(listOf("p4"), v.checkersFor(claude).map { it.pane.id })
            assertEquals(CHALLENGE_PRIVATE, v.sendChallenge(claude, d, "abc", d.live, secret, "Check"))
            assertEquals(CHALLENGE_PRIVATE, v.sendChallenge(secret, d, "abc", d.live, claude, "Check"))
            assertFalse(v.sendChallenge(claude, d, "abc", d.live, claude, "Check") == null)
            assertEquals(emptyList<Any>(), v.sent())
            v.screen = Screen.Challenge("p2")
        }
        show(v)
        rule.onNodeWithTag("challenge-private").assertIsDisplayed()
        rule.onNodeWithTag("challenge-review").assertDoesNotExist()
    }

    @Test fun whenTheServerDoesNotSayWhatIsPrivateTheScreenSaysSo() {
        val claude = pane("p1", "claude")
        val v = vm(claude, pane("p2", "codex"), pane("p3", "pi", Status.WORKING), private = null)
        rule.runOnIdle { v.keepDoneWhen("p1", DoneWhen.late(listOf("A"), claude, 1)) }
        show(v)
        rule.onNodeWithText(CHALLENGE_PRIVATE_UNKNOWN).assertIsDisplayed()
        // The checking agent may be private too: it says so, and only the user can choose it.
        val unsure = "The app cannot tell whether this pane is private."
        rule.onNodeWithText(unsure).assertIsDisplayed()
        rule.onNodeWithText("$unsure It is working. The message goes when it is done.").assertIsDisplayed()
        rule.onNodeWithTag("checker-p2").assertIsNotSelected()
        rule.onNodeWithTag("challenge-review").assertIsNotEnabled()
        rule.onNodeWithTag("checker-p2").performClick()
        rule.onNodeWithTag("checker-p2").assertIsSelected()
        rule.onNodeWithTag("challenge-review").assertIsEnabled()
    }

    @Test fun aFreeAgentOfAnotherKindComesFirst() {
        val held = pane("p5", "grok").copy(quotaHold = PaneQuotaHold(null, Instant.now().minusSeconds(5)))
        val v = vm(pane("p1", "claude"), pane("p2", "claude"), pane("p3", "pi", Status.NEEDS_YOU), pane("p4", "codex"), held, pane("p6", ""))
        rule.runOnIdle {
            val all = v.checkersFor(v.pane("p1")!!)
            assertEquals(listOf("p4", "p2"), all.take(2).map { it.pane.id })
            assertEquals(setOf("p3", "p5"), all.drop(2).map { it.pane.id }.toSet())
            assertTrue(all.drop(2).all { it.warn != null })
        }
    }

    @Test fun anAnswerInAnotherFormIsPlainText() {
        val v = vm(pane("p1", "claude"))
        val d = DoneWhen.late(listOf("A"), pane("p1", "claude"), 1)
        rule.setContent { Column { ChallengeCard(Challenge("abc", "p2", "codex", "Codex", null, 1, d.live, "All is met."), null) {} } }
        rule.onNodeWithTag("challenge-plain").assertIsDisplayed()
        rule.onNodeWithText("All is met.").assertIsDisplayed()
        rule.onNodeWithText("Met").assertDoesNotExist()
        rule.onNodeWithTag("challenge-back").assertDoesNotExist()
        assertEquals("Codex answered in its own words", challengeLine(Challenge("abc", "p2", "codex", "Codex", null, 1, d.live, "All is met.")))
        rule.runOnIdle { assertTrue(v.queued.isEmpty()) }
    }

    @Test fun noOfferAppearsBeforeARequestOrAfterAllResultsAreRead() {
        val agent = pane("p1", "claude")
        val v = vm(agent, pane("p2", "codex"))
        rule.setContent { Column { UnderTurn(v, "p1", Turn("a", 1_000, null, true, emptyList()), newest = true) } }
        rule.onNodeWithTag("challenge-line").assertDoesNotExist()
        rule.runOnIdle {
            for ((index, id) in listOf("abc", "def").withIndex()) {
                val work = DoneWhen.sent(message, agent, 500L + index, during = false)!!
                v.keepDoneWhen("p1", work.copy(challenge = Challenge(id, "p2", "codex", "Codex", "t-p2", 2_000, work.live, "Done")))
            }
            v.readOpinions["def"] = Unit
        }
        rule.onNodeWithTag("challenge-line").performClick()
        rule.runOnIdle {
            assertEquals(Screen.Challenge("p1", workId = v.doneWhenOf("p1").first().id), v.screen)
            v.readOpinions["abc"] = Unit
            v.screen = Screen.Agent("p1")
        }
        rule.onNodeWithTag("challenge-line").assertDoesNotExist()
    }

    @Test fun aRequestedCheckStaysOnTheNewestTurnWithoutAnOffer() {
        val claude = pane("p1", "claude")
        val v = vm(claude, pane("p2", "codex"))
        val turn = Turn("a", 1_000, null, true, emptyList())
        rule.runOnIdle {
            v.turnProofs.on = false
            val d = DoneWhen.sent(message, claude, 500, during = false)!!
            v.keepDoneWhen("p1", d.copy(challenge = Challenge("abc", "p2", "codex", "Codex", "t-p2", 2_000, d.live, "CHECK abc\n1. met: x\n2. not met: y")))
        }
        rule.setContent { Column {
            UnderTurn(v, "p1", turn.copy(started = 3_000), newest = true)
            UnderTurn(v, "p1", turn, newest = false)
        } }
        rule.onAllNodesWithTag("challenge-line").assertCountEquals(1)
        rule.onNodeWithText("Checked by Codex: 1 met, 1 not met").assertIsDisplayed()
        rule.onNodeWithText("Second opinion (say done when)").assertDoesNotExist()
        rule.onNodeWithTag("challenge-line").performClick()
        rule.runOnIdle {
            assertEquals(Screen.Challenge("p1", workId = v.doneWhenOf("p1").last().id), v.screen)
            v.turnProofs.on = true
        }
    }

    @Test fun theMessageBoxDialogPutsTheCriteriaInTheMessage() {
        var now = "Fix it"
        rule.setContent { DoneWhenForMessage(now, {}) { now = it } }
        rule.onNodeWithTag("done-when-text").performTextReplacement("Tests pass\nREADME is right")
        rule.onNodeWithText("Put in the message").performClick()
        rule.runOnIdle { assertEquals(message, now) }
    }

    @Test fun itAsksDoneWhenFirstWithTheCriteriaFilledIn() {
        val claude = pane("p1", "claude")
        val v = vm(claude, pane("p2", "codex"))
        rule.runOnIdle { v.noteDoneWhen(server.id, claude, message, 1_000, during = false); v.screen = Screen.Challenge("p1", ask = true) }
        show(v)
        rule.onNodeWithTag("done-when-text").assertTextContains("Tests pass\nREADME is right")
        rule.onNodeWithTag("done-when-text").performTextReplacement("It builds")
        rule.onNodeWithText("Next").performClick()
        rule.onNodeWithTag("done-when-text").assertDoesNotExist()
        rule.onNodeWithTag("challenge-review").performClick()
        waitFor("challenge-message")
        rule.onNodeWithTag("challenge-message").assertTextContains("1. It builds", substring = true)
        rule.runOnIdle { assertEquals("nothing goes before Send", emptyList<Any>(), v.sent()) }
    }

    @Test fun cancelGoesBackToTheChatAndSendsNothing() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        rule.runOnIdle { v.screen = Screen.Challenge("p1", ask = true) }
        show(v)
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(Screen.Agent("p1"), v.screen); assertEquals(emptyList<Any>(), v.sent()) }
    }

    @Test fun skipChecksAgainstTheMessageItself() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        rule.runOnIdle {
            AppViewModel::class.java.getDeclaredField("transcriptPane").apply { isAccessible = true }.set(v, "p1")
            state(v, "transcriptItems", listOf(UserItem("u", "Add a dark theme.\nKeep the old one.")))
            v.screen = Screen.Challenge("p1", ask = true)
        }
        show(v)
        rule.onNodeWithText("Skip").performClick()
        rule.onNodeWithTag("challenge-skipped").assertExists()
        rule.onNodeWithTag("challenge-review").performClick()
        waitFor("challenge-message")
        rule.onNodeWithTag("challenge-message").assertTextContains("> Add a dark theme.\n> Keep the old one.", substring = true)
        rule.onNodeWithTag("challenge-send").performClick()
        rule.runOnIdle {
            assertEquals("p2", v.sent().single().first)
            assertTrue(v.doneWhenOf("p1").single().criteria.isEmpty())
        }
    }

    @Test fun skipWithNoMessageToCheckAgainstSaysSo() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        rule.runOnIdle { v.screen = Screen.Challenge("p1", ask = true) }
        show(v)
        rule.onNodeWithText("Skip").performClick()
        rule.onNodeWithTag("challenge-review").assertIsNotEnabled()
    }
}
