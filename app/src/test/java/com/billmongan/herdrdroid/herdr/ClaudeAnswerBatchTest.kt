package com.billmongan.herdrdroid.herdr

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** The real batch runs against a recorded dialog. Only Herdr and the clock are simulated. */
class ClaudeAnswerBatchTest {
    private val screen = requireNotNull(javaClass.getResource(
        "/screens/claude/captured-2.1.332-ask2-multiselect/tab1-134.visible.txt")).readText()
        .replace("☐ Checks", "\u001b[48;2;177;185;249m☐ Checks\u001b[0m")
    private val pane = JSONObject("""{"pane_id":"p","agent":"claude","terminal_id":1,"scroll":{"offset_from_bottom":0}}""")

    private fun run(delay: Int, change: String = ""): JSONObject {
        val plan = JSONObject("""{"ticks":{"1":true,"2":true,"3":true},"next":true,"tab":0,"count":2}""")
        val proc = ProcessBuilder(System.getenv("HERDRDROID_TEST_PYTHON") ?: "python3", "-", "fake", "p",
            cardOccupantDigest(pane), sha256Hex(screen.toByteArray()), plan.toString(), screen, pane.toString(),
            delay.toString(), change).redirectErrorStream(true).start()
        proc.outputStream.bufferedWriter().use { it.write(fake + "\n" + CLAUDE_ANSWER_BATCH) }
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals(out, 0, proc.waitFor())
        assertEquals("Expected one batch receipt", 1, out.lineSequence().count { it.startsWith(CLAUDE_BATCH_MARK) })
        return JSONObject(out.substringAfterLast(CLAUDE_BATCH_MARK))
    }

    @Test fun threeTicksAndNextWithSlowRedraws() {
        for (ms in listOf(50, 150, 300)) {
            val result = run(ms)
            timing("checks", ms, result)
            assertTrue(result.toString(), result.getBoolean("ok"))
            assertEquals("[1,2,3]", result.getJSONArray("proof").toString())
            assertEquals(9, result.getInt("keys")) // 3 spaces, 5 down arrows, Enter
            assertTrue(result.getLong("herdrMs") > 0)
            // Allow one guard read and one batch at 300 ms each, plus the collection window.
            val total = result.getLong("elapsedMs") + 2 * 300 + 120
            val ceiling = when (ms) { 50 -> 2000; 150 -> 2700; else -> 4000 }
            assertTrue("Checks and Next took $total ms at $ms ms redraw", total < ceiling)
        }
    }

    @Test fun noKeyAfterQuestionOrOccupantChanges() {
        for (mode in listOf("question", "occupant", "stuck")) {
            val result = run(100, mode)
            assertFalse(result.toString(), result.getBoolean("ok"))
            assertEquals(1, result.getInt("keys"))
            assertEquals(1, result.getInt("row"))
        }
    }

    private fun timing(action: String, delay: Int, result: JSONObject) {
        println("BATCH action=$action delay=$delay keys=${result.getInt("keys")} " +
            "herdrMs=${result.getLong("herdrMs")} elapsedMs=${result.getLong("elapsedMs")}")
    }

    private fun capture(name: String) =
        requireNotNull(javaClass.getResource("/captures/hd2219/$name.visible.ansi")).readText()

    private fun recorded(plan: String, delay: Int, initial: String, vararg frames: Pair<String, String>): JSONObject {
        val steps = org.json.JSONArray()
        for ((key, frame) in frames) steps.put(org.json.JSONArray().put(key).put(frame))
        val proc = ProcessBuilder(System.getenv("HERDRDROID_TEST_PYTHON") ?: "python3", "-", "fake", "p",
            cardOccupantDigest(pane), sha256Hex(initial.toByteArray()), plan, initial, pane.toString(),
            delay.toString(), steps.toString()).redirectErrorStream(true).start()
        proc.outputStream.bufferedWriter().use { it.write(playback + "\n" + CLAUDE_ANSWER_BATCH) }
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals(out, 0, proc.waitFor())
        assertEquals("Expected one batch receipt", 1, out.lineSequence().count { it.startsWith(CLAUDE_BATCH_MARK) })
        return JSONObject(out.substringAfterLast(CLAUDE_BATCH_MARK))
    }

    @Test fun recordedQuestionVisits() {
        fun q8(part: String) = capture("claude-other/q8-$part")
        fun q3(part: String) = capture("claude-ask/q3-$part")
        val single = recorded("""{"ticks":{},"tab":0,"count":2,"pick":1}""", 50, q8("t1"), "enter" to q8("t2-a"))
        assertTrue(single.toString(), single.getBoolean("ok"))
        val typed = recorded("""{"ticks":{},"tab":0,"count":2,"text":"Internal testers only"}""", 50,
            q8("t1-field"), "Internal testers only" to q8("t1-typed"), "enter" to q8("t2-a"))
        assertTrue(typed.toString(), typed.getBoolean("ok"))
        val ticks = recorded("""{"ticks":{"2":true},"tab":2,"count":3}""", 50, q3("t3-60"),
            "down" to q3("t3-down-60"), "space" to q3("t3-space2-60"))
        assertTrue(ticks.toString(), ticks.getBoolean("ok"))
        val unchanged = recorded("""{"ticks":{"2":true},"tab":2,"count":3}""", 50, q3("t3-space2-60"))
        assertTrue(unchanged.getBoolean("ok"))
        assertEquals(0, unchanged.getInt("keys"))
        for (ms in listOf(50, 150, 300)) {
            val submit = recorded("""{"ticks":{},"tab":2,"count":2,"submit":true}""", ms, q8("submit"),
                "enter" to q8("after-done"))
            timing("submit", ms, submit)
            assertTrue(submit.toString(), submit.getBoolean("ok"))
            assertEquals(1, submit.getInt("keys"))
            val total = submit.getLong("elapsedMs") + 2 * 300 + 100
            assertTrue("Submit took $total ms at $ms ms redraw", total < 2000)
        }
    }

    @Test fun reviewReceiptMustMatchEveryAnswerAndBeNew() {
        val before = capture("claude-other/q8-submit")
        val after = capture("claude-other/q8-after-done")
        val review = checkNotNull(detectPrompt(before, blocked = true, agent = "claude"))
        val plan = """{"ticks":{},"tab":2,"count":2,"submit":true}"""
        val sent = recorded(plan, 50, before, "enter" to after)
        assertTrue(claudeBatchReceipt(sent, review, true)!!.ok)
        val other = after.replace("Speed first", "Quality first")
        assertNotEquals(after, other)
        assertFalse(claudeBatchReceipt(sent.put("viewport", other), review, true)!!.ok)
        val stale = recorded(plan, 50, after + "\n" + before, "enter" to after)
        assertFalse(claudeBatchReceipt(stale, review, true)!!.ok)
    }

    private fun compactPlan(): JSONObject {
        val capture = requireNotNull(javaClass.getResource("/captures/hd2219/compact-answer/c3.json")).readText()
        return JSONObject().put("ask", JSONObject(capture).getJSONArray("questions"))
            .put("count", 2).put("tab", 0).put("ticks", JSONObject("""{"2":true}"""))
    }

    @Test fun hiddenChoiceAppearsBeforeItsOnlyToggleAndEveryReadChecksTheAsk() {
        fun f(part: String) = capture("compact-answer/f1-$part")
        val plan = compactPlan()
        val frames = arrayOf("down" to f("at2"), "space" to f("at2-toggled"))
        val sent = recorded(plan.toString(), 100, f("0"), *frames)
        assertTrue(sent.toString(), sent.getBoolean("ok"))
        assertEquals("[2]", sent.getJSONArray("proof").toString())
        assertEquals(2, sent.getInt("keys"))
        val changed = recorded(plan.toString(), 50, f("0"),
            "down" to f("at2").replace("Plan 1.2", "Other plan"))
        assertFalse(changed.getBoolean("ok"))
        assertEquals(1, changed.getInt("keys"))
        val moved = recorded(plan.put("before", JSONObject("""{"2":true}""")).toString(), 50, f("0"), *frames)
        assertFalse(moved.getBoolean("ok"))
        assertEquals(1, moved.getInt("keys"))
        val next = recorded(compactPlan().put("ticks", JSONObject()).put("next", true).toString(), 50,
            f("next"), "enter" to capture("compact-answer/f2-0"))
        assertTrue(next.toString(), next.getBoolean("ok"))
        val wrong = recorded(compactPlan().put("ticks", JSONObject()).put("next", true).toString(), 50,
            f("next"), "enter" to capture("compact-answer/f2-0").replace("P1 ✔", "Other ✔"))
        assertFalse(wrong.getBoolean("ok"))
    }

    @Test fun hiddenTabBarNeedsUniqueQuestionAndMatchingVisibleRows() {
        val ask = requireNotNull(javaClass.getResource("/captures/hd2219/compact-answer/c2.json")).readText()
        val plan = compactPlan().put("ask", JSONObject(ask).getJSONArray("questions"))
            .put("tab", 1).put("ticks", JSONObject("""{"1":true}"""))
        val selected = capture("compact-answer/m-t2-at1-toggled")
        val result = recorded(plan.toString(), 50, selected)
        assertTrue(result.toString(), result.getBoolean("ok"))
        assertEquals(0, result.getInt("keys"))
        val questions = plan.getJSONArray("ask")
        questions.put(0, questions.getJSONObject(1))
        assertFalse(recorded(plan.toString(), 50, selected).getBoolean("ok"))
    }

    /** Geometry emulations from the f1 capture, with two description lines per option. */
    @Test fun compactTimingsIncludeTwoRoundTripsAndCheckTheNextTab() {
        for ((width, height) in listOf(80 to 24, 120 to 40, 50 to 30)) {
            val plan = compactPlan().put("ticks", JSONObject("""{"1":true,"2":true,"3":true}""")).put("next", true)
            val first = plan.getJSONArray("ask").getJSONObject(0)
            val labels = first.getJSONArray("options")
            val description = labels.getJSONObject(0).getString("description").chunked(width-11).take(2)
            fun draw(focus: Int, ticks: Int): String {
                val visible = if (width == 120) 1..5 else maxOf(1, minOf(5, focus)-1)..minOf(5, focus)
                val rows = mutableListOf("─".repeat(width),
                    "  Ask  \u001b[7mP1" + (if (ticks > 0) " ✔" else "") + "\u001b[0m   P2   Submit", "")
                rows += first.getString("question").chunked(width-2).map { "  $it" }
                if (visible.first > 1) rows += "    ↑ ${visible.first-1} more"
                for (i in visible) {
                    val label = if (i == 5) "Type something else" else labels.getJSONObject(i-1).getString("label")
                    rows += (if (focus == i) "  ❯ " else "    ") + "$i. " + (if (i <= ticks) "[✔] " else "[ ] ") + label
                    if (i != 5) rows += description.map { "           $it" }
                }
                if (visible.last < 5) rows += "    ↓ ${5-visible.last} more"
                rows += if (focus == 6) "  ❯    Next" else "       Next"
                rows += ""
                rows += "  space to toggle · esc to cancel"
                require(rows.size <= height && rows.all { stripAnsi(it).length <= width })
                return (List(height-rows.size) { "" } + rows).joinToString("\n")
            }
            val out = recorded(plan.toString(), 50, draw(1, 0), "space" to draw(1, 1),
                "down" to draw(2, 1), "space" to draw(2, 2), "down" to draw(3, 2),
                "space" to draw(3, 3), "down" to draw(4, 3), "down" to draw(5, 3),
                "down" to draw(6, 3), "enter" to capture("compact-answer/f2-0"))
            timing("checks-${width}x$height", 50, out)
            assertTrue(out.toString(), out.getBoolean("ok"))
            assertEquals(9, out.getInt("keys"))
            assertEquals("[1,2,3]", out.getJSONArray("proof").toString())
            assertTrue(out.getLong("elapsedMs") + 2*300 <= 4000)
        }
    }

    private val playback = """
        import json, subprocess, sys, time
        frame, record, delay, steps = sys.argv[6:]
        steps = json.loads(steps)
        clock, due = 0, None
        def advance(seconds):
            global clock
            clock += seconds
        time.sleep = advance
        time.monotonic = lambda: clock
        def fake(args, **kw):
            global due, frame
            advance(.01)
            if args[2] == 'get':
                return json.dumps({'result':{'pane':json.loads(record)}}).encode()
            if args[2] in ('send-text', 'send-keys'):
                assert len(args) == 5 and due is None and args[4] == steps[0][0]
                due = clock + int(delay)/1000
                return b''
            assert args[2] == 'read'
            if due is not None and clock >= due:
                frame, due = steps.pop(0)[1], None
            return frame.encode()
        subprocess.check_output = fake
    """.trimIndent()

    private val fake = """
        import json, re, subprocess, sys, time
        initial, record, delay, change = sys.argv[6:]
        clock = 0
        focus, ticks, advanced = 1, set(), False
        pending, due, presses = None, 0, 0
        def advance(seconds):
            global clock
            clock += seconds
        time.sleep = advance
        time.monotonic = lambda: clock
        def fake(args, **kw):
            global focus, pending, due, advanced, presses
            advance(.01)
            name = args[2]
            if name == 'get':
                p = json.loads(record)
                if presses and change == 'occupant': p['terminal_id'] += 1
                return json.dumps({'result':{'pane':p}}).encode()
            if name == 'send-keys':
                assert len(args) == 5 and not pending
                pending, due = args[4], clock + int(delay)/1000
                presses += 1
                return b''
            assert name == 'read'
            if pending and clock >= due and change != 'stuck':
                if pending == 'down': focus += 1
                elif pending == 'space': ticks.symmetric_difference_update([focus])
                elif pending == 'enter': advanced = True
                else: raise AssertionError(pending)
                pending = None
            frame = initial.replace('❯ 1.', '  1.')
            if presses and change == 'question': frame = frame.replace('Which checks', 'Which tasks')
            if ticks: frame = frame.replace('☐ Checks', '☒ Checks')
            if advanced:
                frame = frame.split('Which checks')[0].replace('\x1b[48;2;177;185;249m','').replace('☐ Owner','\x1b[48;2;177;185;249m☐ Owner\x1b[0m')
                frame += 'Who owns it?\n\n❯ 1. Owner\n  2. Other\n  3. Type something.\n' + initial.split('Next\n')[1].replace('6.', '4.')
            else:
                for i in ticks: frame = frame.replace(str(i)+'. [ ]',str(i)+'. [✔]')
                if focus == 6: frame = frame.replace('     Next', '❯    Next')
                else: frame = frame.replace('  '+str(focus)+'. [', '❯ '+str(focus)+'. [')
            return frame.encode()
        subprocess.check_output = fake
    """.trimIndent()
}
