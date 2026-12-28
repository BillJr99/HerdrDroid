package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.ClaudeCompactAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * 2.3.1: a written answer is spent once its Enter went or may have gone, for every agent, as Copilot's and Grok's are
 * since 2.2.15 ([FreeText2215Test]). While Enter surely did not go, the words stay. The screens are captures (OpenCode's is
 * a reconstruction); what happens to the link and to the reads is simulated.
 */
@RunWith(AndroidJUnit4::class)
class WriteInSpend231Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    /** One agent's failure does not hide the next one's. */
    @get:Rule val failures = ErrorCollector()
    private fun each(cases: List<Case>, check: (Case) -> Unit) = cases.forEach { c -> failures.checkSucceeds { check(c) } }

    private fun res(n: String) = checkNotNull(javaClass.getResource(n)) { n }.readText()
    private fun agy(n: String) = res("/screens/agy/captured-2214-cross-harness/$n.ansi").trimEnd()
    private fun menu(n: String) = res("/captures/hd2232/typed-answer/$n.ansi")

    /** What happens at the Enter that submits the answer. */
    private enum class At {
        /** Enter goes and the screen stays as it was. */
        NOTHING_CHANGES,
        /** Enter goes and the next read fails. */
        READ_FAILS,
        /** Enter goes and the command's acknowledgement is lost. */
        NO_ACK,
        /** The link drops after the command started. */
        LINK_AFTER,
        /** The link drops before the command started. */
        LINK_BEFORE,
        /** The check on the computer finds another screen. */
        REFUSED,
    }

    private class Case(val name: String, val agent: String, val open: String, val words: String, val before: List<String>,
        /** The screen after each key before the text, and with the text in. */
        val keys: Map<String, String>, val typed: String, val row: (Prompt) -> Choice?,
        /** The text and its Enter are one command. */
        val oneWrite: Boolean = false, val log: String? = null, val status: Status = Status.NEEDS_YOU)

    private val claude = Case("claude", "claude", menu("b1-0open"), "it was a separate allotment, because the shop's plan changed for a week",
        listOf("down down down"), mapOf("down down down" to menu("b1-1focus")), menu("b1-2typed"),
        { p -> p.choices.single { isTypedAnswerChoice(it.label) } }, log = "ask2")
    private val edited = res("/screens/claude/captured-2.1.335-typed-edit/typed.ansi").replace("☐ Color", "☒ Color")
    private val claudeEdit = Case("claude, an earlier answer", "claude", res("/screens/claude/captured-2.1.335-typed-edit/back.ansi"), "Orange sample",
        listOf("down down", "ctrl+u"), mapOf("down down" to edited, "ctrl+u" to edited.replace("Violet sample", "Type something.")),
        edited.replace("Violet sample", "Orange sample"), { p -> p.choices.single { it.label == "Type something." } })
    private val agyCase = Case("agy", "agy", agy("question"), "purple", listOf("down down down", "enter"),
        mapOf("down down down" to agy("write-in-focused"), "enter" to agy("write-in-open")), agy("write-in-typed"),
        { p -> p.choices.single { it.label == "Write-in..." } })
    private val codexQueue = res("/screens/codex/derived-2.2.15-queued-question/picker.txt")
    private val codexQueued = Case("codex, a queued question", "codex", res("/screens/codex/derived-2.2.15-queued-question/queued.txt"),
        "Rotate it but keep a copy", listOf("shift+left", "down down"),
        mapOf("shift+left" to codexQueue, "down down" to codexQueue.replace("› 1.", "  1.").replace("    3. Other", "  › 3. Other")),
        res("/screens/codex/derived-2.2.15-queued-question/picker-other-typed.txt"), { p -> p.choices[2] })
    private val codexNotes = Case("codex, notes", "codex", res("/captures/hd2214-keys/codex/08-on-none.ansi"), "a tiger", listOf("tab"),
        mapOf("tab" to res("/captures/hd2214-keys/codex/09-tab-notes.ansi")), res("/captures/hd2214-keys/codex/10-typed-note.ansi"),
        { p -> p.choices.single { it.label == "None of the above" } }, oneWrite = true)
    private val hermes = res("/captures/hd2215-submit/hermes/long-other-editor.ansi").let {
        Case("hermes", "hermes", it, "Anna does it", emptyList(), emptyMap(), it, { null }, oneWrite = true, status = Status.DONE) }
    private val openCode = listOf("", "  Which database should the fixture use?", "", "  \u001B[44m1. SQLite\u001B[0m", "     Local database",
        "  2. Postgres", "     Server database", "  3. Type your own answer", "", "  ↑↓ select  enter submit  esc dismiss", "").joinToString("\n") { "┃$it" }.let { q ->
        val open = q.replace("┃  ↑↓ select  enter submit  esc dismiss", "┃  enter submit  esc close")
        Case("opencode", "opencode", q, "MariaDB", listOf("3"), mapOf("3" to open), open,
            { p -> Choice("Type your own answer", checkNotNull(p.openCodeCustom), false) }, oneWrite = true) }
    private val ompForm = res("/screens/omp/live-2026-11-29-form/form-text-field.visible.txt").let { form ->
        val value = "REVIEW READY omp corpus-final2 SHIP|BLOCK"
        val empty = form.replace(value, " ".repeat(value.length))
        Case("omp, a form", "omp", form, "another value", listOf("ctrl+e ctrl+u"), mapOf("ctrl+e ctrl+u" to empty), empty,
            { p -> p.choices.single { it.keys == "omp-form:edit" } }, oneWrite = true) }
    private val all get() = listOf(claude, claudeEdit, agyCase, codexQueued, codexNotes, hermes, openCode, ompForm)

    private fun on(c: Case, body: SuccessiveCardAnswerTest.Fixture.(Prompt) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(c.agent, c.open)
        try {
            c.log?.let { log ->
                f.vm.transcriptPane = "p1"
                val state = AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(f.vm)
                @Suppress("UNCHECKED_CAST")
                (state as MutableState<List<Item>>).value = listOf(ToolItem("ask", "ask", "AskUserQuestion", "AskUserQuestion", "ask",
                    res("/captures/hd2232/typed-answer/$log.json"), null, null, null, ToolState.RUNNING))
            }
            f.foreground(true)
            f.status(c.status)
            repeat(3) { f.readSelectedPane() }
            f.body(checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Agent") ?: f.displayed()) { "${c.name}: no card" })
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The pane of [c], where [at] happens to the Enter that comes after the text. */
    private fun SuccessiveCardAnswerTest.Fixture.act(c: Case, at: At) {
        fun hasText() = sent.any { it.startsWith("text:") }
        afterKeys = { k ->
            if (!hasText()) c.keys[k] else {
                if (at == At.READ_FAILS) afterGuardedVisibleRead = { throw IllegalStateException("read failed after Enter") }
                if (at == At.NO_ACK) failAfterSend = true
                null
            }
        }
        afterTextFn = {
            if (at == At.LINK_AFTER || at == At.LINK_BEFORE) { dropLinkOnKeys = "enter"; dropLinkAfterStart = at == At.LINK_AFTER }
            c.typed
        }
        // The check before the submit: the one after the text, or the one of the text itself.
        if (at == At.REFUSED) beforeCheck = { if (hasText() || c.oneWrite && sent == c.before) frame = "● Something else.\n\n❯ " }
    }

    private class Result(val times: Int, val draftGone: Boolean, val said: String?, val sent: List<String>)

    /** Sends the words from Chat's answer box, then again when the box still holds them. */
    private fun send(c: Case, at: At): Result {
        lateinit var r: Result
        on(c) { card ->
            val target = checkNotNull(vm.cardTarget("p1"))
            val draft = AppViewModel.ChatAnswerDraft(target, card, c.row(card), c.words)
            vm.setChatAnswerDraft("fixture", "p1", draft)
            act(c, at)
            var times = 0
            vm.sendChatAnswerDraft(target, card, draft) { times++ }
            drainWithTime { !vm.answerInFlight("p1") }
            r = Result(times, vm.chatAnswerDraft("fixture", "p1") == null, vm.notice ?: vm.toast, sent.map { it.replace("'\"'\"'", "'") })
        }
        return r
    }

    private fun spends(c: Case, at: At): Result = send(c, at).also { r ->
        val why = "${c.name} $at: ${r.said} ${r.sent}"
        assertEquals(why, c.before + "text:${c.words}" + "enter", r.sent)
        assertEquals("$why: spent once", 1, r.times)
        assertTrue("$why: the box never offers it again", r.draftGone)
    }

    private fun keeps(c: Case, at: At): Result = send(c, at).also { r ->
        val why = "${c.name} $at: ${r.said} ${r.sent}"
        assertFalse(why, r.sent.drop(c.before.size).any { it == "enter" })
        assertEquals("$why: not spent", 0, r.times)
        assertFalse("$why: the words stay", r.draftGone)
        assertNotNull("$why: it says why", r.said)
    }

    // ---- Enter went, or may have ----

    @Test fun aDifferentWriteInQuestionKeepsTheDraftWithoutSending() = on(claude) { card ->
        val draft = AppViewModel.ChatAnswerDraft(vm.cardTarget("p1"), card, claude.row(card), "Green")
        vm.setChatAnswerDraft("fixture", "p1", draft)
        val other = card.copy(question = "Which folder should I use?")
        assertTrue(vm.giveTypedAnswer("fixture", vm.pane("p1"), other, draft))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())
        val kept = checkNotNull(vm.chatAnswerDraft("fixture", "p1"))
        assertEquals(other, kept.prompt)
        assertEquals("Green", kept.text)
    }

    @Test fun aMissedReadKeepsOnlyAnUntouchedResponseForTheOriginalSession() = on(claude) { card ->
        val pane = checkNotNull(vm.pane("p1")).copy(sessionId = "original")
        val a = HeldAnswer("fixture", pane, card, AnswerAct.Typed(claude.row(card), "Green"), "Green")
        val attempt = AnswerAttempt().apply { said = QUESTION_UNVERIFIED_NOTE }
        assertTrue(a.waitForMenu(attempt))
        assertFalse(a.retryTyped(attempt))
        attempt.live = card.copy(question = "Another question?")
        assertFalse(a.waitForMenu(attempt))
        assertFalse(a.retryTyped(attempt))
        attempt.live = null
        attempt.wrote = true
        assertFalse(a.waitForMenu(attempt))
        attempt.wrote = false
        a.closed = true
        assertFalse(a.waitForMenu(attempt))
    }

    @Test fun onlyUntouchedWordsMayGoBackToTheSameMenu() = on(claude) { card ->
        val pane = checkNotNull(vm.pane("p1")).copy(sessionId = "one")
        fun retry(text: String, attempt: AnswerAttempt, prompt: Prompt = card) =
            HeldAnswer("fixture", pane, prompt, AnswerAct.Typed(claude.row(card), text), text).retryTyped(attempt)
        val t = AnswerAttempt().apply { live = card }
        assertTrue(retry("Green", t))
        assertFalse(retry("123456", t))
        assertFalse(retry("Green", t, card.copy(question = "Which other one?")))
        t.wrote = true
        assertFalse(retry("Green", t))
    }

    @Test fun anEnterWithoutAnAcknowledgementSpendsTheAnswerOfEveryAgent() {
        each(all) { c -> assertEquals(c.name, CARD_MAY_HAVE_SENT, spends(c, At.NO_ACK).said) }
    }

    @Test fun aLinkLostAfterTheEnterStartedSpendsTheAnswerOfEveryAgent() = each(all) { spends(it, At.LINK_AFTER) }

    @Test fun aFailedReadAfterTheEnterSpendsTheAnswer() {
        each(listOf(claude, claudeEdit, agyCase, codexQueued)) { spends(it, At.READ_FAILS) }
    }

    /** Nothing on the screen confirms the Enter: spent, and the note says to check. */
    @Test fun anUnconfirmedEnterSpendsTheAnswerAndSaysSo() {
        val notes = mapOf(
            claude to ClaudeCompactAsk.UNCONFIRMED,
            claudeEdit to CLAUDE_ANSWER_UNCONFIRMED,
            agyCase to FREE_TEXT_STILL_SHOWN,
            codexQueued to CODEX_ANSWER_UNCONFIRMED,
        )
        each(notes.keys.toList()) { c -> assertEquals(c.name, notes[c], spends(c, At.NOTHING_CHANGES).said) }
    }

    // ---- Enter surely did not go ----

    @Test fun aLinkLostBeforeTheEnterStartedKeepsTheAnswerOfEveryAgent() = each(all) { keeps(it, At.LINK_BEFORE) }

    @Test fun aRefusalByTheCheckKeepsTheAnswerOfEveryAgent() {
        each(all) { c -> keeps(c, At.REFUSED).let { assertTrue("${c.name}: ${it.said}", it.said.orEmpty().startsWith("Not sent. ")) } }
    }

    /** The first of Antigravity's two Enters only opens its answer box. */
    @Test fun agysOpeningEnterSpendsNothing() = on(agyCase) { card ->
        // Its acknowledgement is lost and the box does not open.
        afterKeys = { k -> if (k == "enter") { failAfterSend = true; null } else agyCase.keys[k] }
        var times = 0
        vm.answerTyped(vm.cardTarget("p1"), card, agyCase.row(card), "purple") { times++ }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "enter"), sent)
        assertEquals(0, times)
        assertEquals(FIELD_UNVERIFIED_NOTE, vm.notice)
    }

    // ---- held answers ([HeldAnswer]) ----

    private fun SuccessiveCardAnswerTest.Fixture.waits() {
        val pass: suspend (Long) -> Unit = { ms -> ShadowSystemClock.advanceBy(Duration.ofMillis(ms)) }
        vm.heldAnswerPause = pass
        vm.submitReceiptPause = pass
    }
    private fun SuccessiveCardAnswerTest.Fixture.held() = vm.heldAnswer("fixture", "p1")
    private fun SuccessiveCardAnswerTest.Fixture.ends() = drainWithTime { held().let { it == null || it.phase == AnswerPhase.DROPPED } }

    /** Given in the Questions view. With [noLink] it waits first, so its own box is gone, and goes once the link is back. */
    private fun give(c: Case, at: At, noLink: Boolean, check: SuccessiveCardAnswerTest.Fixture.(Int) -> Unit) = on(c) { card ->
        // Without the link the app's own pause runs until the link is back: a pause that only moves the clock would use up the hold.
        if (!noLink) waits()
        act(c, at)
        @Suppress("UNCHECKED_CAST")
        if (noLink) (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>).value = Link.RECONNECTING
        var times = 0
        vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, AnswerAct.Typed(c.row(card), c.words), c.words,
            fromQuestions = true, delivered = { times++ }))
        if (noLink) {
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("${held()?.note}", AnswerPhase.HELD, held()?.phase)
            waits()
            swapConnection(); reconnected()
        }
        ends()
        check(times)
    }

    @Test fun aHeldAnswerWhoseEnterWentIsNeverOfferedAgain() {
        each(listOf(claude, agyCase)) { c -> give(c, At.NOTHING_CHANGES, noLink = c === claude) { times ->
            val why = "${c.name}: ${held()?.note} $sent"
            assertEquals(why, 1, sent.drop(c.before.size).count { it == "enter" })
            assertEquals(why, 1, times)
            assertEquals(why, true, held()?.mayHaveGone)
            assertNull("$why: not put back in the answer box", vm.chatAnswerDraft("fixture", "p1"))
            assertNull(why, vm.answerAgain(checkNotNull(held())))
        } }
    }

    /** Antigravity's box shows something else than the words: no Enter, and the words are kept. */
    @Test fun aHeldAgyAnswerThatStopsBeforeItsEnterIsKept() = on(agyCase) { card ->
        waits()
        afterKeys = { k -> agyCase.keys[k] }
        afterTextFn = { agyCase.typed.replace("purple", "purp") }
        var times = 0
        vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, AnswerAct.Typed(agyCase.row(card), "purple"), "purple",
            delivered = { times++ }))
        ends()
        assertEquals(agyCase.before + "text:purple", sent)
        assertEquals("not spent", 0, times)
        assertEquals(FREE_TEXT_NOT_READ_BACK, held()?.note)
        assertEquals("never told as maybe sent", false, held()?.mayHaveGone)
    }

    // ---- the question closed first, so the words go as a message ----

    @Test fun anAnswerThatWentAsAMessageIsSpentWithoutItsAcknowledgement() =
        on(claude.let { Case(it.name, it.agent, res("/screens/claude/captured-2214-robust/first.ansi"), "Compact ledger", emptyList(), emptyMap(), "",
            { p -> p.choices.single { c -> c.label == "Type something." } }) }) { card ->
            val target = checkNotNull(vm.cardTarget("p1"))
            val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices.single { it.label == "Type something." }, "Compact ledger")
            vm.setChatAnswerDraft("fixture", "p1", draft)
            frame = res("/screens/claude/captured-2214-robust/after-cancel.ansi")
            failNextRunUncertain = true
            var times = 0
            repeat(2) {
                vm.sendChatAnswerDraft(target, card, draft) { times++ }
                drainWithTime { !vm.answerInFlight("p1") }
            }
            assertEquals(listOf("text:Compact ledger", "enter"), sent)
            assertEquals(1, times)
            assertNull(vm.chatAnswerDraft("fixture", "p1"))
        }
}
