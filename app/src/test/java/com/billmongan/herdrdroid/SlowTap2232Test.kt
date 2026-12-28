package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardMatrix2215
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * 2.2.32 (the user, 2026-12-22: "Not sent the question may be new please fix"): the question that is still open takes a tap
 * however long the person read or typed. Lines that move by themselves, another width and a new connection are no sign
 * of a new question. Another tool call is one, and a fresh one-time Yes requires identical, complete request details.
 *
 * The dialogs are captures; the rows above the permission prompt are invented.
 */
@RunWith(AndroidJUnit4::class)
class SlowTap2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { path }.readText()
    private fun menu(name: String) = res("captures/hd2232/typed-answer/$name.ansi")

    private val dialog = res("reverify-2219/perm-before.visible.ansi").split("\n").let { rows ->
        rows.drop(rows.indexOfFirst { "────────" in it }).joinToString("\n")
    }
    private val work = (1..12).map { "● Looked at part $it of the folder and wrote its size down for the table." }

    /** The permission prompt under [above], while [agents] background agents have worked for [seconds]. */
    private fun asks(agents: Int = 7, seconds: Int = 12, above: List<String> = work) = (above + listOf(
        "✻ Waiting for $agents background agents to finish", "● $agents background agents running (↓ to manage)",
        "   ├ Sizes · ${seconds / 4} tool uses", "   └ Dates · ${seconds / 6} tool uses",
        "✻ Counting… (${seconds}s · ↓ ${seconds * 3} tokens)", "")).joinToString("") { "$it\r\n" } + dialog

    private fun run(frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try {
            f.reconnected(); f.foreground(true)
            AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
            f.vm.holdReconnectForTest()
            f.vm.openPane("p1")
            repeat(3) { f.readSelectedPane() }
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun <T> SuccessiveCardAnswerTest.Fixture.put(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<T>).value = value
    }

    private fun SuccessiveCardAnswerTest.Fixture.card(): Prompt =
        checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude")).also { check(it.choices.isNotEmpty()) { "$it" } }

    private fun SuccessiveCardAnswerTest.Fixture.tap(card: Prompt, label: String) {
        val choice = card.choices.first { it.label.startsWith(label) }
        vm.giveCardAnswer("p1", vm.pane("p1"), card, AnswerAct.Pick(choice), choice.label)
    }

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
    }

    private fun slow() = ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
    private fun SuccessiveCardAnswerTest.Fixture.note() = vm.heldAnswer("fixture", "p1")?.note

    @Test fun aSlowTapOnAPermissionPromptGoesWhileAgentsWork() = run(asks()) {
        val card = card()
        slow()
        frame = asks(agents = 5, seconds = 44)
        afterSend = "● Done.\n\n❯ "
        tap(card, "Yes"); settle()
        assertEquals("${note()}", listOf("enter"), sent)
    }

    @Test fun aSlowTapGoesWhenThePaneChangedItsWidth() = run(asks()) {
        val card = card()
        slow()
        frame = asks(seconds = 40, above = work.flatMap { listOf(it.take(40).substringBeforeLast(' '), "  " + it.drop(it.take(40).substringBeforeLast(' ').length + 1)) })
        afterSend = "● Done.\n\n❯ "
        tap(card, "Yes"); settle()
        assertEquals("${note()}", listOf("enter"), sent)
    }

    @Test fun aTapBeforeAReconnectGoesToTheSamePermissionPrompt() = run(asks()) {
        val card = card()
        put("link", Link.RECONNECTING)
        tap(card, "Yes"); settle(600)
        assertEquals(emptyList<String>(), sent)
        frame = asks(agents = 6, seconds = 50)
        afterSend = "● Done.\n\n❯ "
        swapConnection(); reconnected(); settle()
        assertEquals("${note()}", listOf("enter"), sent)
    }

    /** The first was answered at the computer, and the agent asks to run the same command again. */
    @Test fun aFreshYesAnswersIdenticalDetailsOnlyOnce() = run(asks()) {
        val card = card()
        slow()
        frame = asks(seconds = 44, above = work + listOf("  ⎿  a.txt", "     b.txt", "● The list looks short, so once more."))
        tap(card, "Yes"); settle()
        assertEquals(listOf("enter"), sent)
    }

    /** The app itself saw the first one close while the answer waited, so rows that look the same prove nothing. */
    @Test fun aFreshYesCanFollowAClosedPromptWithIdenticalDetails() = run(asks()) {
        val card = card()
        put("link", Link.RECONNECTING)
        tap(card, "Yes"); settle(600)
        assertEquals(AnswerPhase.HELD, vm.heldAnswer("fixture", "p1")?.phase)
        vm.questionClosed("fixture", checkNotNull(vm.pane("p1")).copy(status = Status.WORKING), "● Done.\n\n❯ ")
        swapConnection(); reconnected(); settle()
        assertEquals(listOf("enter"), sent)
    }

    /** A menu approves nothing: its own words and choices are enough, whatever stands above it. */
    @Test fun aSlowTapOnAMenuNeedsNoRowsAbove() = run(menu("b1-0open")) {
        val card = card()
        slow()
        frame = menu("b1-0open").replace("Sample", "Another job")
        afterKeys = { k -> if (k == "enter") menu("b1-3after") else null }
        tap(card, "\$240"); settle()
        assertEquals("${note()}", listOf("enter"), sent)
    }

    @Test fun collapsedToolOutputChangesTheRowsButNotTheRequest() = run(asks()) {
        val card = card()
        val collapsed = res("chat-robust-2219/claude-single-flash-fix-bg.ansi").lineSequence()
            .first { "ctrl+o to expand" in it }
        slow()
        frame = asks(above = work.dropLast(3) + collapsed)
        val before = com.billmongan.herdrdroid.herdr.rowsAboveAsk(asks(), card)
        val after = com.billmongan.herdrdroid.herdr.rowsAboveAsk(frame, card)
        assertEquals(false, com.billmongan.herdrdroid.herdr.sameAskInstance(before, after))
        afterSend = "● Done.\n\n❯ "
        tap(card, "Yes"); settle()
        assertEquals(listOf("enter"), sent)
    }

    @Test fun changingOnlyTheCommandSendsNothing() = run(asks()) {
        val card = card()
        slow()
        frame = asks().replace("ls -1", "ls -a")
        tap(card, "Yes"); settle()
        assertEquals(emptyList<String>(), sent)
    }

    private fun swap(text: String, a: String, b: String) = text.replace(a, "\u0001").replace(b, a).replace("\u0001", b)
    private fun plain(rows: String) = work.joinToString("") { "$it\r\n" } + rows

    /** 2.3.4: the options stand in another order. The answer goes to the same words, wherever they are now. */
    @Test fun anAnswerFollowsItsOptionToAnotherPlace() {
        val one = menu("b1-0open").lines().filterNot { "it so nothing is billed." in it }.joinToString("\n")
            .replace("I raise the limit so the desks can use the full \$240, still stopping just short of", "I raise the limit.")
        run(one) {
            val card = card()
            assertEquals("2", card.choices.single { it.label == "Whole spring allotment" }.keys)
            frame = swap(swap(one, "\$240 was left on Mar 14", "Whole spring allotment"), "I raise the limit.", "I leave the ledger as it is and use the last \$30.50.")
            afterKeys = { k -> if (k == "enter") menu("b1-3after") else null }
            tap(card, "Whole spring"); settle()
            assertEquals("${note()}", listOf("enter"), sent)
        }
        run(plain(dialog)) {
            val card = card()
            frame = plain(swap(dialog, "Yes", "No"))
            afterSend = "● Done.\n\n❯ "
            tap(card, "No"); settle()
            assertEquals("${note()}", listOf("enter"), sent)
        }
    }

    /** 2.3.4: the pane got narrower and its text wraps in other places. */
    @Test fun anAnswerGoesToAQuestionThatWrapsElsewhere() = run(asks()) {
        val card = card()
        val narrow = dialog.replace("List files in current directory, one per line", "List files in current\r\n directory, one per line")
        check(narrow != dialog)
        frame = plain(narrow)
        afterSend = "● Done.\n\n❯ "
        tap(card, "Yes"); settle()
        assertEquals("${note()}", listOf("enter"), sent)
    }

    /** 2.3.4: one other character, the next command or no such option: nothing goes, and the card says what is different. */
    @Test fun aQuestionThatDiffersGetsNothingAndSaysWhatIsDifferent() {
        for ((next, said) in listOf(
            dialog.replace("ls -1", "ls -2") to "The request is different now.",
            dialog.replace("ls -1", "rm -r out") to "The request is different now.",
            dialog.replace("from command line arguments", "from the project settings") to "The request is different now.",
            dialog.replace("Yes", "Yes, and don't ask again") to "The options are different now.")) run(asks()) {
            val card = card()
            frame = plain(next)
            tap(card, "Yes")
            fun changed() = vm.carriedChange ?: vm.heldAnswer("fixture", "p1")?.changed
            check(next != dialog)
            runCatching { drainWithTime { changed() != null } }
            assertEquals("$next: ${vm.heldAnswer("fixture", "p1")?.note} ${vm.notice} live=${vm.cardParse("p1", plain(next))} $card", said, changed())
            settle()
            assertEquals(emptyList<String>(), sent)
        }
    }

    @Test fun everyChangeChecksTheWholeRequestAndTheScopeOfTheTap() = run(asks()) {
        val p = card()
        val pane = checkNotNull(vm.pane("p1"))
        val menuCard = checkNotNull(vm.cardParse("p1", menu("b1-0open")))
        vm.transcriptPane = "p1"
        put("transcriptItems", asked("second"))
        for (change in listOf("call", "closed", "rows")) {
            fun checkTap(expected: Boolean, shown: Prompt = p, live: Prompt = shown,
                         act: AnswerAct = AnswerAct.Pick(shown.choices.first()),
                         gone: Boolean = false, old: Boolean = false, other: Boolean = false) {
                val answer = HeldAnswer("fixture", if (other) pane.copy(agent = "other") else pane, shown, act, "tap")
                answer.call = if (change == "call") "first" else null
                answer.closed = change == "closed"
                answer.above = if (change == "rows") emptyList() else work
                answer.mayHaveGone = gone
                val attempt = AnswerAttempt().also { it.of = answer; it.toProve = answer }
                if (old) ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
                val accepted = try {
                    kotlinx.coroutines.runBlocking { vm.proveAsk(attempt, live) { asks() } }
                    attempt.toProve == null
                } catch (_: AskIsNew) { false }
                assertEquals("$change $act gone=$gone old=$old other=$other", expected, accepted)
            }
            checkTap(true)
            checkTap(true, act = AnswerAct.Pick(p.choices.last()))
            checkTap(true, menuCard)
            checkTap(false, old = true)
            val denial = p.choices.last().copy(label = "No, reject (type to add feedback)")
            checkTap(true, p.copy(choices = listOf(denial)), old = true)
            checkTap(false, other = true)
            checkTap(false, gone = true)
            checkTap(false, p.copy(clipped = true))
            checkTap(false, live = p.copy(terminalReview = true))
            checkTap(false, live = p.copy(topOffScreen = true))
            checkTap(false, p.copy(parts = null))
            checkTap(false, live = p.copy(parts = null))
            val parts = checkNotNull(p.parts)
            checkTap(false, live = p.copy(parts = parts.copy(blocks = parts.blocks.map { it.copy(text = it.text + " ") })))
            checkTap(false, p.copy(parts = parts.copy(blocks = emptyList())))
            checkTap(false, act = AnswerAct.Typed(p.choices.last(), "words"))
            for (label in listOf("Always", "Yes, don't ask again", "Approve everything", "Yes for this session")) {
                checkTap(false, p.copy(choices = listOf(p.choices.first().copy(label = label))))
            }
            put("locked", true)
            try { checkTap(false) } finally { put("locked", false) }
        }
    }

    /** Exercise the last write guard with real parser output from each agent. */
    @Test fun everyAgentCanUseItsOwnApprovalOrRefusalAfterOutputGrows() = run(asks()) {
        val examples = mapOf(
            "screens/agy/captured-2.2.12-ci/cmd-approval-134" to "Yes, run command",
            "screens/claude/captured-2.1.332-webfetch-approval/screen" to "No, and tell Claude what to do differently (esc)",
            "screens/codex/captured-2026-11-13/run-command" to "No, and tell Codex what to do differently (esc)",
            "screens/copilot/captured-2.2.12-ci/hook-permission-134" to "No (Esc to stop)",
            "screens/freehand/captured-2.2.20/undo-mid" to "No, keep them",
            "captures/grok-4.7-2213/grok-prompt-permission-rule" to "No, reject (type to add feedback)",
            "captures/hd2215-cards/hermes/dangerous-cmd-2256-134x47" to "Allow once",
            "captures/hd2217-junie/fixture-permission" to "Deny",
            "screens/kiro/captured-2026-11-13/shell-approval" to "No (Tab to edit)",
            "screens/muse/captured-2026-11-15/command-approval" to "Abort the entire command (esc)",
            "screens/omp/captured-2.2.12-ci/allow-bash-134" to "Deny",
            "captures/hd2215/opencode/34-approval-sudo" to "Reject",
            "screens/pi/live-2026-11-29-gate/options-two-spaces-134" to "No · (stop the run)",
            "captures/hd2215-submit/vibe/live-dialog-1" to "Deny")
        val sources = CardMatrix2215.sources().associateBy { it.id }
        val failures = mutableListOf<String>()
        for ((id, label) in examples) {
            val source = sources.getValue(id)
            liveAgent = source.agent
            status(Status.NEEDS_YOU)
            val shown = checkNotNull(kotlinx.coroutines.runBlocking { CardMatrix2215.card(source) }) { id }
            val live = checkNotNull(CardMatrix2215.fresh(source.raw, source.agent, shown)) { id }
            val row = shown.choices.single { it.label == label }
            val a = HeldAnswer("fixture", checkNotNull(vm.pane("p1")), shown, AnswerAct.Pick(row), label)
            a.above = work
            slow()
            val attempt = AnswerAttempt().apply { of = a; toProve = a }
            var sends = 0
            try {
                kotlinx.coroutines.runBlocking { vm.proveAsk(attempt, live) { "More output\n" + source.raw } }
                repeat(2) { attempt.writing(); sends++ }
            } catch (_: AskIsNew) { /* A second send must stop. */ }
            if (sends != 1) failures += "$id $label sent $sends"
        }
        assertEquals(emptyList<String>(), failures)
    }

    /** 2.3.0 audit: Codex shows only the path of an edit, so two edits of one file read alike. A Yes must not follow. */
    @Test fun aYesForOneFileEditNeverAnswersAnother() = run(asks()) {
        assertEquals("a shell command says all of it", false, changesFiles(card()))
        val source = CardMatrix2215.sources().single { it.id == "screens/codex/captured-2026-11-14/edit-approval" }
        liveAgent = source.agent
        status(Status.NEEDS_YOU)
        val shown = checkNotNull(kotlinx.coroutines.runBlocking { CardMatrix2215.card(source) })
        assertEquals(true, changesFiles(shown))
        val live = checkNotNull(CardMatrix2215.fresh(source.raw, source.agent, shown))
        fun sends(row: com.billmongan.herdrdroid.herdr.Choice): Boolean {
            val a = HeldAnswer("fixture", checkNotNull(vm.pane("p1")), shown, AnswerAct.Pick(row), row.label)
            a.above = work
            val attempt = AnswerAttempt().apply { of = a; toProve = a }
            return try {
                kotlinx.coroutines.runBlocking { vm.proveAsk(attempt, live) { "Another edit\n" + source.raw } }
                true
            } catch (_: AskIsNew) { false }
        }
        assertEquals("a Yes", false, sends(shown.choices.single { it.label.startsWith("Yes, proceed") }))
        assertEquals("a No approves nothing", true, sends(shown.choices.single { it.label.startsWith("No, and tell Codex") }))
    }

    /** Every captured approval: one that asks for a change to a file is known as such, a command never is. */
    @Test fun onlyFileChangesCountAsSuch() {
        val seen = CardMatrix2215.sources().mapNotNull { s -> kotlinx.coroutines.runBlocking { CardMatrix2215.card(s) }?.takeIf { !isMenu(it) && it.parts != null }?.let { s.id to it } }
        val edits = seen.filter { (_, p) -> Regex("(?i)(make|to) (this|the following) edits?|Do you want to edit |Allow changes in this file|Allow creation of this file").containsMatchIn(p.question) }
        val commands = seen.filter { (_, p) -> Regex("(?i)run (the following|this) command|Do you want to run this").containsMatchIn(p.question) && p.parts?.command.orEmpty().let { ' ' in it } }
        check(edits.isNotEmpty() && commands.size > 5) { "${edits.size} ${commands.size}" }
        assertEquals(emptyList<String>(), edits.filterNot { changesFiles(it.second) }.map { it.first })
        assertEquals(emptyList<String>(), commands.filter { changesFiles(it.second) }.map { it.first })
    }

    private val words = "it was a separate allotment, because the shop's plan changed for a week"

    private fun SuccessiveCardAnswerTest.Fixture.type(card: Prompt) {
        val draft = AppViewModel.ChatAnswerDraft(vm.paneTextTarget, card, card.choices.single { isTypedAnswerChoice(it.label) }).withText(words)
        vm.setChatAnswerDraft("fixture", "p1", draft)
        assertEquals(true, vm.giveTypedAnswer("fixture", vm.pane("p1"), card, draft))
        settle(4_000)
    }

    @Test fun wordsTypedSlowlyGoToTheMenuThatIsStillOpen() = run(menu("b1-0open")) {
        val card = card()
        slow()
        frame = menu("b1-0open").replace("Sample", "Another job")
        afterKeys = { k -> when (k) { "down down down" -> menu("b1-1focus"); "enter" -> menu("b1-3after"); else -> null } }
        afterTextFn = { menu("b1-2typed") }
        type(card)
        assertEquals("${note()}", listOf("down down down", "text:$words", "enter"), sent.map { it.replace("'\"'\"'", "'") })
        assertNull("the words went, so the box is empty", vm.chatAnswerDraft("fixture", "p1"))
    }

    private fun asked(id: String) = listOf<Item>(ToolItem(id, id, "AskUserQuestion", "AskUserQuestion", "ask",
        res("captures/hd2232/typed-answer/ask2.json"), null, null, null, ToolState.RUNNING))

    /** Another call with the same words is another question; the words typed stay for it. */
    @Test fun anotherCallGetsNothingAndTheWordsStay() = run(menu("b1-0open")) {
        vm.transcriptPane = "p1"
        put("transcriptItems", asked("first"))
        val card = card()
        slow()
        // Given to the first call; the log shows the second one open by the time it goes.
        vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card,
            AnswerAct.Typed(card.choices.last(), words), words).also { it.call = "first"; it.above = emptyList(); put("transcriptItems", asked("second")) })
        settle()
        assertEquals(emptyList<String>(), sent)
        assertEquals("This is a new request. Your choice is marked: tap to send.", note())
        assertEquals(words, vm.chatAnswerDraft("fixture", "p1")?.text)
    }
}
