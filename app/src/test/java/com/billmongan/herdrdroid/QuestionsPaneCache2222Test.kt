package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Public review of the pane cache: the Questions view keeps each pane's last confirmed question in
 * [CardCache] and draws it at once, without re-reading the pane. The kept card is isolated by
 * occupant (a reused pane id with another agent or session never shows it) and by server, is not
 * served once its pane stops needing you, and is bounded (more than the eight panes
 * [AppViewModel]'s prefetch keeps are still served). A card already answered never authorizes a
 * second action.
 *
 * These tests model the existing Questions-view fixture (QuestionsViewVm228Test): a fake
 * [Herdr.Commands] counts every `pane get` and every visible read, so "drawn from memory" is
 * observable as zero reads.
 */
@RunWith(AndroidJUnit4::class)
class QuestionsPaneCache2222Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /** A brand-new entry with a kept card is drawn from memory: the pane is not read for it. */
    @Test fun aNewEntryWithAKeptCardIsServedWithoutReading() = fixture {
        readEntry()
        frame = command("beta")
        // A fresh listing starts the entry again; its kept card is shown at once.
        vm.questionsFeed.hide()
        val gets = paneGets
        val reads = visibleReads
        runBlocking { vm.questionsFeed.refreshNow() }
        val after = vm.questionsFeed.entries.single()
        assertEquals("the kept card still shows", EntryState.READY, after.state)
        assertEquals("no pane get for a kept card", gets, paneGets)
        assertEquals("no screen read for a kept card", reads, visibleReads)
    }

    /** An entry already shown is due again, so it is read live: a new question replaces the old card. */
    @Test fun aDueKeptCardIsReadLiveSoAnOldQuestionRefreshes() = fixture {
        readEntry()
        frame = command("beta")
        vm.questionsFeed.aggregator.reread("$SERVER|p1")
        val reads = visibleReads
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertTrue("the live read replaced the kept card: ${e.prompt?.question}",
            e.prompt?.question?.contains("beta") == true)
        assertTrue("the pane was read again", visibleReads > reads)
    }

    /** The warm path is not limited to the eight panes the prefetch keeps: every kept card is served. */
    @Test fun keptCardsAreServedBeyondEightWarmPanes() = fixture {
        val ids = (1..9).map { "p$it" }
        statusAll(Status.NEEDS_YOU, ids)
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals("every pane needing you is listed", 9, vm.questionsFeed.entries.size)
        assertTrue("every pane's question was confirmed", vm.questionsFeed.entries.all { it.state == EntryState.READY })
        assertEquals("every card is kept", 9, ids.count { vm.cardCache.get(SERVER, it, vm.pane(it)) != null })

        // A fresh listing of nine panes is served from the kept cards, whatever their number.
        vm.questionsFeed.hide()
        val gets = paneGets
        val reads = visibleReads
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue("every kept card still shows", vm.questionsFeed.entries.all { it.state == EntryState.READY })
        assertEquals("no pane get for kept cards", gets, paneGets)
        assertEquals("no screen read for kept cards", reads, visibleReads)
    }

    /** A pane id reused by another agent or session never shows the previous occupant's kept card. */
    @Test fun aReusedPaneIdWithAnotherOccupantDoesNotShowTheKeptCard() = fixture {
        val kept = readEntry().prompt!!
        // Another agent or session takes the same pane id.
        terminal = "t2"
        frame = "The pane has returned to the composer."
        status(Status.NEEDS_YOU)
        vm.questionsFeed.aggregator.reread("$SERVER|p1")
        runBlocking { vm.questionsFeed.refreshNow() }
        val after = vm.questionsFeed.entries.singleOrNull()
        assertTrue("the kept card is not reused for another occupant: ${after?.prompt}",
            after?.prompt == null || after.prompt != kept)
    }

    /** A card kept for one server is never served for another server with the same pane id. */
    @Test fun aCardKeptOnOneServerIsNotServedOnAnother() = fixture {
        readEntry()
        assertNotNull(vm.cardCache.get(SERVER, "p1", checkNotNull(vm.pane("p1"))))
        assertNull("the card is keyed by server", vm.cardCache.get("another-server", "p1", vm.pane("p1")))
    }

    /** A kept card is not served once its pane stops needing you. */
    @Test fun aKeptCardIsNotServedOnceItsPaneStopsNeedingYou() = fixture {
        readEntry()
        assertNotNull("the card was kept", vm.cardCache.get(SERVER, "p1", checkNotNull(vm.pane("p1"))))
        status(Status.WORKING)
        assertNull("a card is not kept for a pane that stopped needing you",
            vm.cardCache.get(SERVER, "p1", vm.pane("p1")))
    }

    /** A card already answered is never used to authorize a second action (no stale approval). */
    @Test fun anAnsweredCardNeverAuthorizesASecondAction() = fixture {
        val e = readEntry()
        val sameQuestion = frame
        answer(e)
        assertEquals("the answer went once", listOf("y"), sent)
        // The same question is still on screen (the agent has not redrawn): the spent card is refused.
        frame = sameQuestion
        answer(vm.questionsFeed.entries.first())
        assertEquals("a stale card never authorizes a second action", listOf("y"), sent)
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A fake [Herdr.Commands] that counts the pane reads the Questions view makes. */
    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = SERVER, name = "FixtureQ", host = "127.0.0.1", port = 1, user = "fixq", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var terminal: String? = "t1"
        var recent: String? = null
        var frame: String = command("alpha")
        val sent = mutableListOf<String>()
        var afterSend: String? = null
        var visibleReads = 0
        var paneGets = 0
        var cardChecks = 0
        var cardChecksRefused = 0
        var beforeCheck: (() -> Unit)? = null
        private var listed: List<Pane> = emptyList()

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            status(Status.NEEDS_YOU)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun status(status: Status, label: String = "codex") {
            listed = listOf(Pane("p1", "tab", "w1", "codex", status, "", "/fixture", tabLabel = label, scrollOffset = 0, terminalId = terminal))
            state("panes", listed)
        }

        fun statusAll(status: Status, ids: List<String>) {
            listed = ids.mapIndexed { i, id ->
                Pane(id, "tab$i", "w1", "codex", status, "", "/fixture$i", tabLabel = "codex", scrollOffset = 0, terminalId = "t$i")
            }
            state("panes", listed)
        }

        fun readEntry(): QuestionEntry {
            runBlocking { vm.questionsFeed.refreshNow() }
            val e = vm.questionsFeed.entries.single()
            assertEquals(EntryState.READY, e.state)
            val target = e.target as AppViewModel.CardTarget
            assertSame("the same target the card's own checks compare", vm.questionsCardTarget("p1")?.client, target.client)
            return e
        }

        fun answer(e: QuestionEntry, choiceIndex: Int = 0) {
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            vm.answerChoice("p1", p, p.choices[choiceIndex], target = t, feedback = { vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) })
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idle()
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult {
            // A pane's own read (the open pane's `readPane`) echoes its marker before the rows.
            val id = Regex("""@@herdrdroid@@([0-9A-Za-z_]+)""").find(command)?.groupValues?.get(1)
            if (id != null) return ok("@@herdrdroid@@$id\n" + (recent ?: frame))
            return ok("""{"result":{"panes":[${listed.joinToString(",") { paneJson(it.id) }}]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}
            """.trimMargin())
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (expectedConnection != null) assertSame(connection, expectedConnection)
            // The card's own check on the computer (only the single-pane tests answer a card).
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                cardChecks++
                beforeCheck?.invoke()
                val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(paneJson("p1")))
                if (occupantNow != m.groupValues[1] || !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], "codex")) {
                    cardChecksRefused++
                    return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
                }
                var out = ""
                var last = ok("")
                for (part in m.groupValues[3].split(" && ")) {
                    last = if (part.startsWith("echo ")) ok(part.removePrefix("echo ") + "\n") else immediate(part, timeoutSeconds, expectedConnection)
                    out += last.out
                    if (last.exit != 0) break
                }
                return last.copy(out = out)
            }
            Regex("""'pane' 'get' '([^']+)'""").find(command)?.let { m ->
                paneGets++
                return ok("""{"result":{"pane":${paneJson(m.groupValues[1])}}}""")
            }
            Regex("""'pane' 'read' '([^']+)' '--source' 'recent'""").find(command)?.let { return ok(recent ?: frame) }
            Regex("""'pane' 'read' '([^']+)' '--source' 'visible'""").find(command)?.let { visibleReads++; return ok(frame) }
            Regex("""'pane' 'send-keys' '([^']+)' (.*)""").find(command)?.let { m ->
                sent += m.groupValues[2].replace("'", "")
                afterSend?.let { frame = it }
                return ok("")
            }
            Regex("""'pane' 'send-text' '([^']+)' (.*)""").find(command)?.let { m ->
                sent += "text:" + m.groupValues[2].removeSurrounding("'")
                return ok("")
            }
            return ok("")
        }

        private fun paneJson(id: String): String {
            val p = listed.firstOrNull { it.id == id } ?: listed.first()
            return """{"pane_id":"${p.id}","workspace_id":"${p.workspaceId}","tab_id":"${p.tabId}","agent":"${p.agent}","agent_status":"${when (p.status) {
                Status.IDLE -> "idle"; Status.DONE -> "done"; Status.WORKING -> "working"; else -> "blocked"
            }}","cwd":"${p.cwd}","terminal_id":${p.terminalId?.let { "\"$it\"" } ?: "null"},"scroll":{"offset_from_bottom":${p.scrollOffset ?: 0}}}"""
        }

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    private companion object {
        const val SERVER = "fixture-q"

        fun command(arg: String) = """
            Would you like to run the following command?
            ${'$'} echo $arg
            › 1. Yes, proceed (y)
              2. No, and tell Codex what to do differently (esc)
            Press enter to confirm or esc to cancel
        """.trimIndent()
    }
}
