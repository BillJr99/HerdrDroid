package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.3.1, "Search chats": what is asked of a server, what its answer says, and the search over the phone's copy. */
@RunWith(RobolectricTestRunner::class)
class ChatSearch231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val hostile = "-rf \"it's\" \$(x) `y`\n.* é漢"

    @Test fun theWordsGoAsDataAndNeverAsShellText() {
        val arg = ChatSearch.ask(hostile, listOf(Pane("w1:p1", "t", "w", "claude", Status.IDLE, "", "/w/it's here", sessionId = "s")))
        assertTrue(arg, arg.matches(Regex("[A-Za-z0-9+/=]+")))
        val o = JSONObject(String(java.util.Base64.getDecoder().decode(arg), Charsets.UTF_8))
        assertEquals(hostile, o.getString("q"))
        assertEquals("/w/it's here", o.getJSONArray("panes").getJSONObject(0).getString("cwd"))
    }

    @Test fun anAnswerIsReadAndItsTextMasked() {
        val secret = "sk-" + "A1b2C3d4E5f6G7h8I9j0".repeat(3)
        val r = ChatSearch.parse("""{"ok":true,"capped":true,"more":["a"],"unread":[{"pane":"b","why":"no log"}],""" +
            """"hits":[{"pane":"a","k":"c10","ts":5000,"who":"user","before":"key ","match":"$secret","after":" end"}]}""")
        assertEquals(listOf("a"), r.older)
        assertEquals(listOf("b" to "no log"), r.unread)
        assertTrue(r.capped)
        assertEquals(5000L, r.hits.single().at)
        assertTrue(r.hits.single().snippet, secret !in r.hits.single().snippet)
    }

    @Test(expected = HerdrError::class) fun aRefusalIsAnErrorAndNotNothingFound() {
        ChatSearch.parse("""{"ok":false,"why":"type at least 3 characters"}""")
    }

    @Test fun theSecondPassAsksForPastSessionsAndReadsThem() {
        val panes = listOf(Pane("w1:p1", "t", "w", "claude", Status.IDLE, "", "/w/a", sessionId = "s"))
        val today = JSONObject(String(java.util.Base64.getDecoder().decode(ChatSearch.ask("lantern", panes)), Charsets.UTF_8))
        assertNull("today's request is unchanged", today.opt("past"))
        val past = JSONObject(String(java.util.Base64.getDecoder().decode(ChatSearch.ask("lantern", panes, past = true)), Charsets.UTF_8))
        assertEquals(true, past.getBoolean("past"))
        assertEquals("lantern", past.getString("q"))
        val r = ChatSearch.parse("""{"ok":true,"hits":[{"pane":"w1:p1","k":"p0-c0","ts":5000,"who":"user","before":"the ","match":"lantern","after":" lit","ref":"/home/u/.claude/projects/-w-a/old.jsonl","title":"Old lantern chat","when":1767323045}],"past":{"searched":2,"total":5,"stopped":2,"cut":"time","agy":false}}""")
        val hit = r.hits.single()
        val s = hit.session!!
        assertEquals("/home/u/.claude/projects/-w-a/old.jsonl", s.ref)
        assertEquals("Old lantern chat", s.title)
        assertEquals(1767323045L, s.whenSec)
        assertNull(s.db)
        assertEquals(PastSearched(2, 5, 2, "time", false), r.past)
        val old = ChatSearch.parse("""{"ok":true,"hits":[{"pane":"w1:p1","k":"c1","ts":5000,"who":"user","before":"","match":"lantern","after":""}]}""")
        assertNull(old.hits.single().session)
        assertNull(old.past)
    }

    @Test fun theMarkIsLiteralAndWithoutRegardToCase() {
        assertEquals(2..4, ChatSearch.mark("a A.B c", "a.b"))
        assertEquals("The dark theme is in: theme.css under Appearance", ChatSearch.plain("The dark theme is in: `theme.css` under **Appearance** ```sh", "dark theme"))
        assertEquals("marks that you looked for stay", "run `make` now", ChatSearch.plain("run `make` now", "`make`"))
        assertNull(ChatSearch.mark("aab", "a.b"))
        assertEquals(0..2, ChatSearch.mark("x y z", "x\ny"))
    }

    @Test fun thePhonesCopyIsSearchedNewestFirstInMessagesOnly() {
        val items = listOf(UserItem("c1", "Beacon one"), ThinkItem("c2", "beacon thought", null), NoteItem("c3", "beacon note"),
            TextItem("c4", "the beacon two"), UserItem("c5", "beacon unsent", sending = true))
        val (hits, more) = ChatSearch.inKept("BEACON", "p", CachedChat(items, "", false, null, logTimes = mapOf("c4" to 9L)))
        assertEquals(listOf("c4", "c1"), hits.map { it.key })
        assertEquals(listOf(9L, null), hits.map { it.at })
        assertEquals(listOf(false, true), hits.map { it.fromYou })
        assertTrue(!more)
        val many = CachedChat(List(30) { UserItem("c$it", "buoy $it") }, "", false, null)
        val (ten, cut) = ChatSearch.inKept("buoy", "p", many)
        assertEquals(ChatSearch.PER_PANE, ten.size)
        assertTrue(cut)
    }
}
