package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.ActivityRow
import com.billmongan.herdrdroid.transcript.DiffData
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.transcript.rowsOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04): "for the background shells and subagents list show the command of each shell and let
 * me click on them to see a terminal output view of them and same for subagents let me click and see their
 * transcript when possible". The phone's side, from the sanitized fixtures in /bg-tasks-2215 (work.json is what
 * the computer's __work__ returns for them; subagent-items.json is what its reader makes of subagent.jsonl, checked
 * against the reader in tools/transcript-tests/test_bg_task_viewer.py).
 */
class BgTaskViewer2215Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/bg-tasks-2215/$name")) { name }.readText()

    // ---- Command extraction: the work list --------------------------------------------------------------------

    @Test fun workListCarriesEachTasksWholeCommandAndHowItEnded() {
        val w = parseWork(res("work.json"))
        val t = w.tasks.associateBy { it.id }
        assertEquals("./gradlew --no-daemon testDebugUnitTest --tests 'com.example.FooTest' 2>&1 | tail -50", t.getValue("b1abc2def").command)
        assertEquals("completed", t.getValue("b1abc2def").status)
        assertEquals(0, t.getValue("b1abc2def").exit)
        assertEquals("failed", t.getValue("b2secret9").status)
        assertEquals(7, t.getValue("b2secret9").exit)
        assertTrue(t.getValue("b3running1").running)
        assertNull(t.getValue("b3running1").status)
        assertNull(t.getValue("b3running1").exit)
    }

    @Test fun aShellRowShowsTheCommandClaudeRunsAndOpensItsOutput() {
        val w = parseWork(res("work.json"))
        val shell = w.procs.first { it.pid == 4242 }
        val child = w.procs.first { it.pid == 4243 }
        assertEquals("while true; do date; sleep 5; done", shellRowCommand(shell))
        assertEquals("/tmp/claude-1000/-home-dev-proj/5f0c1e2a-0000-4000-8000-00000000beef/tasks/b3running1.output", shellOutputFile(shell))
        // A child of the shell is a plain process: its command line, and no output view.
        assertEquals("sleep 5", shellRowCommand(child))
        assertNull(shellOutputFile(child))
        // An output path outside Claude's task folders is never offered.
        assertNull(shellOutputFile(shell.copy(output = "/home/dev/.ssh/id_ed25519")))
    }

    @Test fun olderWorkListsWithoutTheNewFieldsStillParse() {
        val old = """{"ok":true,"active_procs":[{"pid":1,"ppid":0,"depth":0,"cmd":"x","name":"x","age":1,"cpu":0,"rss":1}],
            "subagents":[],"tasks":[{"id":"b1","file":"/tmp/claude-1/p/s/tasks/b1.output","title":"t","updated":1,"running":false,"kb":0}]}"""
        val w = parseWork(old)
        assertNull(w.tasks.single().command)
        assertNull(w.tasks.single().status)
        assertNull(w.procs.single().output)
        assertEquals("finished", taskStateText(w.tasks.single()))
    }

    @Test fun taskStateWords() {
        val base = TaskInfo("b", "/tmp/claude-1/p/s/tasks/b.output", "t", 0, running = false, kb = 0)
        assertEquals("running", taskStateText(base.copy(running = true, status = "completed", exit = 3)))
        assertEquals("finished · exit 0", taskStateText(base.copy(status = "completed", exit = 0)))
        assertEquals("failed · exit 144", taskStateText(base.copy(status = "failed", exit = 144)))
        assertEquals("stopped", taskStateText(base.copy(status = "killed")))
        assertEquals("finished", taskStateText(base))
        assertTrue(taskEndedBadly(base.copy(status = "failed", exit = 144)))
        assertTrue(taskEndedBadly(base.copy(status = "completed", exit = 2)))
        assertFalse(taskEndedBadly(base.copy(status = "completed", exit = 0)))
        assertFalse(taskEndedBadly(base.copy(running = true, status = "failed")))
    }

    // ---- Path resolution ---------------------------------------------------------------------------------------

    @Test fun onlyClaudeTaskOutputFilesAreRead() {
        assertTrue(isClaudeTaskOutput("/tmp/claude-1000/-home-dev-proj/5f0c1e2a-0000-4000-8000-00000000beef/tasks/b3running1.output"))
        for (bad in listOf(
            null, "", "/etc/passwd",
            "/tmp/claude-1000/-home-dev-proj/sid/tasks/../../../../etc/x.output",
            "/tmp/claude-1000/-home-dev-proj/sid/tasks/./b1.output",
            "/tmp/claude-1000/-home-dev-proj/sid/b1.output",
            "/tmp/claude-1000/-home-dev-proj/sid/tasks/b1.output.txt",
            "/tmp/claude-x/-home-dev-proj/sid/tasks/b1.output",
            "/home/dev/.claude/projects/p/s/subagents/agent-a1.jsonl",
        )) assertFalse(bad.toString(), isClaudeTaskOutput(bad))
    }

    @Test fun onlyClaudeSubagentLogsAreReadAsTranscripts() {
        assertTrue(isClaudeSubagentLog("/home/dev/.claude/projects/-home-dev-proj/5f0c1e2a-0000-4000-8000-00000000beef/subagents/agent-a0f1e2d3c4b5a6978.jsonl"))
        for (bad in listOf(
            null, "/home/dev/.claude/projects/-home-dev-proj/sid.jsonl",
            "/home/dev/.claude/projects/p/s/subagents/../../../../../etc/agent-x.jsonl",
            "/home/dev/.claude/projects/p/s/subagents/notes.jsonl",
            "/home/dev/.codex/sessions/agent-a.jsonl",
            "/tmp/claude-1000/p/s/tasks/a1.output",
        )) assertFalse(bad.toString(), isClaudeSubagentLog(bad))
    }

    // ---- The fallback ------------------------------------------------------------------------------------------

    @Test fun transcriptFallbackForOtherAgentsAndMissingLogs() {
        val log = "/home/dev/.claude/projects/p/s/subagents/agent-a1.jsonl"
        assertNull(subagentTranscriptUnavailable("claude", "Claude", log))
        assertEquals("Transcript not available for Antigravity.", subagentTranscriptUnavailable("agy", "Antigravity", null))
        assertEquals("Transcript not available for codex.\n\nStatus: running", subagentTranscriptUnavailable("codex", null, log, "Status: running"))
        assertEquals("Transcript not available for Claude.", subagentTranscriptUnavailable("claude", "Claude", "/etc/passwd"))
        assertEquals("Transcript not available for this agent.", subagentTranscriptUnavailable(null, null, null))
    }

    // ---- Redaction ---------------------------------------------------------------------------------------------

    @Test fun commonSecretPatternsAreMasked() {
        val sk = "sk-" + "proj-abcd1234efgh"
        val ghp = "ghp_" + "abcdefghijklmnopqr"
        val akia = "AKIA" + "ABCDEFGHIJKLMNOP"
        val xox = "xoxb-" + "1234-abcdefgh"
        val text = "export OPENAI_API_KEY=$sk\nremote token $ghp\naws $akia\nslack $xox\nAuthorization: Bearer tok.abc-12345\n" +
            "password=\"two words\"\nhttps://u:pw@host.test/x\n"
        val out = redactSecrets(text)
        for (secret in listOf(sk, "abcd1234efgh", ghp, akia, xox, "tok.abc-12345", "two words", "u:pw@")) assertFalse(secret, secret in out)
        assertTrue(out, "OPENAI_API_KEY=•••" in out)
        assertTrue(out, "Bearer •••" in out)
    }

    @Test fun quotedJsonKeysAndSplitTokensAreMasked() {
        val out = redactSecrets("{\"password\": \"hunter2\", \"api_key\":\"abc123x\"}")
        assertFalse(out, "hunter2" in out || "abc123x" in out)
        // Each half alone matches nothing; the joined window text (what the view masks) does.
        val tok = "ghp_" + "abcdefghijklmnopqr"
        val w = OutputWindow().append(0, "x " + tok.take(8), 10).append(10, tok.drop(8) + "\n", 30)
        assertFalse(redactSecrets(w.text), tok in redactSecrets(w.text))
    }

    @Test fun maskingIsFastOnLongTokens() {
        val rnd = java.util.Random(1)
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_."
        val blob = String(CharArray(TASK_OUTPUT_CAP) { chars[rnd.nextInt(chars.length)] })
        val t0 = System.nanoTime()
        redactSecrets(blob)
        redactSecrets("a.b-".repeat(65536))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test fun ordinaryOutputIsLeftAlone() {
        val text = "commit 0123456789abcdef0123456789abcdef01234567\ninput_tokens=1234 output_tokens: 56\ntask-runner disk-usage\n" +
            "BUILD SUCCESSFUL in 41s\napi_key: •••\n"
        assertEquals(text, redactSecrets(text))
    }

    // ---- Follow-ups (review r2, codex final review P1 2-4); every value is a made-up placeholder -----------------

    private val pemBegin = "-----BEGIN " + "RSA PRIVATE KEY-----"
    private val pemEnd = "-----END " + "RSA PRIVATE KEY-----"
    private val pemBody = listOf("FAKEKEYLINEONEaaaaaaaaaaaaaaaaaaaa", "FAKEKEYLINETWObbbbbbbbbbbbbbbbbbbb", "FAKEKEYLINETHREEcccccc==")

    @Test fun passwordStyleKeysDigitValuesAndPunctuationInValuesAreMasked() {
        val cases = mapOf(
            "pass=fakepw1" to "pass=•••", "DB_PASS=fakepw2" to "DB_PASS=•••", "pwd=fakepw3" to "pwd=•••",
            "MYSQL_PWD=fakepw4" to "MYSQL_PWD=•••", "passwd: fakepw5" to "passwd: •••", "dbPass=fakepw6" to "dbPass=•••",
            "DB_PASSWORD=123456" to "DB_PASSWORD=•••", "secret=424242" to "secret=•••", "token: 98765" to "token: •••",
            "{\"password\": 1234, \"x\": 1}" to "{\"password\": •••, \"x\": 1}", "password='777'" to "password=•••",
            "password=fake,pw;x&y" to "password=•••", "api_key=ab&cd" to "api_key=•••", "client_secret=1,2;3" to "client_secret=•••",
            "https://h.test/cb?token=fakeq&user=dev" to "https://h.test/cb?token=•••&user=dev",
        )
        for ((line, want) in cases) assertEquals(line, want, redactSecrets(line))
    }

    @Test fun ordinaryOutputAndProseAreNotMasked() {
        for (line in listOf("input_tokens=1234", "max_tokens: 4096", "Total tokens: 51,234", "token_count=5", "maxTokens=200",
                "PASS: 12", "# PASS:  3", "pass: 3", "bypass=1", "compass: north", "Tests passed: 12",
                "PWD=/srv/app/proj", "OLDPWD=/tmp", "passing tests: 4", "the password is required",
                "Password:", "git sha 0123456789abcdef", "a, b; c & d")) {
            assertEquals(line, line, redactSecrets(line))
        }
    }

    @Test fun otherAuthSchemesCookieHeadersAndPassSuffixKeysAreMasked() {
        val cases = mapOf(
            "Authorization: Basic ZmFrZTpmYWtl" to "Authorization: Basic •••",
            "Authorization: Token fake9a8b7c6d5e" to "Authorization: Token •••",
            "-H 'Authorization: FAKEFAKEFAKEFAKE1234'" to "-H 'Authorization: •••'",
            "Cookie: _ga=1; SID=fakesid1; HSID=fakesid2" to "Cookie: •••",
            "Set-Cookie: sid=fakesid3; Path=/; HttpOnly\nnext" to "Set-Cookie: •••\nnext",
            "curl -H \"Cookie: a=fakec1; b=fakec2\" x" to "curl -H \"Cookie: •••",
            "Cookie: a=\"fakeq\"; b=1" to "Cookie: •••",
            "PGPASS=fakepg1" to "PGPASS=•••", "DBPASS=fakepg2" to "DBPASS=•••", "OLDPWD=fakepw" to "OLDPWD=•••",
        )
        for ((line, want) in cases) assertEquals(line, want, redactSecrets(line))
        for (line in listOf("Authorization: required for this step", "OLDPWD=/srv/old", "trespass=0", "Bearer of good news")) {
            assertEquals(line, line, redactSecrets(line))
        }
    }

    @Test fun onlyTheWorkingFolderKeysMayShowAPathAndAPasscodeIsMasked() {
        val cases = listOf("MYSQL_PWD=/fakepw1" to "MYSQL_PWD=•••", "dbPwd=~fakepw2" to "dbPwd=•••", "pwd=/srv/app" to "pwd=/srv/app",
            "passcode: 123456" to "passcode: •••", "PASSCODE=fakepc1" to "PASSCODE=•••", "pass_code=4321" to "pass_code=•••",
            "passkey=fakepk1" to "passkey=•••", "OLD_PWD=/srv/old" to "OLD_PWD=/srv/old", "passport=none" to "passport=none")
        for ((line, want) in cases) assertEquals(line, want, redactSecrets(line))
    }

    @Test fun aValueThatIsNotASecretIsStillSearchedForOne() {
        for ((line, secret) in listOf("https://h.test/cb?bypass=1&token=fakeTOK123" to "fakeTOK123",
                "compass=n&api_key=fakeKEY1" to "fakeKEY1", "PWD=/srv/app;PASSWORD=fakePW1" to "fakePW1",
                "bypass=x;password=fakePW2" to "fakePW2", "trespass=0,DB_PASS=fakePW3" to "fakePW3",
                "PASS: x,secret=fakeSEC1" to "fakeSEC1", "max_tokens=1,token=fakeTOK2" to "fakeTOK2")) {
            assertFalse(line, secret in redactSecrets(line))
        }
        assertEquals("bypass=1&token=•••", redactSecrets("bypass=1&token=fakeTOK4"))
        assertEquals("pass: •••", redactSecrets("pass: fakepw10"))
        assertEquals("pwd: •••", redactSecrets("pwd: fakepw11"))
        assertEquals("PASS: TestFoo", redactSecrets("PASS: TestFoo"))
    }

    @Test fun passwordToolsAndAmpersandsInsideASecret() {
        val cases = mapOf(
            "sshpass -p fakeSP1 ssh host" to "sshpass -p ••• ssh host",
            "sshpass -pfakeSP2 ssh host" to "sshpass -p••• ssh host",
            "sshpass -v -p 'fake SP3' ssh host" to "sshpass -v -p ••• ssh host",
            "mysql -u root -pfakeMY1 db" to "mysql -u root -p••• db",
            "mysqladmin -h db.test -u root -p'fakeMY2' status" to "mysqladmin -h db.test -u root -p••• status",
            "mysqldump --password=fakeMY3 db" to "mysqldump --password=••• db",
            "psql \"postgresql://app:fakePG1@db.test/app\"" to "psql \"postgresql://•••@db.test/app\"",
            "PASSWORD=p@ss&w=rd ./run" to "PASSWORD=••• ./run",
            "export DB_PASS='a&b=c'" to "export DB_PASS=•••",
            "token=x,a=b" to "token=•••",
        )
        for ((line, want) in cases) {
            assertEquals(line, want, redactSecrets(line))
            assertEquals("idempotent: $want", want, redactSecrets(want))
        }
        for (line in listOf("mysql -u root -p mydb", "mysql --port=3306 -P 3306 db", "ls -p", "sshpass -f pwfile ssh h")) {
            assertEquals(line, line, redactSecrets(line))
        }
        // Pinned (documented): in a URL query, &name= starts the next parameter.
        assertEquals("https://h.test/cb?password=•••&w=rd", redactSecrets("https://h.test/cb?password=p@ss&w=rd"))
        val t0 = System.nanoTime()
        redactSecrets("mysql ".repeat(43690))
        redactSecrets("sshpass -a".repeat(26214))
        redactSecrets("sshpass" + " -a".repeat(87000) + " -p fakeSP9")
        redactSecrets("password=a&".repeat(23831))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test fun finalR3SshpassPasswordWithSpaceAndSingleQuoteIsMaskedWhole() {
        // agy final review round 3: a password holding a space and a single quote leaked its tail.
        for (cmd in listOf("sshpass -p \"my 'secret'\" ssh host", "sshpass -p \"foo 'bar baz\" ssh host",
                "sshpass -p \"my 'super secret' pw\" ssh host")) {
            assertEquals(cmd, "sshpass -p ••• ssh host", redactCommandText(cmd))
        }
        // A part-masked value from an older host (•••secret'') is masked whole, an already masked one is left alone.
        assertEquals("sshpass -p ••• ssh host", redactCommandText("sshpass -p •••secret'' ssh host"))
        assertEquals("sshpass -p ••• ssh host", redactCommandText("sshpass -p •••bar ssh host"))
        assertEquals("sshpass -p ••• ssh host", redactCommandText("sshpass -p ••• ssh host"))
        assertEquals("mysql -u root -p••• db", redactCommandText("mysql -u root -p•••fakeTail db"))
        // Existing shapes keep masking.
        assertFalse("hun" in redactCommandText("mysql -u root -p'fakeHun'Tail2 -e x").replace("fakeHun", ""))
        assertFalse("Tail" in redactCommandText("TOKEN='fake b'Tail3 ./run"))
    }

    @Test fun finalR4PartMaskedKeyValueIsMaskedWholeAndMaskedValuesStayAlone() {
        // agy final review round 4: KEY_VALUE skipped TOKEN=•••secret, so the tail showed on the phone.
        assertEquals("TOKEN=••• echo hi", redactCommandText("TOKEN=•••secret echo hi"))
        assertEquals("TOKEN=••• echo hi", redactCommandText("TOKEN=••• echo hi"))
        assertEquals("password: ••• x", redactCommandText("password: •••tail x"))
        assertFalse("secret" in redactCommandText("TOKEN=•••secret echo a\\\"b c\\\"d"))
        // The earlier cases still mask.
        assertEquals("sshpass -p ••• ssh host", redactCommandText("sshpass -p •••secret'' ssh host"))
        assertFalse("Tail" in redactCommandText("TOKEN='fake b'Tail3 ./run"))
    }

    @Test fun review3PasswordToolShapes() {
        val cases = mapOf(
            "mysql -e 'select 1;' -pfakeMY5" to "mysql -e 'select 1;' -p•••",
            "sshpass -P assword -p fakeSP5 ssh h" to "sshpass -P assword -p ••• ssh h",
            "SSHPASS -p fakeSP6 x" to "SSHPASS -p ••• x",
            "mysql -h db -u root -p'Zq7 Kx9' -e x" to "mysql -h db -u root -p••• -e x",
            "PASSWORD='Zq7 Kx9' ./run" to "PASSWORD=••• ./run",
        )
        for ((line, want) in cases) assertEquals(line, want, redactSecrets(line))
        for (line in listOf("gcc -I/usr/include/mysql -pthread x.c", "mysql_config --libs -pfoo", "mysqlclient -px",
                "mysqld --pid-file=/run/m.pid")) {
            assertEquals(line, line, redactSecrets(line))
        }
        val t0 = System.nanoTime()
        redactSecrets("mariadb-".repeat(32768))
        redactSecrets("mysql '".repeat(37449))
        redactSecrets("sshpass" + " -P a".repeat(52000) + " -p fakeSP9")
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test fun cookieMaskingIsLinear() {
        val t0 = System.nanoTime()
        // Long chains of pairs that are not secrets: no recursion, and the secret at the end is still found.
        val chain = redactSecrets("bypass=" + "a&bypass=".repeat(30000) + "a&token=fakeTOK5")
        assertFalse("fakeTOK5" in chain)
        // Long unquoted values do not overflow java.util.regex's stack (review 2).
        assertEquals("token=•••", redactSecrets("token=" + "A".repeat(200_000)))
        assertFalse(redactSecrets("token=" + "a,".repeat(131_000)).contains("a,a"))
        assertEquals("token=•••", redactSecrets("token=x,a=b"))
        redactSecrets("cookie: x ".repeat(26214))
        redactSecrets("Cookie: abc ".repeat(21845))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test fun aPemPrivateKeyBodyIsMaskedWhole() {
        val block = (listOf(pemBegin) + pemBody + pemEnd).joinToString("\n")
        assertEquals("before\n$pemBegin\n•••\n$pemEnd\nafter\n", redactSecrets("before\n$block\nafter\n"))
        // No END yet: masked to the end of the text.
        val open = redactSecrets("x\n$pemBegin\n${pemBody[0]}\n")
        assertFalse(open, "FAKEKEY" in open)
        assertTrue(open, pemBegin in open)
        // Split between two reads: the joined window (what the view masks) hides the whole body.
        val w = OutputWindow().append(0, "$pemBegin\n${pemBody[0]}\n", 40).append(40, "${pemBody[1]}\n$pemEnd\nafter\n", 120)
        val shown = redactSecrets(w.text)
        assertFalse(shown, "FAKEKEY" in shown)
        assertTrue(shown, shown.endsWith("$pemEnd\nafter\n"))
        val pub = "-----BEGIN " + "PUBLIC KEY-----\nFAKEPUBLICaaaa\n-----END " + "PUBLIC KEY-----"
        assertEquals(pub, redactSecrets(pub))
    }

    @Test fun keyPartsSplitOnSeparatorsAndCase() {
        assertEquals(listOf("db", "pass"), keyParts("DB_PASS"))
        assertEquals(listOf("db", "password"), keyParts("dbPassword"))
        assertEquals(listOf("max", "tokens"), keyParts("maxTokens"))
        assertEquals(listOf("bypass"), keyParts("bypass"))
    }

    @Test fun taskAndSubagentTitlesAndCommandsAreMaskedOnThePhone() {
        val tok = "ghp_" + "FAKEFAKEFAKEFAKEFAKE1234"
        val json = JSONObject().put("ok", true)
            .put("subagents", JSONArray().put(JSONObject().put("id", "a1").put("file", "/x").put("title", "Use $tok now")))
            .put("tasks", JSONArray().put(JSONObject().put("id", "b1").put("file", "/y").put("title", "deploy --password=fakepw7")
                .put("command", "deploy --password=fakepw7 DB_PASS=fakepw8")))
            .put("procs", JSONArray().put(JSONObject().put("pid", 1).put("name", "bash").put("cmd", "bash").put("shell", "run token=fakeshell9")))
        val w = parseWork(json.toString())
        val flat = listOf(w.subagents.single().title, w.tasks.single().title, w.tasks.single().command!!, w.procs.single().shell!!).joinToString("\n")
        for (s in listOf("FAKEFAKE", "fakepw7", "fakepw8", "fakeshell9")) assertFalse(flat, s in flat)
        assertEquals("Use gh••• now", w.subagents.single().title)
    }

    /** Final review round 2 (agy 1): a task title made from its command is masked at least as strongly as the command. */
    @Test fun finalR2ACommandTitleIsMaskedLikeItsCommandOnThePhone() {
        val cmds = listOf("curl -s --token fakeTitleTok1 https://example.test/api", "python3 app.py --password fakeTitlePw2 --host db.internal",
            "tool --auth 'fake two'Tail3 go", "app --api-key=fakeKey4 run",
            // Review of round 2 (S1): quote-joined shell words are masked whole on the phone too.
            "TOKEN='fake b'Tail5 ./run", "mysql -u r -p'fakeHun'Tail6 -e x", "sshpass -p \"fake'sTail7\" ssh h")
        val tasks = JSONArray()
        cmds.forEachIndexed { i, c -> tasks.put(JSONObject().put("id", "b$i").put("file", "/y$i").put("title", c).put("command", c)) }
        val json = JSONObject().put("ok", true).put("tasks", tasks)
            .put("procs", JSONArray().put(JSONObject().put("pid", 1).put("name", "bash").put("cmd", "bash -c x --password fakeCmd5")
                .put("shell", "run --token fakeShell6")))
        val w = parseWork(json.toString())
        val flat = (w.tasks.flatMap { listOf(it.title, it.command!!) } + w.procs.single().cmd + w.procs.single().shell!!).joinToString("\n")
        for (s in listOf("fakeTitleTok1", "fakeTitlePw2", "fake two", "Tail3", "fakeKey4", "fakeCmd5", "fakeShell6", "Tail5", "fakeHun", "Tail6", "Tail7", "fake b")) assertFalse(flat, s in flat)
        assertEquals("curl -s --token ••• https://example.test/api", w.tasks[0].title)
        assertEquals("python3 app.py --password ••• --host db.internal", w.tasks[1].title)
        assertEquals(w.tasks[1].command, w.tasks[1].title)
        assertEquals("TOKEN=••• ./run", w.tasks[4].title)
        // Ordinary flags and prose are left alone.
        val plain = parseWork(JSONObject().put("ok", true).put("tasks", JSONArray().put(JSONObject().put("id", "b").put("file", "/y")
            .put("title", "./gradlew test --tests Foo --info"))).toString())
        assertEquals("./gradlew test --tests Foo --info", plain.tasks.single().title)
    }

    /** Final review round 2 (codex P1 2): an escaped quote inside a quoted value never ends it, so no suffix shows. */
    @Test fun finalR2AnEscapedQuoteNeverEndsAQuotedSecret() {
        for (t in listOf("password=\"fakeEsc\\\"Tail1\" next", "{\"password\": \"fakeEsc\\\"Tail1\"}", "token='fakeEsc\\'Tail1' x",
            "sshpass -p \"fakeEsc\\\"Tail1\" ssh h", "mysql -u u -p\"fakeEsc\\\"Tail1\" db")) {
            val out = redactSecrets(t)
            assertFalse("$t -> $out", "Tail1" in out || "fakeEsc" in out)
        }
        // Many escaped quotes: no stack overflow, and quick.
        val start = System.nanoTime()
        val long = redactSecrets("password=\"" + "\\\"".repeat(50_000) + "\" tail")
        assertTrue(long, long.startsWith("password=•••"))
        assertTrue((System.nanoTime() - start) < 5_000_000_000L)
    }

    // ---- JSONL transcript rendering ------------------------------------------------------------------------------

    @Test fun subagentTranscriptRendersAsAChatNewestLast() {
        val raw = JSONArray(res("subagent-items.json")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val items = Transcript.merge(emptyList(), raw, reset = true).map(::redactItem)
        // The brief first, then the work collapsed into one activity row, then the answer at the bottom.
        assertEquals("Survey the parser files and list the public functions.", (items.first() as UserItem).text)
        val tool = items.filterIsInstance<ToolItem>().single()
        assertEquals("$ ls src/parser", tool.title)
        assertEquals(ToolState.OK, tool.state)
        assertTrue(tool.out!!.startsWith("lexer.kt\nparser.kt"))
        assertTrue((items.last() as TextItem).text.startsWith("Two files: lexer.kt and parser.kt."))
        // The cut-off last line of the log is not in it.
        assertFalse(items.any { it is TextItem && "half wri" in it.text })
        val rows = rowsOf(items)
        assertTrue(rows.first() is OneRow)
        assertTrue(rows.any { it is ActivityRow && it.tools.size == 1 })
        assertEquals(items.last().key, (rows.last() as OneRow).item.key)
        // Masked on the computer, and masked again here.
        val all = items.joinToString("\n") { it.toString() }
        assertFalse(all, "abcd1234" in all)
    }

    @Test fun redactItemMasksEveryTextField() {
        val sk = "sk-" + "ant-abcd1234"
        val tool = ToolItem("k", "id", "Bash", "curl -H 'Authorization: Bearer abcdefgh1234'", "shell", "{\"token\": \"$sk\"}",
            DiffData("a", "token=oldsecret1", "token=newsecret2"), "+password=hunter22", "API_KEY=$sk", ToolState.OK)
        val r = redactItem(tool) as ToolItem
        for (s in listOf(r.title, r.input!!, r.out!!, r.patch!!, r.diff!!.old, r.diff!!.new)) {
            assertFalse(s, "abcd1234" in s || "abcdefgh1234" in s || "oldsecret1" in s || "newsecret2" in s || "hunter22" in s)
        }
        assertEquals("plain", (redactItem(TextItem("t", "plain")) as TextItem).text)
    }

    // ---- The output window (tail, paging, cap) -------------------------------------------------------------------

    @Test fun outputWindowFollowsTheEndAndPagesBack() {
        var w = OutputWindow()
        assertFalse(w.hasEarlier)
        w = w.append(74464, "tail-1\n", 140000)
        assertEquals(74464, w.start)
        assertEquals(140000, w.end)
        assertTrue(w.hasEarlier)
        w = w.append(140000, "more\n", 140005)
        assertEquals("tail-1\nmore\n", w.text)
        assertEquals(140005, w.end)
        w = w.prepend(8928, "page\n")
        assertEquals("page\ntail-1\nmore\n", w.text)
        assertEquals(8928, w.start)
        assertEquals(140005, w.end)
        // A read that doesn't continue the window (the file was replaced) starts it again.
        w = w.append(10, "fresh", 15)
        assertEquals("fresh", w.text)
        assertEquals(10, w.start)
    }

    @Test fun outputWindowKeepsAtMostTheCap() {
        val big = "x".repeat(TASK_OUTPUT_CAP)
        var w = OutputWindow().append(0, big, TASK_OUTPUT_CAP.toLong())
        assertFalse(w.hasEarlier)
        w = w.append(TASK_OUTPUT_CAP.toLong(), "end", TASK_OUTPUT_CAP + 3L)
        assertEquals(TASK_OUTPUT_CAP, w.text.length)
        assertTrue(w.text.endsWith("end"))
        assertTrue(w.hasEarlier)
        // Paging back past the cap detaches the end (end = -1): the view stops following until "Back to the end".
        val back = w.prepend(0, "y".repeat(10))
        assertEquals(TASK_OUTPUT_CAP, back.text.length)
        assertTrue(back.text.startsWith("y".repeat(10)))
        assertEquals(-1, back.end)
    }

    @Test fun aQuotedValueWithNoClosingQuoteIsMasked() {
        // Review r4 NOTE 1: a quoted value cut at the line end (no closing quote) used to pass through.
        val cases = listOf("password=\"hunter2abc" to "hunter2abc", "password=\"hunter2abc\n" to "hunter2abc",
            "password='hun\r" to "hun", "{\"api_key\": \"" + "sk-" + "projabcd1234\n" to "abcd1234", "\"client_secret\": \"zq9x" to "zq9x")
        for ((line, secret) in cases) assertFalse(line, secret in redactSecrets(line))
        assertEquals("{\"password\": •••, \"x\": 1}\n", redactSecrets("{\"password\": \"hunter2\", \"x\": 1}\n"))
        // Still linear on adversarial input.
        val t0 = System.nanoTime()
        redactSecrets(("password=\"" + "a".repeat(1000)).repeat(256))
        redactSecrets("token=\"".repeat(40000))
        redactSecrets("'".repeat(TASK_OUTPUT_CAP))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }

    /** The computer's tail_file reads, without the masking: whole lines, byte offsets (transcript.py). */
    private class FakeComputer(var raw: ByteArray) {
        fun forward(offset: Long): TailRead {
            var start = if (offset < 0) maxOf(0, raw.size - 65536) else offset.toInt()
            var data = raw.copyOfRange(start, minOf(raw.size, start + 262144))
            if (offset < 0 && start > 0) {
                val nl = data.indexOf('\n'.code.toByte())
                if (nl in 0 until data.size - 1) { data = data.copyOfRange(nl + 1, data.size); start += nl + 1 }
            }
            val end = data.lastIndexOf('\n'.code.toByte())
            data = if (end >= 0) data.copyOfRange(0, end + 1) else ByteArray(0)
            return TailRead(String(data, Charsets.UTF_8), (start + data.size).toLong(), raw.size.toLong(), start > 0, start.toLong())
        }

        fun before(at: Long): TailRead {
            val end = at.toInt()
            var start = maxOf(0, end - 65536)
            var data = raw.copyOfRange(start, end)
            if (start > 0) {
                val nl = data.indexOf('\n'.code.toByte())
                if (nl in 0 until data.size - 1) { data = data.copyOfRange(nl + 1, data.size); start += nl + 1 }
            }
            return TailRead(String(data, Charsets.UTF_8), end.toLong(), raw.size.toLong(), start > 0, start.toLong())
        }
    }

    @Test fun nonAsciiPagesPastTheCapJoinByByteOffsets() {
        // Review NOTE (r2 to r4): the window's start counted characters, so after the 256 KB cap "Load earlier
        // output" asked for the wrong bytes and pages of non-ASCII output overlapped or left a gap.
        val lines = (0 until 40000).map { "é漢😀 line $it ünïcödé ${"ß".repeat(it % 7)}\n" }
        val all = lines.joinToString("").toByteArray(Charsets.UTF_8)
        assertTrue(all.size > 4 * TASK_OUTPUT_CAP)
        fun decoded(from: Long, to: Long) = String(all.copyOfRange(from.toInt(), to.toInt()), Charsets.UTF_8)
        val pc = FakeComputer(all.copyOfRange(0, 100_000))
        var w = OutputWindow()
        val r0 = pc.forward(-1)
        w = w.append(r0.start, r0.text, r0.next)
        // The task keeps writing; the phone follows and drops from the front past the cap.
        var size = 100_000
        var trimmed = 0
        while (size < all.size) {
            size = minOf(all.size, size + 70_001)
            pc.raw = all.copyOfRange(0, size)
            val r = pc.forward(w.end)
            val before = w.start
            w = w.append(r.start, r.text, r.next)
            if (w.start != before) trimmed++
            assertTrue(w.text.length <= TASK_OUTPUT_CAP)
            assertEquals("window text is the file's bytes from start to end", decoded(w.start, w.end), w.text)
        }
        assertTrue(trimmed > 3)
        assertTrue(w.hasEarlier)
        // Load earlier output, page by page: each page ends exactly where the window begins.
        repeat(8) {
            if (!w.hasEarlier) return@repeat
            val at = w.start
            val page = pc.before(at)
            assertEquals(at, page.next)
            w = w.prepend(page.start, page.text)
            val expect = decoded(w.start, if (w.end >= 0) w.end else all.size.toLong())
            assertEquals(expect.take(w.text.length), w.text)
            if (w.end >= 0) assertEquals(expect, w.text)
        }
        assertEquals(4L, utf8Length("😀"))
        assertEquals(3L, utf8Length("漢"))
        assertEquals(2L, utf8Length("é"))
    }

    @Test fun aMaskedReadAtTheCutMovesTheWindowToTheNextReadStart() {
        // The computer's masked text is not the file's bytes ("password=•••" stands for "password=hunter2"), so the
        // front cut never counts bytes through a mask: it moves on to the next read, whose byte offset is known.
        val read1 = "password=•••\nxx\n" // the file has "password=hunter2\nxx\n" (20 bytes)
        val read2 = "y".repeat(TASK_OUTPUT_CAP - 10) + "\n"
        val w = OutputWindow().append(0, read1, 20).append(20, read2, 20L + read2.length)
        assertEquals(20, w.start)
        assertEquals(read2, w.text)
        // Unmasked text in the same read is counted exactly, in bytes.
        val first = "é漢\n" + ("z".repeat(99) + "\n").repeat(2621)
        val firstBytes = first.toByteArray(Charsets.UTF_8).size.toLong()
        val v = OutputWindow().append(0, first, firstBytes).append(firstBytes, "e".repeat(50) + "\n", firstBytes + 51)
        // The cut moves to the second line start: after "é漢\n" and one z line, 6 + 100 bytes (103 characters).
        assertEquals(106, v.start)
        assertTrue(v.text.startsWith("z".repeat(99) + "\n"))
        assertTrue(v.text.endsWith("e\n"))
    }

    @Test fun tailReadsCarryWhereTheyBegin() {
        val r = parseTail(JSONObject().put("ok", true).put("text", "abc").put("start", 5).put("next", 8).put("size", 8).put("cut", true).toString())
        assertEquals(5, r.start)
        assertEquals(8, r.next)
        val old = parseTail("""{"ok":true,"text":"a","next":1,"size":1,"cut":false}""")
        assertEquals(-1, old.start)
        assertNotNull(old)
    }
}
