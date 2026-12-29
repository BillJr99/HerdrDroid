package com.billmongan.herdrdroid.questions

import android.Manifest
import android.app.Application
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/** 2.2.33: reading a server's approval queue, the list's order, and what makes a request the same as a card on screen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AskQueue2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val sample = checkNotNull(javaClass.getResource("/ask-queue/list.json")).readText()
    private fun list() = checkNotNull(parseAskList(sample))
    private fun item(id: String) = list().items.single { it.id == id }
    private val digest = "a".repeat(64)
    private fun one(fields: String) = """{"v":1,"now":100,"items":[{"id":"Q-1","status":"open","digest":"$digest",$fields}]}"""

    // ---- reading ----

    @Test fun onlyOpenRequestsAreRead() {
        assertEquals(listOf("Q-merge", "Q-publish", "Q-private", "Q-long", "Q-tag"), list().items.map { it.id })
        assertEquals(Undo.NO, item("Q-publish").undo)
        assertEquals(Undo.UNKNOWN, item("Q-merge").undo)
        assertTrue(item("Q-long").cut)
        assertEquals("", item("Q-private").command)
    }

    @Test fun whatIsNoListIsNothing() {
        for (bad in listOf("", "not json", "{}", """{"v":2,"now":1,"items":[]}""", """{"v":1,"items":[]}""", "[]")) assertNull(bad, parseAskList(bad))
    }

    @Test fun aRequestThatCannotBeDecidedSafelyIsLeftOut() {
        fun ids(json: String) = parseAskList(json)?.items?.map { it.id }
        assertEquals(listOf("Q-1"), ids(one(""""cut":false""")))
        assertEquals(emptyList<String>(), ids(one(""""cut":false""").replace("Q-1", "Q 1; rm")))
        assertEquals(emptyList<String>(), ids(one(""""cut":false""").replace(digest, "")))
        assertEquals(emptyList<String>(), ids(one(""""cut":false""").replace("\"open\"", "\"new\"")))
    }

    @Test fun aMissingFieldIsTakenOnTheSafeSide() {
        val i = checkNotNull(parseAskList(one(""""command":"ls","undo":null,"cwd":null"""))).items.single()
        assertTrue("no word about being shortened counts as shortened", i.cut)
        assertEquals(Undo.UNKNOWN, i.undo)
        assertEquals("", i.cwd)
    }

    @Test fun theWholeCommandIsReadFromItsOwnAnswer() {
        val whole = parseAskWhole("""{"v":1,"now":1,"item":{"id":"Q-1","status":"open","digest":"$digest","command":"all of it","cut":false}}""")
        assertEquals("all of it", whole?.command)
        assertNull(parseAskWhole(sample))
    }

    @Test fun onlyAClearNoOrNoWordAtAllMeansNothingIsHidden() {
        fun masked(field: String) = checkNotNull(parseAskList(one(""""command":"ls","cut":false$field"""))).items.single().masked
        assertFalse(masked(""))
        assertFalse(masked(""","masked":false"""))
        for (odd in listOf("true", "null", "\"no\"", "1")) assertTrue(odd, masked(""","masked":$odd"""))
    }

    /** Run by a real shell: a home without the tool answers 127, one with it gets the arguments as they are. */
    @Test fun theToolIsFoundInTheHomeAndItsAbsenceIsSaid() {
        val home = kotlin.io.path.createTempDirectory("ask-queue").toFile()
        fun run(command: String): Pair<Int, String> {
            val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).apply { environment()["HOME"] = home.path; environment()["PATH"] = "/usr/bin:/bin" }.start()
            val out = p.inputStream.bufferedReader().readText()
            assertTrue(p.waitFor(20, TimeUnit.SECONDS))
            return p.exitValue() to out
        }
        try {
            assertEquals(NO_ASK_QUEUE, run(askQueueCommand("list", "--json")).first)
            File(home, "bin").mkdirs()
            File(home, "bin/demo-ask-queue").apply { writeText("#!/bin/sh\nprintf '%s|' \"\$@\"\nexit 4\n"); setExecutable(true) }
            assertEquals(4 to "decide|it's \$HOME|--digest|", run(askQueueCommand("decide", "it's \$HOME", "--digest")))
            // The usual name comes before any other one.
            File(home, "bin/user-ask-queue").apply { writeText("#!/bin/sh\necho usual\n"); setExecutable(true) }
            assertEquals(0 to "usual\n", run(askQueueCommand("list")))
        } finally { home.deleteRecursively() }
    }

    @Test fun aLineThatNamesOneOfTheToolsIsKnown() {
        for (yes in listOf("demo-ask-queue answer", "x; ~/bin/user-ask-queue list", "user-totp create", "ask-queue")) assertTrue(yes, namesTool(yes))
        for (no in listOf("my-task-queue", "ask-queues", "totpology", "make test")) assertFalse(no, namesTool(no))
    }

    /** Run by a real shell, with the answer typed as a person would: the tool prints the request and gets exactly that answer. */
    @Test fun theTerminalShowsTheRequestAndSendsOnlyWhatIsTyped() {
        val home = kotlin.io.path.createTempDirectory("ask-terminal").toFile()
        val item = item("Q-tag")
        fun run(typed: String, show: Int = 0): Triple<Int, String, String> {
            val log = File(home, "log").apply { writeText("") }
            File(home, "bin").mkdirs()
            File(home, "bin/demo-ask-queue").apply {
                writeText("#!/bin/sh\necho \"\$*\" >> ${log.path}\nif [ \"\$1\" = show ]; then echo THE REQUEST; exit $show; fi\n"); setExecutable(true)
            }
            val p = ProcessBuilder("sh", "-c", askTerminalCommand(item)).redirectErrorStream(true).apply { environment()["HOME"] = home.path; environment()["PATH"] = "/usr/bin:/bin" }.start()
            p.outputStream.use { it.write(typed.toByteArray()) }
            val out = p.inputStream.bufferedReader().readText()
            assertTrue(p.waitFor(20, TimeUnit.SECONDS))
            return Triple(p.exitValue(), out, log.readText())
        }
        val shown = "show Q-tag --digest ${item.digest}\n"
        try {
            for ((typed, word) in listOf("yes" to "approve", "Yes" to "approve", "no" to "deny")) {
                val (exit, out, log) = run("$typed\n")
                assertEquals(0, exit)
                assertTrue(out, "THE REQUEST" in out && "Type yes to approve" in out)
                assertEquals(shown + "decide Q-tag $word --digest ${item.digest}\n", log)
            }
            for (typed in listOf("\n", "yes please\n", "y\n", "")) {
                val (exit, _, log) = run(typed)
                assertEquals(typed, ASK_NO_ANSWER, exit)
                assertEquals(shown, log)
            }
            assertEquals("a changed request is not asked about", Triple(3, "THE REQUEST\n", shown), run("yes\n", show = 3))
        } finally { home.deleteRecursively() }
    }

    @Test fun whoDecidedARequestIsRead() {
        val d = list().decided
        assertEquals(setOf("Q-old"), d.keys)
        assertEquals("Already approved in the app. Nothing was sent.", alreadyText(d.getValue("Q-old")))
        assertEquals("Already denied from Telegram. Nothing was sent.", alreadyText(AskDecided("denied", "telegram")))
        assertEquals("Already approved somewhere else. Nothing was sent.", alreadyText(AskDecided("approved", "")))
    }

    @Test fun whatDoesNotShowIsWrittenOut() {
        assertEquals("a\tb\nc", inert("a\tb\nc"))
        assertEquals("rm \u2039U+202E\u203Atxt.\u2039U+0007\u203A\u2039U+000D\u203A\u2039U+001B\u203A[2J\u2039U+200B\u203A", inert("rm \u202Etxt.\u0007\r\u001B[2J\u200B"))
        assertEquals("\u00e9 \u4f60 \uD83D\uDE42", inert("\u00e9 \u4f60 \uD83D\uDE42"))
        assertEquals("\u2039U+E0041\u203A", inert("\uDB40\uDC41"))
        assertEquals("a b", inertLine(" a\n\n b "))
    }

    // ---- order ----

    private fun pane(id: String, tab: String = "w1:t1", label: String = "worker-a") =
        Pane(id, tab, "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = label, terminalId = "t-$id")
    private fun question(id: String, since: Long) =
        Waiting.Question(QuestionEntry(QuestionSource("s1", "One", true, pane(id)), EntryState.READY, since))
    private fun ask(id: String, since: Long, server: String = "s1") =
        Waiting.Approval(AskRow(server, server, item("Q-tag").copy(id = id, created = since), 0))

    @Test fun whatStopsAnAgentComesFirstAndTheLongestWaitOnTop() {
        val rows = waitingOrder(listOf(ask("a-new", 5), question("q-new", 9_000), ask("a-old", 1), question("q-old", 8_000)))
        assertEquals(listOf("s1|q-old", "s1|q-new"), rows.take(2).map { it.key })
        assertEquals(listOf("a-old", "a-new"), rows.drop(2).map { (it as Waiting.Approval).row.item.id })
    }

    @Test fun equalWaitsKeepOneOrderAndTwoServersKeepTheirOwnRows() {
        val a = ask("same", 5, "s1"); val b = ask("same", 5, "s2")
        assertEquals(waitingOrder(listOf(a, b)).map { it.key }, waitingOrder(listOf(b, a)).map { it.key })
        assertEquals(2, waitingOrder(listOf(a, b)).map { it.key }.distinct().size)
    }

    @Test fun theWaitIsMeasuredOnThePhonesClock() {
        // The server's clock is an hour ahead: a request made there a minute ago waited a minute.
        val row = AskRow("s1", "One", item("Q-tag").copy(created = 7_200 - 60, expires = 7_200 + 10), skew = 3_600_000)
        assertEquals(3_600_000L - 60_000, row.since)
        assertFalse(row.expired(3_600_000))
        assertTrue(row.expired(3_600_000 + 11_000))
    }

    // ---- the same question once ----

    private fun card(command: String?, pane: Pane = pane("p1"), question: String = "Run this?") = ShownCard("s1", pane,
        Prompt(question, listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = command?.let { QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, it))) }))
    private fun row(id: String) = AskRow("s1", "One", item(id), 0)

    /** 2.3.7: which agent's row in the menu a request marks as waiting. */
    @Test fun aRequestMarksTheOneAgentItNames() {
        fun pane(id: String, tab: String, label: String, agent: String? = "claude") = Pane(id, tab, "w1", agent, Status.WORKING, "", "/work", tabLabel = label, terminalId = "t-$id")
        fun ask(id: String, tab: String = "", name: String = "", created: Long = 100, expires: Long = 0, summary: String = "Makes $id.") =
            row("Q-tag").let { it.copy(item = it.item.copy(id = id, tab = tab, pane = name, created = created, expires = expires, summary = summary)) }
        val north = pane("p1", "t1", "north"); val south = pane("p2", "t2", "south"); val shell = pane("p3", "t1", "north", agent = null)
        val all = listOf(north, south, shell)
        fun line(p: Pane, vararg open: AskRow, panes: List<Pane> = all) = askLine(open.toList(), p, panes, 200_000)
        assertEquals("Waiting on you: Makes Q-1.", line(north, ask("Q-1", tab = "t1")))
        assertEquals("by its own id", "Waiting on you: Makes Q-1.", line(north, ask("Q-1", tab = "p1")))
        assertEquals("by its label", "Waiting on you: Makes Q-1.", line(south, ask("Q-1", name = "South")))
        assertNull("another agent's", line(south, ask("Q-1", tab = "t1")))
        assertNull("a shell asks nothing", line(shell, ask("Q-1", tab = "t1")))
        assertNull("ran out", line(north, ask("Q-1", tab = "t1", expires = 150)))
        assertEquals("Waiting on you: Q-1", line(north, ask("Q-1", tab = "t1", summary = "")))
        assertEquals("the oldest first", "Waiting on you: Makes Q-2. (and 1 more)", line(north, ask("Q-1", tab = "t1"), ask("Q-2", tab = "t1", created = 50)))
        val twin = pane("p4", "t4", "north")
        assertNull("two agents have that name", line(north, ask("Q-1", name = "north"), panes = all + twin))
        assertEquals("its own id is its alone", "Waiting on you: Makes Q-1.", line(north, ask("Q-1", tab = "p1"), panes = all + pane("p5", "p1", "x")))
    }

    @Test fun onlyAnApprovalCanStandForAQueuedCommand() {
        val request = row("Q-merge")
        val command = "gh pr merge 12 --squash -R example/demo"
        val approval = card(null, question = "$command\nProceed?")
        assertTrue(request.shownAs(approval))
        val menu = approval.copy(prompt = approval.prompt.copy(claudeAsk = true))
        assertFalse(request.shownAs(menu))
        assertFalse(request.shownAs(menu.copy(prompt = card(command).prompt.copy(claudeAsk = true))))
    }

    @Test fun theSameCommandInTheSamePaneIsOneRow() {
        assertTrue(row("Q-merge").shownAs(card("gh pr merge 12\n  --squash -R example/demo")))
        assertTrue("a masked part stands for any text", row("Q-publish").shownAs(card("./scripts/publish.sh --token=abc\necho done", pane("p2", "w1:t2"))))
        assertTrue("a shortened one is the beginning", row("Q-long").shownAs(card("echo " + "x".repeat(5000))))
        assertTrue("a card with no command of its own", row("Q-merge").shownAs(card(null, question = "│ gh pr merge 12 --squash │\n│ -R example/demo         │\nProceed?")))
    }

    @Test fun anotherCommandPaneOrServerIsAnotherRow() {
        assertFalse(row("Q-merge").shownAs(card("gh pr merge 13 --squash -R example/demo")))
        assertFalse(row("Q-merge").shownAs(card("gh pr merge 12 --squash -R example/demo --admin")))
        assertFalse(row("Q-merge").shownAs(card("gh pr merge 12 --squash -R example/demo", pane("p2", "w1:t2"))))
        assertFalse(row("Q-merge").shownAs(card("gh pr merge 12 --squash -R example/demo").copy(serverId = "s2")))
        assertFalse("a private request has no text to compare", row("Q-private").shownAs(card("", pane("p3", "w1:t3"))))
        assertFalse("a short command in a screen proves nothing",
            AskRow("s1", "One", item("Q-tag").copy(command = "ls"), 0).shownAs(card(null, question = "Also see: tools")))
    }

    // ---- answered alone ----

    @Test fun onlyAPlainUndoableRequestGoesWithTheOthers() {
        val plain = item("Q-tag").copy(command = "touch notes.txt", summary = "Makes a file.")
        assertFalse(needsOwnAnswer(plain))
        assertTrue(needsOwnAnswer(plain.copy(undo = Undo.NO)))
        assertTrue(needsOwnAnswer(plain.copy(undo = Undo.UNKNOWN)))
        assertTrue("only its beginning is known here", needsOwnAnswer(plain.copy(cut = true)))
        assertTrue("a high-risk word", needsOwnAnswer(plain.copy(command = "rm notes.txt")))
        assertTrue("text that can't be seen", needsOwnAnswer(plain.copy(command = "echo a\u202Eb")))
    }

    // ---- the list line and the code ----

    @Test fun theListLineGetsARunCardEveryTime() {
        fun asked(vararg items: com.billmongan.herdrdroid.transcript.Item, settled: Set<String> = emptySet()) =
            com.billmongan.herdrdroid.herdr.BangCommands.requests(items.toList(), settled = { it in settled }).map { it.command }
        fun text(key: String, lead: String = "") = com.billmongan.herdrdroid.transcript.TextItem(key, "$lead\n```\n! demo-ask-queue\n```")
        val you = com.billmongan.herdrdroid.transcript.UserItem("u", "hi")
        val cmd = listOf("demo-ask-queue")
        for (lead in listOf("", "Three approvals wait.", "If you want to see them, run:", "You ran this before:")) assertEquals(lead, cmd, asked(you, text("a", lead)))
        assertEquals("again after a run", cmd, asked(you, text("a"), com.billmongan.herdrdroid.transcript.UserItem("r", "! demo-ask-queue"), text("b")))
        val gone = setOf("item a\ndemo-ask-queue")
        assertEquals("again in the same turn after a dismissal", cmd, asked(you, text("a"), text("b"), settled = gone))
        assertEquals("not twice for one message", emptyList<String>(), asked(you, text("a"), settled = gone))
    }

    @Test fun theCodeIsMaskedWhereverALineWithItIsKept() {
        val line = "! demo-ask-queue answer 123456 yes 1"
        for (kept in listOf(com.billmongan.herdrdroid.herdr.redactSecrets(line), com.billmongan.herdrdroid.diag.Redact.text(line),
            com.billmongan.herdrdroid.herdr.redactSecrets(line.replace("123456", "123 456")))) assertFalse(kept, "123" in kept || "456" in kept)
    }

    /** The rule once started at every letter of the word before it: 32,000 letters in a row took 19 seconds. */
    @Test fun maskingTheCodeStaysFastOnOneLongWord() {
        val word = "a".repeat(262_144)
        val rules = listOf<(String) -> String>({ com.billmongan.herdrdroid.herdr.redactSecrets(it) }, { com.billmongan.herdrdroid.diag.Redact.secrets(it) })
        for (mask in rules) {
            val t0 = System.nanoTime()
            mask(word)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("took $ms ms", ms < 3_000)
        }
    }

    // ---- never by voice, never from a notification ----

    @Test fun nothingInVoiceOrNotificationsCanDecideARequest() {
        val main = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/java") }.first { it.isDirectory }
        val names = Regex("""\baskQueue(?:Decide|Answer)\b|\b(?:answer|send)WithCode\b|\bapprovalsAnswer\b|\bbatch\.(?:send|code)\b|\bbatch::code\b|\bwaiting\.settle\b|\bchat\.(?:settle|type|openTerminal)\b|::openTerminal\b|\baskQueueTerminal\b""")
        val users = main.walkTopDown().filter { it.extension == "kt" && names.containsMatchIn(it.readText()) }.map { it.name }.toSet()
        assertEquals(setOf("AskQueue.kt", "WaitingOnYou.kt", "QueueCards.kt", "ApprovalBatch.kt", "ApprovalForm.kt", "QueueCardsView.kt"), users)
    }

    @Test fun theWaitingNotificationCountsTheQueueAndNamesNothing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val agg = QuestionsAggregator { 0L }
        val open = checkNotNull(Notify.waitingSummary(app, agg, locked = false, queued = 2))
        assertEquals("2 waiting", open.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
        assertEquals("2 approvals in the queue", open.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT).toString())
        assertEquals("no button decides one", 0, open.actions.orEmpty().size)
        assertEquals("2 waiting", checkNotNull(open.publicVersion).extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        val locked = checkNotNull(Notify.waitingSummary(app, agg, locked = true, queued = 2))
        assertEquals(Notify.LOCKED_TEXT, locked.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT).toString())
        assertNull(Notify.waitingSummary(app, agg, locked = false, queued = 0))
    }
}
