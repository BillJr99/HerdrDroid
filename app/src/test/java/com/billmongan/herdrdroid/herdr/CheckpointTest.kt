package com.billmongan.herdrdroid.herdr

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1, Undo to here: which checkpoint belongs to which message, and what is kept and shown. */
@RunWith(AndroidJUnit4::class)
class CheckpointTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private fun mark(text: String, at: Long, id: String? = "c$at") = UndoMark("s", "p1", Checkpoints.words(text), at, id, "/work/repo")

    @Test fun aMessageFindsItsCheckpointHoweverTheLogWrapsIt() {
        val items = listOf(UserItem("a", "Fix the\n  login page."), TextItem("b", "Done"), UserItem("c", "Now the footer"))
        val found = Checkpoints.match(listOf(mark("Fix the login page.", 10_000)), items, mapOf("a" to 11_000L, "c" to 60_000L))
        assertEquals(setOf("a"), found.keys)
        assertEquals("c10000", found["a"]?.id)
    }

    @Test fun theSameWordsTwiceEachFindTheirOwn() {
        val items = listOf(UserItem("a", "go on"), UserItem("b", "go on"), UserItem("c", "go on"))
        val times = mapOf("a" to 1_000L, "b" to 21_000L, "c" to 41_000L)
        val found = Checkpoints.match(listOf(mark("go on", 40_000), mark("go on", 20_000)), items, times)
        assertEquals(mapOf("b" to "c20000", "c" to "c40000"), found.mapValues { it.value.id })
    }

    @Test fun aGuessIsNeverOffered() {
        // One was typed at the computer after the checkpoint: which of the two is it?
        val items = listOf(UserItem("a", "go on"), UserItem("b", "go on"))
        val found = Checkpoints.match(listOf(mark("go on", 20_000)), items, mapOf("a" to 21_000L, "b" to 41_000L))
        assertEquals(setOf("a", "b"), found.keys)
        found.values.forEach { assertNull(it.id); assertEquals(Checkpoints.TWICE, it.why) }
        assertTrue("no times at all", Checkpoints.match(listOf(mark("go on", 20_000)), items, emptyMap()).values.all { it.id == null })
    }

    @Test fun anOlderMessageAndOneOnItsWayHaveNone() {
        val items = listOf(UserItem("a", "go on"), UserItem("b", "go on", sending = true))
        assertTrue(Checkpoints.match(listOf(mark("go on", 20_000)), items, mapOf("a" to 1_000L)).isEmpty())
    }

    @Test fun whatIsKeptHoldsNoWordsAndEnds() {
        val marks = listOf(mark("a private plan", 1_000).copy(undone = "u"), mark("other", 2_000, id = null).copy(why = "The server took too long"))
        val text = Checkpoints.save(marks)
        assertFalse(text, "private" in text)
        assertEquals(marks, Checkpoints.load(text))
        assertTrue(Checkpoints.load("damaged").isEmpty() && Checkpoints.load(null).isEmpty())
        val day = 86_400_000L
        assertEquals(listOf(15 * day), Checkpoints.keep(listOf(mark("a", 0), mark("a", 15 * day)), 15 * day).map { it.at })
        assertEquals(400, Checkpoints.keep((1L..500L).map { mark("a", it) }, 500).size)
    }

    @Test fun onlyAnAgentThatWorksInTheRepositoryIsInTheWay() {
        fun pane(id: String, cwd: String, status: Status, agent: String? = "claude") = Pane(id, "t", "w", agent, status, "", cwd)
        val panes = listOf(pane("own", "/work/repo", Status.IDLE), pane("below", "/work/repo/app", Status.WORKING), pane("beside", "/work/repo2", Status.WORKING),
            pane("shell", "/work/repo", Status.WORKING, null))
        assertEquals(listOf("below"), Checkpoints.working(panes, "/work/repo", "own").map { it.id })
        assertEquals("its own pane counts wherever it went", listOf("beside"), Checkpoints.working(panes, "/other", "beside").map { it.id })
    }

    @Test fun anotherAgentInTheRepositoryIsNoticedAlsoWhenIdle() {
        fun pane(id: String, cwd: String, agent: String? = "claude") = Pane(id, "t", "w", agent, Status.IDLE, "", cwd)
        val own = pane("own", "/work/repo")
        assertTrue(Checkpoints.shared(listOf(own, pane("below", "/work/repo/app")), "/work/repo", "own"))
        assertFalse(Checkpoints.shared(listOf(own, pane("beside", "/work/repo2"), pane("shell", "/work/repo", null)), "/work/repo", "own"))
    }

    @Test fun namesFromTheServerAreMadeSafeToShow() {
        val look = undoLook(JSONObject("""{"ok":true,"plan":"p","commits":2,"moved":false,"changed":{"n":300,"names":["a\nb","x\u202Etxt.exe"]},
            "deleted":{"n":0,"names":[]},"new":{"n":0,"names":[]},"left":{"n":1,"names":[["big.bin","larger than 20 MB"]]}}"""))
        assertEquals(300, look.changed.count)
        assertEquals("a\u00B7b", look.changed.names[0])
        assertFalse('\u202E' in look.changed.names[1])
        assertEquals(listOf("big.bin" to "larger than 20 MB"), look.left)
        assertFalse(look.nothing)
    }
}
