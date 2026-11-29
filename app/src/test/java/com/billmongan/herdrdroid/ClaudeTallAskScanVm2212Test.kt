package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CLAUDE_CHECKBOX_ACTION
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.ScanArrow
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TallAskScanSource
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.claudeAskFooterStart
import com.billmongan.herdrdroid.herdr.claudeAskTab
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class ClaudeTallAskScanVm2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun corpus(path: String): String =
        checkNotNull(javaClass.getResource("/claudecorpus/$path")) { path }.readText()

    private class SlidingDialog(fullAnsi: String, initialClippedAnsi: String, initialFocus: Int) {
        private val fullLines = fullAnsi.lines().dropLastWhile { stripAnsi(it).isBlank() }
        private val fullPlain = fullLines.map { stripAnsi(it).trimEnd() }
        private val footerStart = claudeAskFooterStart(fullPlain)
        private val footer = fullLines.subList(footerStart, fullLines.size)
        private val tabIdx = (footerStart - 1 downTo 0).first { claudeAskTab(fullPlain[it]) }
        private val body = fullLines.subList(tabIdx, footerStart).dropLastWhile { stripAnsi(it).isBlank() }
        private val cap = claudeAskFooterStart(initialClippedAnsi.lines().dropLastWhile { stripAnsi(it).isBlank() }.map { stripAnsi(it).trimEnd() }) - 1
        private val optIndices = body.indices.mapNotNull { idx ->
            val p = stripAnsi(body[idx]).trimEnd()
            Regex("""^\s*[❯›]?\s*(\d{1,2})\.\s+\S.*$""").matchEntire(p)?.let { it.groupValues[1] to idx }
                ?: Regex("""^\s*[❯›]?\s*(Next|Submit)\s*$""").matchEntire(p)?.let { CLAUDE_CHECKBOX_ACTION to idx }
        }
        var focusPos: Int = optIndices.indexOfFirst { it.first == initialFocus.toString() }.coerceAtLeast(0)
        private var viewTop: Int = (body.size - cap).coerceAtLeast(0)

        fun render(): String {
            val sliceEnd = minOf(body.size, viewTop + cap)
            val focusedRow = optIndices[focusPos].second
            val visible = (viewTop until sliceEnd).map { i ->
                val raw = body[i]
                if (optIndices.any { it.second == i }) {
                    val cleared = Regex("""^((?:\u001B\[[0-9;]*m)*)[❯›](?=(?:\u001B\[[0-9;]*m)*\s)""").replaceFirst(raw, "$1 ")
                    if (i == focusedRow) {
                        val prefix = Regex("""^((?:\u001B\[[0-9;]*m)*)""").find(cleared)?.value.orEmpty()
                        val rest = cleared.substring(prefix.length)
                        if (rest.startsWith(" ")) "$prefix❯${rest.substring(1)}" else "$prefix❯ $rest"
                    } else cleared
                } else raw
            }
            val up = viewTop
            val down = body.size - sliceEnd
            val ind = when {
                up > 0 && down > 0 -> listOf(" ↑ $up more lines · ↓ $down more lines")
                up > 0 -> listOf(" ↑ $up more lines")
                down > 0 -> listOf(" ↓ $down more lines")
                else -> emptyList()
            }
            return (visible + ind + footer).joinToString("\n")
        }

        fun sendKey(key: String) {
            when (key) {
                "up" -> if (focusPos > 0) focusPos--
                "down" -> if (focusPos < optIndices.lastIndex) focusPos++
                else -> return
            }
            val rowIdx = optIndices[focusPos].second
            if (focusPos == 0) viewTop = 0
            else if (rowIdx < viewTop) viewTop = if (rowIdx <= 2) 0 else rowIdx
            else if (rowIdx >= viewTop + cap) viewTop = (rowIdx - cap + 1).coerceAtLeast(0)
        }
    }

    @Test fun readPaneScansMultiSelect60x21OnceCachesResultAndAnswersThroughCardGuard() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }

        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        // Automatic reads must stay review-only and emit zero arrow keys.
        assertTrue("automatic readPane must send zero arrows: $sent", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
        val reviewCard = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertTrue(reviewCard.terminalReview)
        assertTrue(reviewCard.topOffScreen)

        // Explicit user scan runs once, restores focus, caches, and allows guarded answering.
        assertTrue(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        val scanRec = checkNotNull(vm.lastTallAskScan("p1"))
        assertEquals(TallAskScanSource.ARROW_SCAN, scanRec.source)
        assertTrue(scanRec.restoredVerified)
        assertEquals("recovered", scanRec.outcome)
        assertTrue("scan only used up/down arrows: ${scanRec.steps}", scanRec.steps.all { it == "up" || it == "down" })
        assertEquals(5, dialog.focusPos)

        val scanCountAfterTap = sent.size
        assertTrue(scanCountAfterTap > 0)
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertEquals(scanCountAfterTap, sent.size)

        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse(card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
        assertTrue(card.multi)
        assertEquals("Which extra details should a card carry?", card.question)
        assertEquals(5, card.choices.size)
        assertEquals("5", card.selected)
        assertTrue(card.choices[0].description!!.contains("Agent. This option is described at length"))

        sent.clear()
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.answerChoice("p1", card, card.choices[1], target = target)
        settle()
        assertEquals(listOf("up up up up space"), sent)
    }

    @Test fun questionsViewScansSingleSelectRestoresExactFrameAndRefusesIfOccupantChanges() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t1-60.visible.ansi"), corpus("q3-longdesc/t1-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { key -> dialog.sendKey(key) }

        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue("automatic Questions refresh must send zero arrows: $sent", sent.isEmpty())
        val reviewEntry = vm.questionsFeed.entries.single()
        val reviewPrompt = checkNotNull(reviewEntry.prompt)
        assertTrue(reviewPrompt.terminalReview)
        assertTrue(reviewPrompt.topOffScreen)
        assertNull(reviewEntry.target)

        assertTrue(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        val countAfterScan = sent.size
        assertTrue(countAfterScan > 0)
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals(countAfterScan, sent.size)

        val entry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, entry.state)
        val prompt = checkNotNull(entry.prompt)
        assertFalse(prompt.terminalReview)
        assertTrue(prompt.recoveredClaudeAsk)
        assertNotNull(entry.target)
        assertEquals("How should cards show long questions?", prompt.question)
        assertEquals("5", prompt.selected)
        assertEquals(4, dialog.focusPos)

        sent.clear()
        answer(entry, choiceIndex = 2)
        assertEquals(listOf("up up enter"), sent)

        // Occupant change during explicit scan aborts and falls back to review-only
        vm.questionsFeed.hide()
        vm.questionsFeed.show()
        sent.clear()
        val stuckDialog = SlidingDialog(corpus("q3-longdesc/t2-60.visible.ansi"), corpus("q3-longdesc/t2-60x21.visible.ansi"), initialFocus = 4)
        dynamicScreen = { stuckDialog.render() }
        onKeySent = { _ -> sessionId = "other-session" }
        runBlocking { vm.questionsFeed.refreshNow() }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        runBlocking { vm.questionsFeed.refreshNow() }
        val changedEntry = vm.questionsFeed.entries.singleOrNull()
        assertTrue("occupant change mid-scan must not expose an answerable target", changedEntry == null || changedEntry.target == null || changedEntry.prompt?.terminalReview == true)
    }

    @Test fun presentAppDraftRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        vm.setComposerDraft("p1", "unfinished message")
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("app draft must refuse scan with zero sends", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))

        vm.setComposerDraft("p1", "")
        vm.noteVoiceComposerDraft("fixture-g8", "p1", true)
        runBlocking { vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("voice composer draft must refuse scan with zero sends", sent.isEmpty())
        assertNull(vm.lastTallAskScan("p1"))
    }

    @Test fun presentScreenDraftOrCompetingDialogRefusesAutoScanWithZeroSends() = fixture {
        val clipBase = corpus("q3-longdesc/t1-60x21.visible.txt")
        val withBoundedDraft = "────────────────────────\n❯ typed draft in box\n────────────────────────\n$clipBase"
        dynamicScreen = { withBoundedDraft }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("screen draft box must refuse scan with zero sends", sent.isEmpty())

        val withUnboxedDraft = "❯ typed draft\n$clipBase"
        dynamicScreen = { withUnboxedDraft }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("unboxed non-option draft row must refuse scan with zero sends", sent.isEmpty())

        val withCompetingDialog = "Do you want to proceed?\n$clipBase"
        dynamicScreen = { withCompetingDialog }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("competing dialog must refuse scan with zero sends", sent.isEmpty())
    }

    @Test fun missingRemoteGuardRefusesAutoScanWithZeroSends() = fixture {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        assertNull(vm.tallAskCardGuard(null, dialog.render()))
        assertNull(vm.tallAskCardGuard("", dialog.render()))
        assertNull(vm.tallAskCardGuard("abcd", "bad\u0000screen"))

        // Remote pane_get omits scroll offset -> cardPaneGuarded returns null -> 0 sends
        omitScrollInPaneGet = true
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("missing remote scroll/guard must refuse scan with zero sends", sent.isEmpty())

        // Non-TUI / core backend without remote card guard must refuse scan with zero sends
        omitScrollInPaneGet = false
        setBackend(Backend.CORE)
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertTrue("core backend without remote guard must refuse scan with zero sends", sent.isEmpty())
    }

    @Test fun nearEdgeLabelMatchesAcrossChatQuestionsAndFreshAnswerGuarded() = fixture {
        val label1 = "Configure profile behavior without extra prompts."
        // Inject a spoofed U+2060 on tab 2 ("Notify"); live ANSI highlight is on tab 1 ("Choice").
        val rawScreen = listOf(
            "─".repeat(58),
            "←  \u001B[38;5;15m\u001B[48;5;153m ☐ Choice \u001B[39m\u001B[49m  \u2060☐ Notify  ☐ Submit  →",
            "",
            "Which mode should apply?",
            "",
            "\u001B[39m❯ 1. $label1\u001B[39m",
            "     \u001B[90mLazy.\u001B[39m",
            "  2. Keep existing settings",
            "     \u001B[90mStay put.\u001B[39m",
            "  3. Type something.",
            "  4. Chat about this",
            "",
            "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
        ).joinToString("\n")
        dynamicScreen = { rawScreen }

        // 1) Chat path uses styled sanitized text.
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val chatCard = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertEquals(label1, chatCard.choices[0].label)
        assertEquals("Lazy.", chatCard.choices[0].description)
        assertEquals("Choice", chatCard.shownParts().tabs.single { it.current }.title)

        // 2) Questions view path uses the same styled sanitized text (and strips spoofed U+2060).
        vm.screen = Screen.Questions
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, entry.state)
        val qPrompt = checkNotNull(entry.prompt)
        assertEquals(label1, qPrompt.choices[0].label)
        assertEquals("Lazy.", qPrompt.choices[0].description)
        assertEquals("Choice", qPrompt.shownParts().tabs.single { it.current }.title)

        // 3) Answer send (freshAnswerGuarded) matches the styled parse and sends instead of refusing "card updated".
        answer(entry, choiceIndex = 1)
        assertEquals(listOf("down enter"), sent)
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

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-g8", name = "FixtureG8", host = "127.0.0.1", port = 1, user = "fixg8", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var sessionId: String = "s1"
        var dynamicScreen: () -> String = { "Idle" }
        var onKeySent: ((String) -> Unit)? = null
        val sent = mutableListOf<String>()
        var scrolled = 0
        var omitScrollInPaneGet = false

        fun setBackend(backend: Backend) {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, backend, null, this))
        }

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = scrolled, terminalId = "t1", sessionId = sessionId)))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun answer(e: QuestionEntry, choiceIndex: Int) {
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            vm.answerChoice("p1", p, p.choices[choiceIndex], target = t, feedback = { vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) })
            settle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
            """.trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val screenNow = dynamicScreen()
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                val occupantNow = cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !cardGuardScreenMatches(screenNow, m.groupValues[2], "claude")) {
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
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$pane}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(dynamicScreen())
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(dynamicScreen())
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    val keys = command.substringAfter("'p1' ").replace("'", "").trim()
                    sent += keys
                    keys.split(' ').forEach { onKeySent?.invoke(it) }
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() = if (omitScrollInPaneGet) {
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","agent_session":{"kind":"id","agent":"claude","value":"$sessionId"}}"""
        } else {
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","agent_session":{"kind":"id","agent":"claude","value":"$sessionId"},"scroll":{"offset_from_bottom":$scrolled}}"""
        }
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
        private fun fail(msg: String): Nothing = throw AssertionError(msg)
    }
}
