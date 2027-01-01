package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.ui.marks

/**
 * 2.3.7 (hd237-advice-approvals, step 1): every queue request kind through the app's own notice.
 * Each row is one kind; the test runs it and records asked or the reason it is left out.
 * Per-agent approval captures join this table once inventoried (plan-muse.md).
 */
class AdviceApprovalsTable237Test {
    private val target = Pane("p1", "t1", "w", "claude", Status.IDLE, "", "/work", tabLabel = "lead")
    private fun row(
        id: String, command: String = "ls /work", cut: Boolean = false, masked: Boolean = false,
        pane: String = "worker", tab: String = "t2", reason: String = "Show folder", summary: String = "List it",
    ) = AskRow(
        "server", "Server",
        AskItem(id, id.repeat(32), 1L, 0L, pane, tab, "other", "", "/work",
            command, cut, summary, reason, Undo.YES, masked), 0,
    )

    private fun asked(vararg rows: AskRow): Set<String> =
        requestNotice(target, rows.toList())?.keys.orEmpty()

    @Test fun `a normal request is asked`() {
        assertEquals(setOf("server|q1|" + "q1".repeat(32)), asked(row("q1")))
    }

    @Test fun `a blank command is left out`() {
        assertTrue(asked(row("q1", command = "   ")).isEmpty())
        assertNull(requestNotice(target, listOf(row("q1", command = ""))))
    }

    @Test fun `a duplicate id is asked once`() {
        assertEquals(setOf("server|q1|" + "q1".repeat(32)), asked(row("q1"), row("q1", command = "ls /tmp")))
    }

    @Test fun `a command over 8192 characters is sent cut`() {
        // Step 2 gap 3: send its start with cut true instead of dropping it silently.
        val long = "x".repeat(9000)
        val batch = checkNotNull(requestNotice(target, listOf(row("q1", command = long))))
        assertEquals(setOf("server|q1|" + "q1".repeat(32)), batch.keys)
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("cut flag is set", "\"cut\":true" in line.replace(" ", ""))
        assertTrue("start is sent", long.take(100) in line)
        assertTrue("whole text is not sent", long !in line)
    }

    @Test fun `a masked command keeps the rest`() {
        // Step 2 gap 2 (2.3.24): hide only the value; a server-masked row travels as it came.
        val batch = requestNotice(target, listOf(row("q1", command = "deploy --token s3cret", masked = true)))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("masked command value is hidden", "deploy --token •••" in line)
        assertTrue("secret never reaches the notice", "s3cret" !in line)
        assertTrue("masked flag stays true", "\"masked\":true" in line)
    }

    @Test fun `a secret value in the command keeps the rest`() {
        // Step 2 gap 2: same rule as masked, both sides.
        val batch = requestNotice(target, listOf(row("q1", command = "login --password hunter2")))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("secret command value is hidden", "login --password •••" in line)
        assertTrue("secret never reaches the notice", "hunter2" !in line)
        assertTrue("masked flag is set", "\"masked\":true" in line)
    }

    @Test fun `a cut row keeps its flag`() {
        val batch = requestNotice(target, listOf(row("q1", cut = true)))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("cut flag is sent", "\"cut\":true" in line.replace(" ", ""))
    }

    @Test fun `the coordinator's own request is marked`() {
        val batch = requestNotice(target, listOf(row("q1", pane = "p1")))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("own request is marked", "This is your own request" in line)
    }

    private val agents = mapOf(
        "agy" to "screens/agy/sim/approval.ansi",
        "claude" to "screens/claude/sim/approval.ansi",
        "codex" to "screens/codex/sim/approval.ansi",
        "copilot" to "screens/copilot/sim/approval.ansi",
        "grok" to "screens/grok/sim/approval.ansi",
        "hermes" to "screens/hermes/sim/sim-approval.ansi",
        "junie" to "screens/junie/sim/approval.ansi",
        "kiro" to "screens/kiro/sim/approval.ansi",
        "omp" to "screens/omp/sim/approval.ansi",
        "opencode" to "screens/opencode/sim/permission.ansi",
        "pi" to "screens/pi/sim/approval.ansi",
        "vibe" to "screens/vibe/sim/approval.ansi",
    )

    private fun paneFor(agent: String) =
        Pane("p1", "t1", "w", agent, Status.NEEDS_YOU, "", "/work", tabLabel = "worker")

    @Test fun `every agent approval capture is asked or names its drop`() {
        val asked = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        for ((agent, path) in agents) {
            val text = javaClass.getResource("/$path")?.readText() ?: error("missing $path")
            val prompt = detectPrompt(forPhone(text), true, agent)
            val got = prompt?.let { adviceForPrompt("server", paneFor(agent), it) }.orEmpty()
            if (prompt != null && got.isNotEmpty()) asked += agent
            else dropped += "$agent (prompt=${prompt != null}, asked=${got.size})"
        }
        assertTrue("asked: $asked; dropped (step 2 gaps): $dropped", dropped.isEmpty())
    }

    private fun dialog(agent: String, path: String, start: Long = 1000L): AdviceQuestion {
        val text = checkNotNull(javaClass.getResource("/$path")).readText()
        val prompt = checkNotNull(detectPrompt(forPhone(text), true, agent))
        val pane = paneFor(agent).copy(id = "worker", tabId = "t2", terminalId = "term")
        return adviceForPrompt("server", pane, prompt, instance = "feed:$start:1").first()
    }

    @Test fun noticesRoundTrip() {
        val paths = agents.toList() + ("agy" to "screens/agy/captured-2.2.13-live/file-access.txt")
        for ((agent, path) in paths) {
            val q = dialog(agent, path)
            val batch = questionNotice(target, listOf(q), emptySet())
            if (q.permission && !q.boundPermission) {
                assertNull(path, batch)
                continue
            }
            val line = JSONObject(checkNotNull(batch) { path }.notice.lines().last())
            val label = line.getJSONArray("options").getString(0)
            for (version in 1..2) {
                line.put("v", version).put("by", "lead").put("answer", label).put("reason", "One use.")
                val file = "coordinator/" + line.getString("id") + " 1200 " + line
                val reopened = dialog(agent, path)
                assertTrue(path, readQuestionHints(file, listOf(reopened), "lead")[reopened].marks(label))
            }
        }
    }

    @Test fun savedBeforeAndAfterCard() {
        val q = dialog("agy", "screens/agy/captured-2.2.13-live/file-access.txt")
        assertTrue(q.boundPermission)
        val lead = CoordinatorFile(name = "new", previous = "lead", sinceMs = 1500)
        val label = q.options.first()
        for (suffix in listOf("9218b00f222ec119", "ce500d908b787a73")) for (version in 1..2) {
            val id = if (version == 2) "P-$suffix" else suffix.repeat(2)
            val o = JSONObject().put("id", id).put("v", version).put("digest", suffix + "a".repeat(48))
                .put("pane", q.pane.id).put("question", q.heading).put("answer", label)
                .put("reason", "One use.").put("by", "lead")
            fun read(time: Long, current: AdviceQuestion = q, seen: Long? = null) =
                readQuestionHints("coordinator/$id $time $o", listOf(current), "new", coordinator = lead,
                    observed = { _, _ -> seen })[current]
            assertNull(read(1100))
            assertTrue(read(1100, seen = 1000).marks(label))
            assertTrue(read(900, seen = 800).marks(label))
            assertNull(read(1100, seen = 1200))
            o.put("question", q.question)
            assertTrue(read(1100).marks(label))
            assertNull(read(900))
            assertNull(read(1600))
            assertNull(read(1100, q.copy(options = listOf(label, label))))
            assertNull(read(1100, q.copy(openedMs = 1200)))
            o.put("pane", "wrong")
            assertNull(read(1100))
            o.put("pane", q.pane.id).put("question", "Another file?")
            assertNull(read(1100))
        }
    }

    @Test fun queueAndCommandFilesUseTheNoticeIdentity() {
        for (version in 1..2) for (item in listOf(row("q1"), row("q2", "printenv HOME"))) {
            val notice = checkNotNull(requestNotice(target, listOf(item))).notice
            val line = JSONObject(notice.lines().single { it.startsWith("{") })
            val id = line.getString("id")
            val expected = mapOf(id to item.item.digest)
            line.put("v", version).put("by", "lead").put("answer", "no").put("reason", "Skip it.")
            for (time in listOf(800, 1200)) {
                val hint = checkNotNull(parseHints("coordinator/$id $time $line", expected)[id])
                assertTrue(hint.coordinator && !hint.approve)
                assertEquals(time.toLong(), hint.writtenMs)
            }
            line.put("digest", "wrong")
            var invalid: String? = null
            assertTrue(parseHints("coordinator/$id 1200 $line", expected) { invalid = it }.isEmpty())
            assertEquals(id, invalid)
        }
    }

    @Test fun onlyFinishedTurnsOfferRetry() {
        val batch = checkNotNull(requestNotice(target, listOf(row("q1"))))
        val key = batch.keys.single()
        val turns = AdviceTurns()
        turns.sent("server", batch)
        turns.observe("server", batch.keys, listOf(target))
        assertTrue(!turns.ended("server", key))
        turns.observe("server", batch.keys, listOf(target.copy(status = Status.WORKING)))
        turns.observe("server", batch.keys, listOf(target))
        assertTrue(turns.ended("server", key))
        turns.retry("server", key)
        assertTrue(turns.requested("server", key))
        turns.sent("server", batch)
        assertTrue(!turns.requested("server", key))
    }

    @Test fun structuredPermissionsIgnoreFramePaddingAcrossAgents() {
        val checked = mutableListOf<String>()
        val cases = agents.toList() + ("agy" to "screens/agy/derived-2.2.8-subagent-approval/approval.txt")
        for ((agent, path) in cases) {
            val text = checkNotNull(javaClass.getResource("/$path")).readText()
            val prompt = checkNotNull(detectPrompt(forPhone(text), true, agent))
            val frame = prompt.approvalIdentity ?: continue
            if (prompt.parts?.command == null) continue
            val source = paneFor(agent).copy(terminalId = "term")
            fun ask(card: Prompt, seq: Long) =
                adviceForPrompt("server", source.copy(stateChangeSeq = seq), card, instance = "feed:1000:1").firstOrNull()
            val first = ask(prompt, 1) ?: continue
            if (!first.boundPermission) continue
            val padded = prompt.copy(approvalIdentity = frame.lines().joinToString("\n") { "  $it  " })
            val current = checkNotNull(ask(padded, 2))
            assertTrue(agent, first.fits(current))
            assertTrue(agent, first.matches("server", source.id, padded))
            checked += agent
        }
        assertTrue("Expected a structured shell approval, got $checked", "agy" in checked)
    }

    @Test fun openCodeAdviceFollowsTheOpenCommandAcrossRedraws() {
        val source = paneFor("opencode").copy(id = "worker", tabId = "t2", terminalId = "term")
        val words = (1..32).map { "sample-$it" }
        fun prompt(width: Int, sidebar: Boolean, tail: String = "report") = checkNotNull(detectPrompt(
            buildString {
                fun row(text: String, side: String = "") {
                    appendLine(("  ┃  " + text).padEnd(width) + side)
                }
                row("△ Permission required")
                row("")
                val lines = (listOf("$", "echo") + words + tail).chunked(if (sidebar) 6 else 9)
                lines.forEachIndexed { i, line ->
                    row(line.joinToString(" "), if (sidebar && i == 0) "Files" else "")
                }
                row("")
                row("Allow once   Always allow   Reject   ⇆ select  enter confirm")
                if (sidebar) row("", "Changes")
            }, true, "opencode"))
        val first = prompt(134, true)
        val redraw = prompt(108, false)
        fun ask(p: Prompt, seq: Long, instance: String = "feed:1000:1",
                pane: Pane = source) = adviceForPrompt("server", pane.copy(stateChangeSeq = seq), p, instance = instance).single()
        val q = ask(first, 10)
        val file = JSONObject(checkNotNull(questionNotice(target, listOf(q), emptySet())).notice.lines().last())
            .put("v", 1).put("by", "lead").put("answer", "Allow once").put("reason", "Read only.")
        val saved = "coordinator/${q.id} 1200 $file"
        var now = 1000L
        val feed = QuestionsAggregator { now }
        val entry = QuestionSource("server", "Server", true, source)
        feed.update(listOf(entry))
        feed.applyRead(entry, QuestionRead(first, Any()))
        now = 1400L
        assertTrue(feed.changedOnScreen(entry.key, source, redraw))
        assertNull(feed.entry(entry.key)?.target)
        feed.applyRead(entry, QuestionRead(redraw, Any()))
        val updated = checkNotNull(feed.entry(entry.key))
        val current = ask(redraw, 11, "feed:${updated.since}:${updated.generation}")
        assertTrue(readQuestionHints(saved, listOf(current), "lead")[current].marks("Allow once"))
        assertTrue(q.matches("server", "worker", redraw))
        assertEquals(1000L, updated.since)
        assertEquals(q.id, current.id)
        assertEquals(q.digest, current.digest)
        assertTrue(ask(redraw, 11, "shown").matches("server", "worker", first))
        assertTrue(q.fits(ask(first, 12)))
        assertTrue("┃" !in current.question && "Files" !in current.question)
        for (other in listOf(ask(prompt(108, false, "other"), 11), ask(redraw, 11, "feed:1300:2"),
            ask(redraw, 11, pane = source.copy(terminalId = "replacement")),
            ask(redraw, 11, pane = source.copy(agent = "other")))) {
            assertTrue(readQuestionHints(saved, listOf(other), "lead").isEmpty())
        }
        val rejected = mutableListOf<String>()
        assertTrue(readQuestionHints(saved.replace(" 1200 ", " 900 "), listOf(q), "lead",
            failed = { _, _, why -> rejected += why }).isEmpty())
        assertTrue(rejected.single().contains("before"))
        assertTrue(!ask(redraw.copy(topOffScreen = true), 11).boundPermission)
        assertTrue(!ask(redraw.copy(approvalIdentity = "[masked]"), 11).boundPermission)
    }
}
