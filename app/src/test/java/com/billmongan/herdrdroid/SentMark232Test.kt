package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.settleTakenBangs
import com.billmongan.herdrdroid.ssh.ExecResult
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.2 ("sometimes a pane thinks a message is queued when it is not, particularly Claude"): each way the mark came up or
 * stayed wrongly, and that a message which still waits keeps it and is never offered a second time. Invented text.
 */
@RunWith(RobolectricTestRunner::class)
class SentMark232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(60)
    private val working = "● Earlier reply.\n\n✶ Crafting… (3s)\n\n$rule\n❯ \n$rule\n  esc to interrupt"
    private fun holding(text: String) =
        "● Earlier reply.\n\n❯ $text\n  ⎿  Queued · ctrl+enter to send now\n\n$rule\n❯ Press up to edit queued messages\n$rule\n  esc to interrupt"
    private val queuedNote = "Queued in Claude · it reads these when its current step ends"
    private val sentNote = "Sent to Claude · not in its chat yet"

    private fun fixture(block: Fixture.() -> Unit) {
        val f = Fixture("claude", working)
        f.setPaneStatus(Status.WORKING)
        f.agentStatus = "working"
        try { f.block() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.settle() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(5) }

    /** One read of the log: its [items] as key, type and text. */
    private fun Fixture.log(vararg items: Triple<String, String, String>, reset: Boolean = false, session: String = "a", at: Long = System.currentTimeMillis()) {
        inputResult = {
            ExecResult(0, JSONObject().put("ok", true).put("cur", JSONObject().put("file", session).put("off", items.size)).put("reset", reset)
                .put("items", JSONArray(items.map { (k, t, text) -> JSONObject().put("k", k).put("t", t).put("text", text).put("ts", at) })).toString(), "")
        }
        runBlocking { vm.readTranscript("p1") }
        settle()
    }
    private fun user(key: String, text: String) = Triple(key, "user", text)

    private fun Fixture.look(screen: String) {
        viewport = screen
        runBlocking { vm.refreshWorkScreen("p1") }
        settle()
    }

    private fun Fixture.send(text: String) {
        vm.sendMessage(pane, text)
        settle()
        assertEquals(listOf(text), vm.pendingFor("p1").map { it.first })
    }
    private fun Fixture.waits() = vm.pendingFor("p1").map { it.first }

    @Test fun aMessageThatStartedTheTurnIsNotCalledQueued() = fixture {
        log(user("g0", "hello"), reset = true)
        send("run the tests")
        look(working)
        assertEquals(sentNote, vm.sentNoteFor("p1"))
        look(holding("run the tests"))
        assertEquals(queuedNote, vm.sentNoteFor("p1"))
        look(working)
        assertEquals("taken, though the log does not show it yet", sentNote, vm.sentNoteFor("p1"))
    }

    @Test fun aBrokenLinkProvesNothing() = fixture {
        log(user("g0", "hello"), reset = true)
        send("run the tests")
        look(holding("run the tests"))
        link(Link.OFFLINE)
        assertEquals(sentNote, vm.sentNoteFor("p1"))
    }

    @Test fun onceInTheLogTheMarkGoes() = fixture {
        log(user("g0", "yes"), reset = true)
        send("yes")
        log(user("g1", "yes"))
        assertEquals(emptyList<String>(), waits())
        assertNull(vm.sentNoteFor("p1"))
    }

    @Test fun afterClearTheSameWordsCountAgain() = fixture {
        log(user("g0", "yes"), user("g1", "yes"), reset = true)
        send("yes")
        log(user("n0", "yes"), reset = true, session = "b")
        assertEquals(emptyList<String>(), waits())
    }

    @Test fun aShorterReadOfTheSameLogStillFindsIt() = fixture {
        log(user("g0", "yes"), user("g1", "yes"), Triple("g2", "text", "Done."), reset = true)
        send("yes")
        log(Triple("g2", "text", "Done."), user("g3", "yes"), reset = true)
        assertEquals(emptyList<String>(), waits())
    }

    @Test fun olderCopiesReadLaterDoNotTakeItAway() = fixture {
        log(Triple("g5", "text", "Done."), reset = true)
        send("yes")
        log(user("g1", "yes"), Triple("g5", "text", "Done."), reset = true)
        assertEquals(listOf("yes"), waits())
    }

    @Test fun messagesJoinedIntoOneAreBothFound() = fixture {
        log(user("g0", "hello"), reset = true)
        send("run the tests")
        vm.sendMessage(pane, "then lint")
        settle()
        assertEquals(listOf("run the tests", "then lint"), waits())
        log(user("g1", "run the tests\n\nthen lint"))
        assertEquals(emptyList<String>(), waits())
    }

    @Test fun aMessageThatClaudeHoldsIsNeverOfferedAgain() = fixture {
        log(user("g0", "hello"), reset = true)
        send("run the tests")
        state("pendingSends", vm.pendingSends.map { it.copy(at = it.at - 60_000) })
        look(holding("run the tests"))
        setPaneStatus(Status.IDLE)
        agentStatus = "idle"
        log(Triple("g1", "text", "Done."))
        assertFalse(vm.pendingSends.single().undelivered)
        look(working)
        log(Triple("g2", "text", "More."))
        assertTrue("not held, and not in the log", vm.pendingSends.single().undelivered)
    }

    private fun Fixture.unconfirmed(sentAt: Long) = state("queued", listOf(AppViewModel.QueuedPrompt(1, "bang", "p1", "run the tests",
        writtenFor = pane, mayHaveSent = true, sentAt = sentAt, needsTap = true, note = "Delivery not confirmed")))

    /** What the app held and could not confirm, also from before it was started again. */
    @Test fun anUnconfirmedMessageGoesOnceTheLogHasIt() = fixture {
        val now = System.currentTimeMillis()
        unconfirmed(now)
        log(user("g0", "run the tests"), reset = true, at = now + 1_000)
        vm.settleTakenBangs("bang", pane, vm.transcriptItems, mapOf("g0" to now + 1_000), emptyList())
        assertEquals(emptyList<String>(), vm.queued.map { it.text })
    }

    @Test fun anOlderCopyDoesNotConfirmIt() = fixture {
        val now = System.currentTimeMillis()
        unconfirmed(now)
        log(user("g0", "run the tests"), reset = true, at = now - 600_000)
        assertEquals(listOf("run the tests"), vm.queued.map { it.text })
        assertTrue("nothing was sent", commands.none { "'agent' 'prompt'" in it || "'pane' 'run'" in it })
    }
}
