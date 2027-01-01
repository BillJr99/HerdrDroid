package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.7 (hd237-advice-approvals, step 2): one red test per gap. Each test pins
 * the fixed behavior; all fail on the current code.
 */
class AdviceApprovalsGaps237Test {
    private fun pane(agent: String = "claude", id: String = "p1", tab: String = "t1") =
        Pane(id, tab, "w", agent, Status.NEEDS_YOU, "", "/work", tabLabel = tab)

    private fun permission(
        command: String = "ls /work",
        topOffScreen: Boolean = false,
        hermesClarify: Boolean = false,
    ) = Prompt(
        question = "Allow this?",
        choices = listOf(Choice("Allow", "1", true), Choice("Deny", "2", true)),
        approvalIdentity = command,
        topOffScreen = topOffScreen,
        hermesClarify = hermesClarify,
    )

    private fun row(id: String, command: String, cut: Boolean = false, masked: Boolean = false) = AskRow(
        "server", "Server",
        AskItem(id, id.repeat(32), 1L, 0L, "worker", "t2", "other", "", "/work",
            command, cut, "List it", "Show folder", Undo.YES, masked), 0,
    )

    // Gap 1: a dialog the app reads only partly is asked, saying the command is not complete.
    @Test fun `a partly read permission is asked as not complete`() {
        val got = adviceForPrompt("server", pane(), permission(topOffScreen = true))
        assertEquals("partly-read dialog is asked", 1, got.size)
        assertTrue("says the command is not complete", "not complete" in got.single().question)
    }

    // Gap 2 (2.3.24): only the secret value is masked, and the rest of the command still travels.
    @Test fun `a secret command is asked masked`() {
        val got = adviceForPrompt("server", pane(), permission(command = "login --password hunter2"))
        assertEquals("secret command is asked masked, not dropped", 1, got.size)
        assertTrue("value is masked", "•••" in got.single().question)
        assertTrue("rest of the command stays", "login --password" in got.single().question)
        assertTrue("secret never reaches the notice", "hunter2" !in got.single().question)
    }

    // Gap 2, queue side: only the value is masked; a server-masked row travels as it came.
    @Test fun `masked queue text keeps the rest`() {
        val batch = checkNotNull(requestNotice(pane(), listOf(row("q1", "deploy --token s3cret", masked = true))))
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("masked command value is hidden", "deploy --token •••" in line)
        assertTrue("secret never reaches the notice", "s3cret" !in line)
        assertTrue("masked flag stays true", "\"masked\":true" in line)
    }

    @Test fun `secret queue text keeps the rest`() {
        val batch = checkNotNull(requestNotice(pane(), listOf(row("q1", "login --password hunter2"))))
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("secret command value is hidden", "login --password •••" in line)
        assertTrue("secret never reaches the notice", "hunter2" !in line)
        assertTrue("masked flag is set", "\"masked\":true" in line)
    }

    // Gap 3: a command over 8192 characters is sent with its start and cut true.
    @Test fun `an overlong command is sent cut`() {
        val long = "x".repeat(9000)
        val batch = checkNotNull(requestNotice(pane(), listOf(row("q1", long))))
        assertEquals("overlong command is asked", setOf("server|q1|" + "q1".repeat(32)), batch.keys)
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("cut flag is set", "\"cut\":true" in line.replace(" ", ""))
        assertTrue("start is sent", long.take(100) in line)
        assertTrue("secret-length text is not sent whole", long !in line)
    }

    // Gap 4: hermes clarify questions are asked like other questions.
    @Test fun `a hermes clarify question is asked`() {
        val prompt = permission().copy(hermesClarify = true)
        val got = adviceForPrompt("server", pane("hermes"), prompt)
        assertTrue("hermes clarify is asked", got.isNotEmpty())
    }

    // Gap 4: a hermes pane that is not private shares advice.
    @Test fun `a non-private hermes pane shares`() {
        val hermes = pane("hermes", "h1", "ht")
        assertTrue("non-private hermes shares", hermes.canShareAdvice(pane("claude", "p1", "lead"), false))
        assertTrue("private hermes stays out", !hermes.canShareAdvice(pane("claude", "p1", "lead"), true))
    }

    // Gap 5: the card names the true reason advice is left out.
    @Test fun `a private pane says private`() {
        assertEquals("Not sent to the coordinator: the pane is private.", leftOutLine(true))
    }

    @Test fun `a question left out for its words says so`() {
        assertEquals("Not sent to the coordinator: it may hold a secret or is not all in view.", leftOutLine(false))
    }

    @Test fun unsafePermissionsCannotReceiveAllow() {
        val source = pane().copy(terminalId = "term")
        for (p in listOf(permission(topOffScreen = true), permission("demo --password SAMPLE"))) {
            val q = adviceForPrompt("server", source, p, instance = "turn").single()
            val reply = """coordinator/${q.id} {"v":1,"id":"${q.id}","digest":"${q.digest}","answer":"Allow","by":"lead","reason":"Example"}"""
            assertTrue(readQuestionHints(reply, listOf(q), "lead").isEmpty())
        }
    }

    @Test fun aLateHeadingForThePreviousCommandCannotRecommendTheNextCommand() {
        val source = pane().copy(terminalId = "term")
        fun ask(command: String, start: Long) =
            adviceForPrompt("server", source, permission(command), instance = "feed:$start:1").single()
        val first = ask("ls /work", 1000)
        val next = ask("publish /work", 2000)
        assertTrue(first.boundPermission && next.boundPermission)
        assertEquals(first.heading, next.heading)
        assertEquals(first.options, next.options)
        assertTrue(first.question != next.question)
        for (version in 1..2) for (id in listOf(first.id, "P-" + first.digest.take(16))) {
            val file = org.json.JSONObject().put("id", id).put("digest", first.digest).put("v", version)
                .put("by", "lead").put("pane", source.id).put("question", first.heading)
                .put("answer", "Allow").put("reason", "For the listing.")
            val rejected = mutableListOf<String>()
            fun read() = readQuestionHints("coordinator/$id 2100 $file", listOf(next), "lead",
                failed = { q, rejectedId, reason ->
                    assertEquals(next, q)
                    assertEquals(id, rejectedId)
                    rejected += reason
                })
            assertTrue("v$version $id must not mark the next command", read().isEmpty())
            assertTrue(rejected.single().isNotBlank())
            file.put("question", first.question)
            assertTrue(read().isEmpty())
        }
    }

    @Test fun permissionsNeedAnOccurrenceEvenWhenLegacyTextMatches() {
        val source = pane().copy(terminalId = "term")
        fun ask(agent: String, instance: String) =
            adviceForPrompt("server", source.copy(agent = agent), permission(), instance = instance).single()
        val q = ask("claude", "first")
        val legacy = org.json.JSONObject().put("question", q.question).put("pane", source.id)
            .put("digest", "a".repeat(64)).put("id", "P-" + "a".repeat(16))
        assertEquals(q, serverQuestion(legacy, "coordinator/" + legacy.getString("id"), listOf(q)))
        legacy.put("v", 2).put("by", "lead").put("answer", q.options.first()).put("reason", "Example")
        assertTrue(readQuestionHints("coordinator/" + legacy.getString("id") + " " + legacy, listOf(q), "lead").isEmpty())
        assertTrue(q.id != ask("other", "first").id)
        assertTrue(q.id != ask("claude", "next").id)
        assertTrue(questionNotice(pane("lead", "other", "lead"), listOf(ask("claude", "")), emptySet()) == null)
    }

    @Test fun queueNoticeRedactsCopiesAndReservesPrioritySpace() {
        val r = row("q1", "ALPHA", masked = true)
        val copy = r.copy(item = r.item.copy(summary = "ALPHA", reason = "ALPHA", cwd = "ALPHA"))
        assertTrue("ALPHA" !in checkNotNull(requestNotice(pane(), listOf(copy))).notice)
        val long = checkNotNull(requestNotice(pane(), listOf(row("q2", "x".repeat(9000)))))
        assertTrue(long.prioritized().notice.length <= 8192)
    }

    @Test fun telegramAliasesNeverShare() {
        for (name in listOf("Hermes Telegram", "hermes_telegram", "hermes-telegram", "Hermes-Telegram-work", "hermes-telegram-2")) {
            assertTrue(!pane("hermes", "h", name).canShareAdvice(pane(), false))
        }
    }

    @Test fun queueSharingRequiresKnownPublicEndpoints() {
        val source = pane("other", "p2", "t2")
        val lead = pane()
        val item = row("q1", "demo")
        fun shares(panes: List<Pane>, sourcePrivate: Boolean?, targetPrivate: Boolean?) =
            item.canShareWith(lead, panes) { if (it == lead) targetPrivate else sourcePrivate }
        assertTrue(shares(listOf(source), false, false))
        for (privacy in listOf(true, null)) {
            assertTrue(!shares(listOf(source), privacy, false))
            assertTrue(!shares(listOf(source), false, privacy))
        }
        assertTrue(!shares(emptyList(), false, false))
        assertTrue(!shares(listOf(source, source.copy(id = "other")), false, false))
        assertTrue(!shares(listOf(source.copy(agent = "other-agent")), false, false))
    }

    @Test fun checkedPluginVersionGatesPermissionsOnly() {
        fun supports(version: String) = com.billmongan.herdrdroid.plugins.supportsPermissions(
            org.json.JSONObject().put("version", version))
        assertTrue(supports("1.4.0"))
        for (later in listOf("1.4.1", "1.5.0", "1.10.0", "2.0.0")) assertTrue(later, supports(later))
        assertTrue(!supports("1.3.0"))
        assertTrue(!supports("1.4"))
        assertTrue(!supports(""))
    }
}
