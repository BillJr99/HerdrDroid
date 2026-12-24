package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.ChatCodec
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3.1: what is known about a finished turn, from results and not from what the agent says. */
class TurnProof231Test {
    private var n = 0
    private fun shell(command: String, out: String?, exit: Int? = null, tests: String? = null, state: ToolState = if ((exit ?: 0) == 0) ToolState.OK else ToolState.ERROR) =
        ToolItem("t${n++}", null, "Bash", "$ " + command.lines().first(), "shell", JSONObject().put("command", command).toString(), null, null, out, state, tests = tests, exit = exit)

    private fun one(command: String, out: String?, exit: Int? = null, tests: String? = null) = TurnProof.tests(listOf(shell(command, out, exit, tests))).single()

    @Test fun everyKnownSummaryIsRead() {
        for ((command, out, want) in listOf(
            Triple("pytest -q", "..\n5 passed, 1 skipped in 0.10s", "5 passed"),
            Triple("pytest", "=== 2 failed, 3 passed, 1 error in 1.2s ===", "3 failed, 3 passed"),
            Triple("python3 -I tools/changes/test_changes.py", "....\nRan 18 tests in 7.2s\n\nOK (skipped=2)", "16 passed"),
            Triple("python3 -m unittest", "Ran 5 tests in 0.1s\n\nFAILED (failures=1, errors=1)", "2 failed, 3 passed"),
            Triple("cargo test", "test result: ok. 3 passed; 0 failed; 1 ignored\ntest result: FAILED. 4 passed; 2 failed; 0 ignored", "2 failed, 7 passed"),
            Triple("cargo nextest run", "     Summary [   0.1s] 5 tests run: 4 passed, 1 failed, 0 skipped", "1 failed, 4 passed"),
            Triple("npm test", "Test Suites: 1 failed, 1 total\nTests:       2 passed, 2 total", "2 passed, but the run failed"),
            Triple("npx vitest run", "\u001B[2m Test Files \u001B[22m 1 passed (1)\n      Tests  4 passed (4)", "4 passed"),
            Triple("yarn test", "  12 passing (1s)\n  1 failing", "1 failed, 12 passed"),
            Triple("./gradlew :app:testDebugUnitTest", "7 tests completed, 1 failed\nBUILD FAILED in 1s", "1 failed, 6 passed"),
            Triple("./gradlew test", "BUILD SUCCESSFUL in 1s", "passed"),
            Triple("mvn -q verify", "[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 0.1 s\n[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 1\n[INFO] BUILD SUCCESS", "4 passed"),
            Triple("dotnet test", "Passed!  - Failed:     0, Passed:     5, Skipped:     0, Total:     5", "5 passed"),
            Triple("ctest", "80% tests passed, 1 tests failed out of 5", "1 failed, 4 passed"),
            Triple("bundle exec rspec", "5 examples, 1 failure, 1 pending", "1 failed, 3 passed"),
            Triple("vendor/bin/phpunit", "Tests: 5, Assertions: 9, Failures: 1, Skipped: 1.", "1 failed, 3 passed"),
            Triple("vendor/bin/phpunit", "OK (5 tests, 9 assertions)", "5 passed"),
            Triple("node --test", "\u2139 pass 3\n\u2139 fail 0", "3 passed"),
            Triple("go test ./...", "ok  \tpkg\t0.1s\n--- FAIL: TestX (0.00s)\nFAIL\tother\t0.2s", "failed"),
        )) assertEquals("$command: $out", want, one(command, out).result)
    }

    /** 2.3.2: such a line is no summary. It threw, off the screen's own thread, and the app closed each time the chat opened. */
    @Test fun aCountTooBigToBeOneIsNotRead() {
        val big = "99999999999"
        for ((command, out, want) in listOf(
            Triple("pytest", "$big passed in 1s", "result not seen"),
            Triple("python3 -m unittest", "Ran $big tests in 1s\n\nOK", "result not seen"),
            Triple("python3 -m unittest", "Ran 5 tests in 1s\n\nFAILED (failures=$big)", "result not seen"),
            Triple("cargo test", "test result: ok. $big passed; 0 failed", "result not seen"),
            Triple("cargo nextest run", "Summary [ 0.1s] 5 tests run: $big passed", "result not seen"),
            Triple("npm test", "Tests: $big passed, $big total", "result not seen"),
            Triple("yarn test", "$big passing (1s)", "result not seen"),
            Triple("npx playwright test", "$big failed", "result not seen"),
            Triple("./gradlew test", "$big tests completed, 1 failed\nBUILD FAILED in 1s", "failed"),
            Triple("mvn verify", "Tests run: $big, Failures: 0, Errors: 0, Skipped: 0", "result not seen"),
            Triple("dotnet test", "Passed!  - Failed:     0, Passed:     $big, Skipped:     0", "result not seen"),
            Triple("ctest", "80% tests passed, 1 tests failed out of $big", "result not seen"),
            Triple("rspec", "$big examples, 1 failure", "result not seen"),
            Triple("phpunit", "Tests: 5, Assertions: 9, Failures: $big.", "result not seen"),
            Triple("phpunit", "OK ($big tests, 9 assertions)", "result not seen"),
            Triple("node --test", "# pass $big\n# fail 0", "result not seen"),
        )) assertEquals("$command: $out", want, one(command, out).result)
    }

    @Test fun aCommandIsATestRunByItsOwnWords() {
        for (c in listOf("cd app && pytest", "CI=1 timeout 60 npm run test:unit", "uv run pytest -q 2>&1 | tail -5", "docker run --rm img sh -c 'cargo test'", "just test",
            "make -j4 check", "./run_tests.sh", "bash tools/test-all.sh", "RUSTFLAGS=\"-D warnings\" cargo +nightly test", ".venv/bin/python -m pytest", "set -e\ngo test ./...")) {
            assertNotNull(c, TestCommands.find(c))
        }
        for (c in listOf("echo 'pytest && ok'", "git commit -m \"Fix; pytest passes\"", "grep pytest log", "cat test_a.py", "cargo test --no-run", "pytest --collect-only", "ls tests",
            "cat > run.sh <<'EOF'\npytest\nEOF", "./gradlew assembleAndroidTest", "gradle build", "mvn package -DskipTests", "make checkout", "./latest.sh", "pip install pytest")) {
            assertNull(c, TestCommands.find(c))
        }
    }

    @Test fun anExitStatusCountsOnlyWhereItIsTheTestsOwn() {
        assertEquals("passed (exit status 0)", one("make test", "fine", 0).result)
        assertEquals("failed (exit status 2)", one("cd a && make test", "", 2).result)
        assertEquals("5 passed, but the run failed (exit status 1)", one("pytest --cov-fail-under=90", "5 passed in 1s", 1).result)
        for (c in listOf("make test | tail -3", "make test; echo done", "make test || true", "ssh host 'npm test'")) assertEquals(c, "result not seen", one(c, "", 0).result)
        assertEquals("result not seen", one("make test", "fine").result)
    }

    @Test fun wordsOfTheCommandAndOfTheAgentAreNoResult() {
        assertEquals("result not seen", one("pytest > log; echo '5 passed in 1s'\n5 passed in 1s", "5 passed in 1s").result)
        val turn = TurnProof.turns(listOf(UserItem("u", "go"), shell("ls", "a"), TextItem("a", "All 5 tests passed in 1s.")), emptyMap(), true).single()
        assertEquals("No test run seen", TurnProof.testLine(turn.tests))
    }

    @Test fun theEndOfALongOutputIsUsedAndTheCutLineIsNot() {
        val out = "x\n12 passed in 1\n… (900 more characters)"
        assertEquals("1 failed, 12 passed", one("pytest", out, tests = "1 failed, 12 passed in 1.5s").result)
        assertEquals("result not seen", one("pytest", out, tests = "").result)
    }

    @Test fun onlyTheLastRunOfACommandCounts() {
        val runs = TurnProof.tests(listOf(shell("pytest", "1 failed in 1s", 1), shell("npm test", null, state = ToolState.RUNNING), shell("make test", "", 2), shell("cd x && pytest", "3 passed in 1s", 0)))
        assertEquals(listOf("npm test" to null, "make test" to false, "pytest" to true), runs.map { it.command to it.ok })
        assertEquals("Tests: 3 passed (1 other run failed)", TurnProof.testLine(runs))
    }

    @Test fun aTurnRunsFromAMessageToTheNextOne() {
        val items = listOf<Item>(shell("ls", ""), UserItem("u1", "a"), shell("ls", ""), TextItem("a1", "done"), UserItem("u2", "b"), TextItem("a2", "hi"),
            UserItem("u3", "c"), shell("ls", ""), TextItem("a3", "done"))
        val times = mapOf("u1" to 10L, "u2" to 20L)
        val t = TurnProof.turns(items, times, true)
        assertEquals(listOf(Turn("t0", null, 10, false, emptyList()), Turn("a1", 10, 20, false, emptyList()), Turn("a3", null, null, true, emptyList())), t)
        assertEquals("the last one still runs", 2, TurnProof.turns(items, times, false).size)
        assertEquals(3, TurnProof.turns(items.dropLast(1) + TextItem("a3", "done", ends = true), times, false).size)
    }

    @Test fun gitFactsAreSaidAsFarAsTheyAreKnown() {
        fun line(json: String) = TurnProof.git("""{"ok":true,"root":"/w",$json}""").let { TurnProof.commitLine(it) to TurnProof.fileLine(it) }
        val a = """{"id":"a","subject":"s","pushed":true}"""
        val b = """{"id":"b","subject":"s","pushed":false}"""
        assertEquals("1 commit, pushed" to "nothing left uncommitted", line(""""commits":[$a],"remote":"known","files":0"""))
        assertEquals("2 commits, 1 not pushed" to "1 file not committed", line(""""commits":[$a,$b],"remote":"known","files":1"""))
        assertEquals("1 commit, not pushed" to null, line(""""commits":[$b],"remote":"known""""))
        assertEquals("1 commit, no remote to push to" to null, line(""""commits":[$b],"remote":"none""""))
        assertEquals("1 commit, not known if pushed" to null, line(""""commits":[$b],"remote":"unknown""""))
        assertEquals("1+ commits, not pushed" to "3+ files not committed", line(""""commits":[$b],"remote":"known","more":true,"files":3,"files_more":true"""))
        assertEquals("No commits" to null, line(""""commits":[],"remote":"known""""))
        assertEquals("Commits not known" to null, line(""""why":"no log""""))
    }

    @Test fun theLogsStatusAndTestLinesSurviveTheKeptChat() {
        val raw = listOf(JSONObject("""{"k":"a","t":"tool","id":"1","name":"Bash","title":"$ pytest","kind":"shell","state":"run"}"""),
            JSONObject("""{"k":"b","t":"result","ref":"1","out":"x","err":true,"exit":1,"tests":"1 failed in 1s"}"""))
        val item = Transcript.merge(emptyList(), raw, true).single() as ToolItem
        assertEquals(1 to "1 failed in 1s", item.exit to item.tests)
        assertEquals(item, Transcript.merge(emptyList(), listOf(ChatCodec.toJson(item)!!), true).single())
        assertEquals("a call sent again keeps them", item, Transcript.merge(listOf(item), raw.take(1), false).single())
    }
}
