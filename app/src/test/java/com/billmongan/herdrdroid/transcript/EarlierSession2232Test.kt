package com.billmongan.herdrdroid.transcript

import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.TextQuestion
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * 2.2.32: a planned restart starts a new session log, and the chat used to begin again with it. The reader
 * goes on above it with the session the same pane was in before, and with no other. Runs transcript.py
 * where python3 is; invented text in the shape of each agent's own log.
 */
class EarlierSession2232Test {
    private val python = listOf("/usr/bin/python3", "/bin/python3").map { File(it) }.firstOrNull { it.canExecute() }
    private val script = listOf("src/main/assets/transcript.py", "app/src/main/assets/transcript.py").map { File(it) }.first { it.isFile }
    private val home = java.nio.file.Files.createTempDirectory("hd2232-earlier").toFile()
    private val cwd = "/fixture/project"
    private val a = "11111111-aaaa-7000-8000-000000000001"
    private val b = "22222222-bbbb-7000-8000-000000000002"
    private val c = "33333333-cccc-7000-8000-000000000003"
    private val t0 = Instant.parse("2026-01-10T10:00:00Z")

    @Before fun needsPython() = assumeTrue("needs python3", python != null)
    @After fun clean() { home.deleteRecursively() }

    private fun read(agent: String, cursor: JSONObject): TranscriptRead {
        val p = ProcessBuilder(python!!.path, "-I", script.path, agent, cwd, cursor.toString())
            .apply { environment()["HOME"] = home.path }.redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        p.waitFor()
        return Transcript.parseRead(out).also { assertTrue(out.take(500), it.ok) }
    }

    /** A live read of session [now] in a pane that was seen in [chain]. */
    private fun live(agent: String, now: String, vararg chain: String) =
        read(agent, JSONObject().put("pane", "w1:p1").put("hsid", now).put("chain", JSONArray(chain.toList())))

    /** Session [id]'s log, begun [at] minutes in: your message, then a reply, each a minute apart. */
    private fun log(agent: String, id: String, at: Long, said: List<Pair<String, String>>, folder: String = cwd,
        meta: JSONObject.() -> Unit = {}): File {
        val at0 = t0.plusSeconds(at * 60)
        val f = File(home, when (agent) {
            "codex" -> ".codex/sessions/2026/01/10/rollout-2026-01-10T10-00-00-$id.jsonl"
            "claude" -> ".claude/projects/${folder.replace('/', '-')}/$id.jsonl"
            "pi" -> ".pi/agent/sessions/--fixture-project--/2026-01-10T10-00-00-000Z_$id.jsonl"
            else -> ".omp/agent/sessions/--fixture-project--/2026-01-10T10-00-00-000Z_$id.jsonl"
        }).apply { parentFile!!.mkdirs() }
        fun text(kind: String, s: String) = JSONArray().put(JSONObject().put("type", kind).put("text", s))
        val lines = mutableListOf(when (agent) {
            "codex" -> JSONObject().put("type", "session_meta").put("payload",
                JSONObject().put("id", id).put("cwd", folder).put("source", "cli").apply(meta))
            "claude" -> JSONObject().put("type", "mode")
            else -> JSONObject().put("type", "session").put("id", id).put("cwd", folder).apply(meta)
        }.apply { if (agent != "claude") put("timestamp", at0.toString()) })
        said.forEachIndexed { i, (role, s) ->
            val when_ = at0.plusSeconds(i * 60L + 1).toString()
            lines += when (agent) {
                "codex" -> JSONObject().put("type", "response_item").put("payload", JSONObject().put("type", "message").put("role", role)
                    .put("content", text(if (role == "user") "input_text" else "output_text", s)))
                "claude" -> JSONObject().put("type", role).put("message", JSONObject().put("role", role).put("content", text("text", s)))
                else -> JSONObject().put("type", "message").put("message", JSONObject().put("role", role).put("content", text("text", s)))
            }.put("timestamp", when_)
        }
        if (agent == "omp") lines.add(0, JSONObject().put("type", "title").put("title", "a title")) // its first record, before the session's
        f.writeText(lines.joinToString("\n", postfix = "\n"))
        f.setLastModified(at0.plusSeconds(said.size * 60L).toEpochMilli())
        return f
    }

    private fun chat(n: String) = listOf("user" to "ask $n", "assistant" to "reply $n")
    private fun words(r: TranscriptRead) = Transcript.merge(emptyList(), r.items, true)
        .map { if (it is NoteItem) "--" else Transcript.plain(it) }

    @Test fun aRestartedSessionsChatGoesOnAboveItsStart() {
        for (agent in listOf("codex", "claude", "pi", "omp")) {
            log(agent, a, 0, chat("one"))
            log(agent, b, 10, chat("two"))
            log(agent, c, 20, chat("three"))
            val r = live(agent, c, a, b, c)
            assertEquals(agent, listOf("ask two", "reply two", "--", "ask three", "reply three"), words(r).takeLast(5))
            assertTrue("$agent: the one before is a Load earlier away", r.more)
        }
    }

    /** hd236 B4/B6/B7: pi restarted in the same pane. herdr still names the old session, but the log the
     *  running process writes is the new one, so the chat follows it and the old one is never a question. */
    @Test fun aPiRestartInSamePaneFollowsTheNewSession() {
        val child = ProcessBuilder("sleep", "30").apply { environment()["HERDR_PANE_ID"] = "w1:p1" }.start()
        try {
            log("pi", a, 0, chat("one"))
            val nowMinutes = Duration.between(t0, Instant.now()).toMinutes() + 2
            log("pi", b, nowMinutes, chat("two"))
            val r = live("pi", a, a)
            assertEquals(listOf("ask two", "reply two"), words(r))
            assertEquals("b", r.live?.sid)
            assertTrue("herdr is behind", r.live?.herdrStale == true)
            assertEquals("a", r.live?.herdrSid)
        } finally {
            child.destroy()
        }
    }

    @Test fun loadEarlierGoesOnIntoTheSessionBefore() {
        log("codex", a, 0, chat("one"))
        log("codex", b, 10, chat("two"))
        val now = log("codex", c, 20, chat("three"))
        var items = emptyList<Item>()
        var file = now.path
        var start = now.length()
        var reads = 0
        do {
            val r = read("codex", JSONObject().put("file", file).put("earlier", start).put("pin", file).put("live", now.path)
                .put("chain", JSONArray(listOf(a, b, c))))
            val have = items.map { it.key }.toSet()
            items = Transcript.merge(emptyList(), r.items, true).filter { it.key !in have } + items
            val cur = JSONObject(r.cursor)
            file = cur.optString("from").ifBlank { cur.getString("file") }
            start = cur.getLong("start")
        } while (r.more && ++reads < 9)
        assertEquals(listOf("ask one", "reply one", "--", "ask two", "reply two", "--", "ask three", "reply three"),
            items.map { if (it is NoteItem) "--" else Transcript.plain(it) })
        assertEquals("each log's keys are offsets that start over", items.size, items.map { it.key }.toSet().size)
    }

    @Test fun noOtherPanesOrSubagentsChatIsShown() {
        val mine = listOf("ask three", "reply three")
        log("codex", c, 20, chat("three"))
        log("codex", a, 0, chat("other pane"))
        assertEquals("a session this pane was never in", mine, words(live("codex", c, c)))
        assertEquals("nothing known of the pane", mine, words(live("codex", c)))
        log("codex", b, 10, chat("helper")) { put("parent_thread_id", a).put("source", JSONObject().put("subagent", JSONObject())) }
        assertEquals("a subagent", mine, words(live("codex", c, b, c)))
        log("codex", b, 10, chat("elsewhere"), folder = "/fixture/other")
        assertEquals("another folder", mine, words(live("codex", c, b, c)))
        log("codex", b, 10, chat("still going")).setLastModified(t0.plusSeconds(3600).toEpochMilli())
        assertEquals("written to after this one began", mine, words(live("codex", c, b, c)))
        log("codex", b, 30, chat("later"))
        assertEquals("a later one", mine, words(live("codex", c, b, c)))
        log("codex", b, 10, chat("two"))
        log("codex", c, 20, chat("three")) { put("forked_from_id", b) }
        assertEquals("a fork holds its history already", mine, words(live("codex", c, b, c)))
    }

    /** Several pi or Oh My Pi panes can share a folder: each reads the session herdr names for it, the last of these. */
    @Test fun aPaneNamedByPathReadsItsOwnSessionsOnly() {
        val d = "44444444-dddd-7000-8000-000000000004"
        for (agent in listOf("pi", "omp")) {
            fun shown(vararg chain: String) = words(live(agent, chain.last(), *chain))
            val mine = listOf("ask three", "reply three")
            log(agent, b, 10, chat("two"))
            log(agent, c, 20, chat("three"))
            log(agent, d, 30, chat("another pane"))
            assertEquals(agent, listOf("ask two", "reply two", "--") + mine, shown(b, c))
            log(agent, b, 10, chat("elsewhere"), folder = "/fixture/other")
            assertEquals("$agent: another folder", mine, shown(b, c))
            log(agent, b, 10, chat("renamed")) { put("id", a) }
            assertEquals("$agent: not the session its name says", mine, shown(b, c))
            log(agent, b, 10, chat("two"))
            log(agent, c, 20, chat("three")) { put("parentSession", b) }
            assertEquals("$agent: a fork holds its history already", mine, shown(b, c))
            // herdr names no session: the newest in the folder, with nothing of this pane's above what may be another's.
            assertEquals("$agent: no name", listOf("ask another pane", "reply another pane"),
                words(read(agent, JSONObject().put("pane", "w1:p1").put("chain", JSONArray(listOf(b, c))))))
        }
    }

    /** pi writes a session's log at its first reply. Until then the chat is empty, not another pane's; then it shows by itself. */
    @Test fun aNamedSessionWithNoLogYetIsAnEmptyChatUntilItHasOne() {
        for (agent in listOf("pi", "omp")) {
            log(agent, b, 10, chat("two"))
            log(agent, a, 30, chat("another pane"))
            val none = live(agent, c, b, c)
            assertEquals(agent, emptyList<String>(), words(none))
            assertTrue("$agent: what was shown goes", none.reset)
            assertFalse(agent, none.more)
            fun next(r: TranscriptRead) = read(agent, JSONObject(r.cursor).put("pane", "w1:p1").put("hsid", c).put("chain", JSONArray(listOf(b, c))))
            assertFalse("$agent: said once", next(none).reset)

            val follow = ProcessBuilder(python!!.path, "-I", script.path, "__follow__", agent, cwd,
                JSONObject().put("pane", "w1:p1").put("hsid", c).put("chain", JSONArray(listOf(b, c))).toString(), "20")
                .apply { environment()["HOME"] = home.path }.redirectErrorStream(true).start()
            try {
                val lines = follow.inputStream.bufferedReader()
                assertEquals(agent, emptyList<String>(), words(Transcript.parseRead(lines.readLine())))
                Thread.sleep(1_000)
                val f = log(agent, c, 20, chat("three"))
                val shown = listOf("ask two", "reply two", "--", "ask three", "reply three")
                assertEquals("$agent: the next thing said", shown, words(Transcript.parseRead(lines.readLine())))
                val r = next(none)
                assertTrue(agent, r.reset)
                assertEquals(agent, shown, words(r))
                f.delete()
            } finally { follow.destroyForcibly() }
        }
    }

    /** Codex 0.179 logs a message it sends you while it goes on working only as an item_completed event. */
    @Test fun aCodexMessageSentWhileItWorksIsShown() {
        val f = log("codex", a, 0, chat("one"))
        fun event(delivery: String?, s: String) = JSONObject().put("type", "event_msg").put("timestamp", t0.plusSeconds(300).toString()).put("payload",
            JSONObject().put("type", "item_completed").put("item", JSONObject().put("type", "AgentMessage").putOpt("delivery", delivery)
                .put("content", JSONArray().put(JSONObject().put("type", "Text").put("text", s)))))
        f.appendText("${event(null, "reply one")}\n${event("async", "while working")}\n")
        assertEquals("an ordinary reply is not shown twice", listOf("ask one", "reply one", "while working"), words(live("codex", a, a)))
    }

    /** What the earlier session ended with is not asked of you now. */
    @Test fun anEarlierSessionsLastQuestionIsNotTheOpenOne() {
        val asked = listOf<Item>(TextItem("$a:x1", "Which one?\n\n1. Red\n2. Blue"))
        assertNotNull(TextQuestion.inLog(asked))
        assertNull(TextQuestion.inLog(asked + NoteItem("new:$b", "New session")))
        val dialog = listOf<Item>(ToolItem("$a:c1", "t", "AskUserQuestion", "", "other", null, null, null, null, ToolState.RUNNING))
        assertTrue(TextQuestion.dialogOpenInLog(dialog, Status.NEEDS_YOU))
        assertFalse(TextQuestion.dialogOpenInLog(dialog + NoteItem("new:$b", "New session"), Status.NEEDS_YOU))
    }
}
