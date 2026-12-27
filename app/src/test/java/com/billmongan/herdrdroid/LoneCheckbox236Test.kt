package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class LoneCheckbox236Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val names = listOf("0", "1-space", "2-digit3", "3-down-enter", "4-on-typerow", "5-typed", "6-on-submit", "7-after")
    private fun raw(i: Int) = checkNotNull(javaClass.getResource("/captures/lone236/multi-${names[i]}.ansi")).readText()
    private fun parse(s: String) = detectPrompt(s, blocked = true, agent = "claude")
    private fun card(i: Int) = checkNotNull(parse(raw(i))).also { assertTrue("frame $i", it.multi && !it.terminalReview) }

    @Test fun capturesKeepFocusTicksAndWriteIn() {
        val focus = listOf("1", "1", "1", "2", "5", "5", CLAUDE_CHECKBOX_ACTION)
        listOf("", "1", "13", "123", "123", "1235", "1235").forEachIndexed { i, ticks ->
            val p = card(i)
            assertEquals(focus[i], p.selected)
            assertEquals("12345", p.choices.joinToString("") { it.keys })
            assertEquals(ticks, p.choices.filter { !it.label.startsWith("[ ]") }.joinToString("") { it.keys })
            assertTrue(p.isClaudeWriteInChoice(p.choices.last()))
            assertEquals(if (i >= 5) "Peas and a row of dill" else null, p.claudeWriteIn)
            assertEquals("Submit", p.claudeCheckboxAction?.label)
        }
        assertTrue(claudeChatAnswerFits(card(5), card(6)))
        assertFalse(claudeChatAnswerFits(card(1), card(2)))
        assertTrue(claudeSubmitReceipt(card(6), raw(7)))
        assertFalse(claudeSubmitReceipt(card(1), raw(7)))
        assertNull(detectPrompt(raw(7), false, "claude"))
        assertNull(detectUnnumberedMenu(stripAnsi(raw(7))))
        assertNull(parse(raw(7)))
    }

    @Test fun singleChoiceAndTabbedCardsKeepTheirActions() {
        fun load(path: String) = checkNotNull(parse(checkNotNull(javaClass.getResource("/captures/$path")).readText()))
        val single = load("hd2217/claude-ask/claude-2.1.341-ask1-q1-133.txt")
        assertFalse(single.multi)
        assertNull(single.claudeCheckboxAction)
        val tabbed = load("hd2218/claude-ask/multi-ask-q1-multiselect-60.txt")
        assertEquals("Next", tabbed.claudeCheckboxAction?.label)
        assertEquals(3, tabbed.shownParts().tabs.size)
    }

    @Test fun narrowWrappedFormKeepsTheDescriptionWithItsRow() {
        val narrow = listOf("─".repeat(60), "  Ask · Garden", "  │ Which beds?", "  ❯ 1. [ ] Tomatoes",
            "           Needs the most sun and someone to water",
            "           the plants each morning.", "    2. [ ] Beans", "    3. [ ] Type something else",
            "       Submit", "  ↑/↓ to navigate · space to toggle · esc to cancel").joinToString("\n")
        val p = checkNotNull(parse(narrow))
        assertEquals("Needs the most sun and someone to water the plants each morning.", p.choices.first().description)
        assertEquals("[ ] Beans", p.choices[1].label)
    }

    @Test fun missingOrDuplicateRowsCannotSubmit() {
        val plain = stripAnsi(raw(0))
        for (bad in listOf(plain.replace("2. [ ]", "3. [ ]"), plain.replace("Submit", "Next"),
            plain.lines().filterNot { "Beans" in it }.joinToString("\n"), plain.replace("Submit", "Submit\n  ↓ 3 more lines"))) {
            assertNull(parse(bad)?.claudeCheckboxAction)
        }
    }

    private fun fixture(i: Int, block: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", raw(i))
        try {
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            f.block()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.tap(p: Prompt, choice: Choice): Boolean {
        var delivered = false
        vm.answerChoice("p1", p, choice, target = checkNotNull(vm.cardTarget("p1")), onDelivered = { delivered = true })
        drainWithTime { !vm.answerInFlight("p1") }
        return delivered
    }

    @Test fun queuedTapChangesTheCardBeforeTheRemoteRead() = fixture(0) {
        val p = card(0)
        val server = checkNotNull(vm.current).id
        afterKeys = { raw(1) }
        vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(p.choices.first()), "Peas")
        assertEquals(true, vm.tickDisplay(server, "p1", p)?.wanted?.get("1"))
        assertFalse(vm.tickDisplay("another", "p1", p)?.wanted?.get("1") == true)
        drainWithTime { vm.tickCards.isEmpty() }
        assertEquals(listOf("space"), sent)
    }

    @Test fun aQueuedSubmitCannotFollowAnUnconfirmedTick() = fixture(0) {
        val p = card(0)
        val server = checkNotNull(vm.current).id
        afterKeys = { raw(0) }
        for (row in listOf(p.choices.first(), checkNotNull(p.claudeCheckboxAction))) {
            vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(row), row.label)
        }
        drainWithTime { vm.tickDisplay(server, "p1", p)?.note != null }
        assertTrue(vm.tickDisplay(server, "p1", p)?.note.orEmpty().contains("Submit"))
        assertEquals(listOf("space"), sent)
    }

    @Test fun typedTextAndItsVerifiedEnterSpendOneQueuedAnswer() {
        val p = card(0)
        val pane = Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "", "/work")
        val a = AnswerAttempt()
        a.of = HeldAnswer("s", pane, p, AnswerAct.Typed(p.choices.last(), "Peas"), "Peas")
        var writes = 0
        a.beforeAnswer = { ++writes == 1 }
        a.writing(CardInput.Text("Peas", enter = false))
        a.writing(CardInput.Keys(listOf("enter")))
        assertTrue(a.committed)
        assertEquals(1, writes)
        assertThrows(AskIsNew::class.java) { a.writing(CardInput.Keys(listOf("enter"))) }
    }

    @Test fun commandApprovalsNeverJoinTheQueue() {
        val p = Prompt("Allow this command?", listOf(Choice("Allow", "1", false)), approvalIdentity = "command")
        assertFalse(p.queuesTicks())
        val box = checkNotNull(javaClass.getResource("/captures/hd2215/omp/30-narrow-question.txt")).readText()
        assertTrue(checkNotNull(detectPrompt(box, false, "omp")).queuesTicks())
    }

    @Test fun toggleBothWays() {
        for (i in 0..1) fixture(i) {
            afterKeys = { raw(1 - i) }
            assertTrue(tap(card(i), card(i).choices.first()))
            assertEquals(listOf("space"), sent)
        }
    }

    @Test fun anotherEditorKeepsTheCard() {
        for (name in listOf("", " in nano", " in Visual Studio Code")) for (i in 4..5) {
            val p = checkNotNull(parse(stripAnsi(raw(i)).replace(" in Vim", name)))
            assertEquals("editor '$name', frame $i", "Submit", p.claudeCheckboxAction?.label)
        }
        assertNull(parse(stripAnsi(raw(5)).replace(" in Vim", " · tab to switch"))?.claudeCheckboxAction)
    }

    @Test fun aRowBelowTheFocusIsTickedOnlyOnceItHasTheFocus() {
        val moved = stripAnsi(raw(0)).replace("❯ 1.", "  1.").replace("  2. [ ] Beans", "❯ 2. [ ] Beans")
        assertEquals("2", parse(moved)?.selected)
        fixture(0) {
            afterKeys = { if (it == "down") moved else moved.replace("[ ] Beans", "[✔] Beans") }
            assertTrue(tap(card(0), card(0).choices[1]))
            assertEquals(listOf("down", "space"), sent)
        }
        fixture(0) {
            // The arrow was lost: nothing is ticked.
            afterKeys = { raw(0) }
            assertFalse(tap(card(0), card(0).choices[1]))
            assertFalse("space" in sent)
        }
    }

    @Test fun typingChecksTheLastRowWithoutEnter() = fixture(4) {
        val p = card(4)
        afterText = raw(5)
        var delivered = false
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), p, p.choices.last(), "Peas and a row of dill", feedback = {}) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(delivered)
        assertFalse(sent.any { "enter" in it })
    }

    @Test fun submitOnceOnlyAfterFreshFocus() = fixture(5) {
        afterKeys = { if (it == "down") raw(6) else raw(7) }
        val p = card(5)
        val delivered = tap(p, p.claudeCheckboxAction!!)
        assertTrue("sent=$sent notice=${vm.notice} checks=$cardChecksRefused", delivered)
        assertEquals(listOf("down", "enter"), sent)
    }

    @Test fun focusedSubmitRequiresANewReceipt() {
        for (old in listOf(false, true)) fixture(6) {
            if (old) frame = raw(7) + "\n" + raw(6)
            afterKeys = { raw(7) }
            val p = card(6)
            val delivered = tap(p, p.claudeCheckboxAction!!)
            assertEquals("sent=$sent notice=${vm.notice}", !old, delivered)
            assertEquals(listOf("enter"), sent)
        }
    }

    @Test fun changedTicksRefuseSubmit() = fixture(2) {
        val p = card(1)
        assertFalse(tap(p, p.claudeCheckboxAction!!))
        assertTrue(sent.isEmpty())
    }

    @Test fun changedDuringMoveNeverPressesEnter() = fixture(5) {
        afterKeys = { stripAnsi(raw(6)).replace("[✔] Beans", "[ ] Beans") }
        val p = card(5)
        assertFalse(tap(p, p.claudeCheckboxAction!!))
        assertEquals(listOf("down"), sent)
    }

    private fun SuccessiveCardAnswerTest.Fixture.queueFirst() {
        val p = card(0)
        vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(p.choices.first()), "Tomatoes")
    }

    @Test fun lateTickAfterStopUsesThePollAndKeepsTheNote() = fixture(0) {
        queueFirst()
        vm.tickCards.values.single().stop()
        val late = checkNotNull(vm.tickDisplay(vm.current?.id, "p1", card(1)))
        assertNotNull(late.note)
        assertTrue(late.sending.isEmpty())
        assertNull(late.submit)
        assertEquals(true, late.wanted["1"])
    }

    @Test fun visibleStopOnlyShowsTheCardNote() = fixture(0) {
        val previous = vm.notice
        queueFirst()
        vm.tickCards.values.single().stop()
        assertNotNull(vm.tickCards.values.single().display.note)
        assertEquals(previous, vm.notice)
    }

    @Test fun confirmedTickSurvivesASlowPollAndTheNextTap() = fixture(0) {
        val pauses = mutableListOf<kotlinx.coroutines.CompletableDeferred<Unit>>()
        vm.tickIdlePause = { ms ->
            assertEquals(3_000L, ms)
            kotlinx.coroutines.CompletableDeferred<Unit>().also { pauses.add(it) }.await()
        }
        afterKeys = { raw(1) }
        queueFirst()
        val first = vm.tickCards.values.single()
        drainWithTime { pauses.size == 1 }
        assertEquals(true, vm.tickDisplay(vm.current?.id, "p1", card(0))?.wanted?.get("1"))
        afterKeys = { raw(0) }
        queueFirst()
        assertSame(first, vm.tickCards.values.single())
        drainWithTime { pauses.size == 2 }
        pauses.first().complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(first, vm.tickCards.values.single())
        pauses.last().complete(Unit)
        assertNull(first.display.note)
        assertEquals(listOf("space", "space"), sent)
        drainWithTime { vm.tickCards.isEmpty() }
    }

    @Test fun stoppingBeforeQueuedTextRestoresTheDraftAndExplainsWhy() = fixture(0) {
        queueFirst()
        val p = card(0)
        val words = "Peas and a row of dill"
        vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Typed(p.choices.last(), words), words)
        val queue = vm.tickCards.values.single()
        queue.stop()
        assertTrue(queue.display.note.orEmpty().contains(CURRENT_CARD_NOTE))
        assertEquals(words, vm.chatAnswerDraft(vm.current?.id, "p1")?.text)
    }

    private fun garden(focus: Int, ticks: Set<Int>, swapped: Boolean = false): String {
        var screen = stripAnsi(raw(0)).replace("❯ 1.", "  1.")
        if (swapped) {
            val beans = screen.substringAfter("    2. ").substringBefore("    3. ")
            val pumpkins = screen.substringAfter("    3. ").substringBefore("    4. ")
            screen = screen.replace("    2. ${beans}    3. $pumpkins", "    2. ${pumpkins}    3. $beans")
        }
        for (row in ticks) screen = screen.replace("$row. [ ]", "$row. [✔]")
        return when (focus) {
            6 -> screen.replace("       Submit", "  ❯    Submit").replace("space to toggle", "enter to confirm")
            5 -> screen.replace("    5.", "  ❯ 5.").replace("space to toggle", "enter to confirm · ctrl+g to edit in Vim")
            else -> screen.replace("    $focus.", "  ❯ $focus.")
        }
    }

    private fun receipt() = stripAnsi(raw(7)).replace(", Peas and a row of dill", "")

    @Test fun movingFiveRowsToSubmitCostsOneFocusCheckLikeOneRow() {
        val counts = mutableListOf<Int>()
        for (distance in listOf(1, 5)) fixture(0) {
            val p = card(0)
            val tapped = setOf(1)
            val ticked = garden(6 - distance, tapped)
            assertEquals((6 - distance).toString(), parse(ticked)?.selected)
            afterKeys = {
                when (it) {
                    "space" -> ticked
                    "enter" -> receipt().replace(", Pumpkins near the gate, Beans", "")
                    else -> garden(6, tapped)
                }
            }
            val before = guardedVisibleReads
            queueFirst()
            vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(checkNotNull(p.claudeCheckboxAction)), "Submit")
            val queue = vm.tickCards.values.single()
            drainWithTime { queue.display.sending.isEmpty() }
            assertNull(queue.display.note)
            assertEquals(listOf("space", List(distance) { "down" }.joinToString(" "), "enter"), sent)
            counts += guardedVisibleReads - before
        }
        assertEquals(counts.first(), counts.last())
    }

    private enum class Interruption { UNREADABLE, BUSY, MOVED }

    private fun threeTicks(interruption: Interruption) = fixture(0) {
        val p = card(0)
        var focus = 1
        val ticks = mutableSetOf<Int>()
        var swapped = false
        var pauses = 0
        vm.heldAnswerPause = {
            pauses++
            if (readFails && pauses >= 2) {
                readFails = false
                frame = garden(focus, ticks)
            }
        }
        afterKeys = { keys ->
            when (keys) {
                "space" -> {
                    ticks.add(focus)
                    if (ticks.size == 1) beforeCheck = {
                        beforeCheck = null
                        when (interruption) {
                            Interruption.UNREADABLE -> { frame = ""; readFails = true }
                            Interruption.BUSY -> throw HerdrError("The computer is busy.", NO_CHANNEL)
                            Interruption.MOVED -> { swapped = true; frame = garden(focus, ticks, swapped) }
                        }
                    }
                }
                "enter" -> Unit
                else -> focus += keys.split(" ").fold(0) { n, key -> n + if (key == "down") 1 else -1 }
            }
            if (keys == "enter") receipt() else garden(focus, ticks, swapped)
        }
        for (row in p.choices.take(3) + checkNotNull(p.claudeCheckboxAction)) {
            vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(row), row.label)
        }
        val queue = vm.tickCards.values.single()
        drainWithTime { queue.display.sending.isEmpty() }
        assertNull(queue.display.note)
        val arrows = if (interruption == Interruption.MOVED) listOf("down down", "up", "down down down down")
            else listOf("down", "down", "down down down")
        assertEquals(listOf("space", arrows[0], "space", arrows[1], "space", arrows[2], "enter"), sent)
        if (interruption != Interruption.MOVED) assertTrue(pauses > 0)
    }

    @Test fun unreadablePaneBetweenTicksKeepsAllThreeAndSubmit() = threeTicks(Interruption.UNREADABLE)
    @Test fun noPlaceBetweenTicksKeepsAllThreeAndSubmit() = threeTicks(Interruption.BUSY)
    @Test fun movedRowBetweenTicksKeepsAllThreeAndSubmit() = threeTicks(Interruption.MOVED)
}
