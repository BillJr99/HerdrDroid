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
        return JSONObject(out.substringAfterLast(CLAUDE_BATCH_MARK))
    }

    @Test fun threeTicksAndNextWithSlowRedraws() {
        for (ms in listOf(50, 150, 300)) {
            val result = run(ms)
            assertTrue(result.toString(), result.getBoolean("ok"))
            assertEquals("[1,2,3]", result.getJSONArray("proof").toString())
            assertEquals(9, result.getInt("keys")) // 3 spaces, 5 down arrows, Enter
            assertTrue(result.getLong("herdrMs") > 0)
            if (ms == 50) assertTrue(result.getLong("elapsedMs") + 300 < 2000)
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
