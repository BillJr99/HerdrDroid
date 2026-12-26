package com.billmongan.herdrdroid.transcript

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.2.9: the chats kept on the phone, and how reads fold into them (the user: "cache better"). */
class ChatCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val items: List<Item> = listOf(
        UserItem("u1", "hello"),
        ThinkItem("th1", "thinking", 1200),
        TextItem("t1", "Hi there"),
        ToolItem("tool1", "c1", "Bash", "Run ls", "bash", "ls -la", DiffData("a.kt", "x", "y"), "@@ patch", "out", ToolState.OK,
            path = "/tmp/a", image = null, attach = listOf("/tmp/f.pdf")),
        ToolItem("tool2", "c2", "Bash", "Still going", "bash", null, null, null, null, ToolState.RUNNING),
        NoteItem("n1", "model opus"),
        ImageItem("i1", logFile = "/l.jsonl", logOffset = 42, logIndex = "[1,2]", mime = "image/png", kb = 3, user = true, name = "shot.png"),
    )
    private val chat = CachedChat(items, """{"file":"/l.jsonl","off":900}""", true, "Title", 100L, "/l.jsonl", "claude")

    private fun read(cursor: String, reset: Boolean, vararg raw: String) =
        TranscriptRead(true, null, cursor, reset, false, null, raw.map { JSONObject(it) })

    @Test fun everyItemTypeRoundTrips() {
        val back = ChatCodec.decode(ChatCodec.encode(chat))!!
        assertEquals(items, back.items)
        assertEquals(chat.cursor, back.cursor)
        assertEquals(chat.copy(items = back.items), back)
    }

    @Test fun labelTimesSurviveCacheWithoutPromotingOrderingEstimates() {
        val next = chat.withRead(read(chat.cursor, false,
            """{"t":"user","k":"u1","text":"hello","ts":1700000000000}""",
            """{"t":"text","k":"t2","text":"untimed"}"""), seenAt = 1700000010000L)
        assertTrue(next.times.containsKey("t2"))
        val back = ChatCodec.decode(ChatCodec.encode(next))!!
        assertEquals(mapOf("u1" to 1700000000000L), back.logTimes)
        assertEquals(next.items, back.items)
        val legacy = JSONObject(ChatCodec.encode(next))
        legacy.getJSONArray("items").getJSONObject(0).remove("ts")
        assertTrue(ChatCodec.decode(legacy.toString())!!.logTimes.isEmpty())
    }

    @Test fun aReusedKeyDoesNotInheritTheOldSessionsLabel() {
        val before = chat.withRead(read(chat.cursor, false,
            """{"t":"user","k":"u1","text":"hello","ts":1700000000000}"""))
        val reset = before.withRead(read("""{"file":"/other.jsonl"}""", true,
            """{"t":"user","k":"u1","text":"hello"}"""))
        assertTrue(reset.logTimes.isEmpty())
    }

    @Test fun aMessageStillBeingSentIsNotKept() {
        val back = ChatCodec.decode(ChatCodec.encode(chat.copy(items = items + UserItem("p1", "queued", sending = true))))!!
        assertEquals(items, back.items)
    }

    @Test fun onlyTheNewestItemsAreKeptAndEarlierIsNotReadAcrossTheGap() {
        val many = (1..ChatCodec.MAX_ITEMS + 50).map { TextItem("t$it", "reply $it") }
        val back = ChatCodec.decode(ChatCodec.encode(chat.copy(items = many, more = false)))!!
        assertEquals(ChatCodec.MAX_ITEMS, back.items.size)
        assertEquals("t${ChatCodec.MAX_ITEMS + 50}", back.items.last().key)
        assertTrue(back.more)
        assertEquals(-1L, back.start)
    }

    @Test fun longToolOutputIsCut() {
        val big = ToolItem("x", "c", "Bash", "t", "bash", null, null, null, "y".repeat(50_000), ToolState.OK)
        val back = ChatCodec.decode(ChatCodec.encode(chat.copy(items = listOf(big))))!!
        assertTrue((back.items[0] as ToolItem).out!!.length < 9_000)
    }

    @Test fun aDeltaReadAddsOnlyWhatIsNew() {
        val next = chat.withRead(read("""{"file":"/l.jsonl","off":1000}""", false,
            """{"t":"text","k":"t1","text":"Hi there"}""", """{"t":"text","k":"t2","text":"New reply"}""",
            """{"t":"result","ref":"c2","out":"done","err":false}"""))
        assertEquals(items.size + 1, next.items.size)
        assertEquals(1, next.items.count { it.key == "t1" })
        assertEquals("t2", next.items.last().key)
        assertEquals(ToolState.OK, (next.items.first { it.key == "tool2" } as ToolItem).state)
        assertEquals("""{"file":"/l.jsonl","off":1000}""", next.cursor)
        assertEquals(100L, next.start)
    }

    @Test fun aResetReplacesTheChat() {
        val next = chat.withRead(read("""{"file":"/other.jsonl","off":50,"start":0}""", true, """{"t":"user","k":"u9","text":"new session"}"""))
        assertEquals(listOf<Item>(UserItem("u9", "new session")), next.items)
        assertEquals("/other.jsonl", next.file)
        assertEquals("claude", next.agent)
    }

    @Test fun anEmptyReadKeepsEverything() {
        val next = chat.withRead(read("""{"file":"/l.jsonl","off":900}""", false))
        assertEquals(items, next.items)
    }

    private fun store(max: Long = 8L * 1024 * 1024) = ChatStore(tmp.root,
        { b -> ByteArray(b.size) { (b[it].toInt() xor 0x5a).toByte() } },
        { b -> ByteArray(b.size) { (b[it].toInt() xor 0x5a).toByte() } }, max)

    @Test fun storeSavesLoadsAndSealsIt() {
        val s = store()
        s.save("srv-1", "w1:p2", chat)
        assertEquals(items, s.load("srv-1", "w1:p2")!!.items)
        val f = tmp.root.listFiles()!!.single()
        assertFalse(String(f.readBytes()).contains("hello"))
        assertNull(s.load("srv-1", "w1:p3"))
        assertNull(s.load("srv-2", "w1:p2"))
    }

    @Test fun aDamagedFileIsSetAsideNotShown() {
        val s = store()
        s.save("srv-1", "w1:p2", chat)
        tmp.root.listFiles()!!.single().writeBytes(byteArrayOf(1, 2, 3))
        assertNull(s.load("srv-1", "w1:p2"))
        // Out of the chat folder (1.3.2), never deleted: only the unreadable/ folder is left.
        assertEquals(listOf("unreadable"), tmp.root.listFiles()!!.map { it.name })
        assertEquals(1, java.io.File(tmp.root, "unreadable").listFiles()!!.size)
    }

    @Test fun closedPanesAndForgottenServersAreRemoved() {
        val s = store()
        s.save("srv-1", "w1:p2", chat)
        s.save("srv-1", "w1:p3", chat)
        s.save("srv-2", "w1:p2", chat)
        s.keepOnly("srv-1", listOf("w1:p3"))
        assertNull(s.load("srv-1", "w1:p2"))
        assertEquals(items, s.load("srv-1", "w1:p3")!!.items)
        s.removeServer("srv-1")
        assertNull(s.load("srv-1", "w1:p3"))
        assertEquals(items, s.load("srv-2", "w1:p2")!!.items)
    }

    @Test fun theOldestFilesGoPastTheSizeCap() {
        val one = ChatCodec.encode(chat).length.toLong()
        val s = store(max = one * 2 + one / 2)
        s.save("srv", "a", chat); tmp.root.listFiles()!!.forEach { it.setLastModified(1_000) }
        s.save("srv", "b", chat); tmp.root.listFiles()!!.first { it.lastModified() != 1_000L }.setLastModified(2_000)
        s.save("srv", "c", chat)
        assertNull(s.load("srv", "a"))
        assertEquals(items, s.load("srv", "c")!!.items)
    }

    /** Step 2: a chat past the phone's limits keeps its newest items in memory too. */
    @Test fun aChatBeyondPhoneLimitsKeepsItsNewestWhenCoerced() {
        val many = (1..ChatCodec.MAX_ITEMS + 50).map { TextItem("t$it", "reply $it") }
        val out = chat.copy(items = many, more = false, start = 100L).coercedToPhoneLimits()
        assertEquals(ChatCodec.MAX_ITEMS, out.items.size)
        assertEquals("t51", out.items.first().key)
        assertEquals("t${ChatCodec.MAX_ITEMS + 50}", out.items.last().key)
        assertTrue(out.more)
        assertEquals(-1L, out.start)
        assertEquals("/l.jsonl", out.file)
    }

    /** Step 2: trimming never drops a message still being sent, nor a question. */
    @Test fun coercionNeverDropsUnsentTextOrQuestions() {
        val old = (1..ChatCodec.MAX_ITEMS + 10).map { TextItem("t$it", "reply $it") }
        val sending = UserItem("send-1", "typing…", sending = true)
        val asked = QuestionItem("q1", listOf(QPart(question = "run it?")))
        val c = chat.copy(items = old + sending + asked, more = false)
        val out = c.coercedToPhoneLimits()
        assertTrue(out.items.any { it.key == "send-1" })
        assertTrue(out.items.any { it.key == "q1" })
        assertEquals("t${ChatCodec.MAX_ITEMS + 10}", out.items.last { it is TextItem }.key)
    }

    /** Step 2: every known time stays, like the phone copy, so a re-read item keeps its first-seen time. */
    @Test fun coercionKeepsEveryKnownTime() {
        val many = (1..ChatCodec.MAX_ITEMS + 10).map { TextItem("t$it", "reply $it") }
        val times = many.associate { it.key to 1L }
        val out = chat.copy(items = many, times = times, seen = times, logTimes = times, shown = times).coercedToPhoneLimits()
        assertEquals(times, out.times)
        assertEquals(times, out.seen)
        assertEquals(times, out.logTimes)
        assertEquals(times, out.shown)
    }

    /** Step 2: a chat within the limits comes back untouched. */
    @Test fun aChatWithinLimitsIsNotCoerced() {
        assertEquals(chat, chat.coercedToPhoneLimits())
    }

    /** Review H1: the trim forgets the shown start, so Load earlier re-reads the dropped range. */
    @Test fun trimForgetsTheShownStartSoEarlierReadsTheDroppedRange() {
        val many = (1..350).map { TextItem("c$it", "line $it") }
        val out = chat.copy(items = many, more = false, start = 50L).coercedToPhoneLimits()
        assertEquals(300, out.items.size)
        assertEquals("c51", out.items.first().key)
        assertTrue(out.more)
        assertEquals(-1L, out.start)
        assertEquals("/l.jsonl" to 52L, Transcript.earlierPoint(out.items, out.cursor, out.file, out.start))
    }

    /** Review H3: an item weighs its key plus its text fields, never JSON. */
    @Test fun anItemWeighsItsKeyAndText() {
        assertEquals(1 + 5, TextItem("k", "hello").memSize())
        assertEquals(4 + 7, UserItem("send", "typing…", sending = true).memSize())
        val tool = ToolItem("o1", "t1", "run", "Run it", "exec", "in", null, null, "output here",
            ToolState.OK, "/w", null, emptyList(), null, null)
        assertEquals("o1".length + "run".length + "Run it".length + "exec".length + "t1".length +
            "in".length + "output here".length + "/w".length, tool.memSize())
    }

    /** Review 2 L1: trimming past the limit still keeps an older unsent message. */
    @Test fun trimPastTheLimitKeepsAnOlderUnsentMessage() {
        val sending = UserItem("u-old", "unsent text", sending = true)
        val items = listOf(sending) + (1..5).map { TextItem("t$it", "line $it") }
        val out = checkNotNull(takeNewestWithin(items, 3, 10_000_000))
        assertTrue("the unsent message survives the trim", out.any { it.key == "u-old" })
        assertEquals(listOf("u-old", "t3", "t4", "t5"), out.map { it.key })
    }

    /** Review 2 B: trimming past the limit leaves no hole: older items go with the dropped one. */
    @Test fun trimPastTheLimitLeavesNoHole() {
        val sending = UserItem("u-old", "unsent text", sending = true)
        val items = listOf(sending, TextItem("o", "old"), TextItem("h", "x".repeat(1000)), TextItem("n", "new"))
        val out = checkNotNull(takeNewestWithin(items, 10, 1000))
        assertEquals("only the newest run survives, plus the unsent message",
            listOf("u-old", "n"), out.map { it.key })
    }
}
