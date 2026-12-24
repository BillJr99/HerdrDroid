package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.EntryState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.4 (the user: "When waiting on you says the question changed I can usually answer it from the pane directly so it seems
 * like a bug"): the same dialog is answered from the list and from the pane's chat, with the same outcome. Mostly captures.
 */
@RunWith(AndroidJUnit4::class)
class WaitingAsChat234Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { path }.readText()

    /** [shown] is on the screen when the card is read, from the list or in the chat ([test]'s argument says which). */
    private fun both(agent: String, shown: String, test: SuccessiveCardAnswerTest.Fixture.(Boolean) -> Unit) = listOf(true, false).forEach { list ->
        val f = SuccessiveCardAnswerTest.Fixture(agent, shown)
        try {
            f.reconnected(); f.foreground(true)
            AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
            f.vm.holdReconnectForTest()
            if (list) { f.vm.screen = Screen.Questions; shadowOf(Looper.getMainLooper()).idle() } else f.vm.openPane("p1")
            f.test(list)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.card(list: Boolean): Prompt? {
        if (!list) { repeat(3) { readSelectedPane() }; return vm.cardParse("p1", vm.paneText) }
        vm.questionsFeed.reread("fixture|p1")
        runBlocking { vm.questionsFeed.refreshNow() }
        return vm.questionsFeed.entries.singleOrNull()?.takeIf { it.state == EntryState.READY }?.prompt
    }

    private fun SuccessiveCardAnswerTest.Fixture.tap(card: Prompt, label: String, list: Boolean) {
        val choice = card.choices.first { it.label.startsWith(label) }
        vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, AnswerAct.Pick(choice), choice.label, fromQuestions = list,
            feedback = { vm.questionsFeed.note("fixture|p1", it) }))
    }

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
    }
    private fun SuccessiveCardAnswerTest.Fixture.held() = vm.heldAnswer("fixture", "p1")

    @Test fun explore() {
        val out = StringBuilder()
        for (agent in listOf("codex", "hermes", "grok", "copilot", "agy")) {
            val dir = "captures/hd2215-tall/$agent/"
            val frames = listOf("tall-134x47", "tall-44x21", "tall-44x21-down").associateWith { res("$dir$it.visible.ansi") }
            for ((a, b) in listOf("tall-134x47" to "tall-44x21", "tall-44x21" to "tall-134x47", "tall-44x21" to "tall-44x21-down", "tall-44x21-down" to "tall-134x47")) {
                both(agent, frames.getValue(a)) { list ->
                    recentCapture = { n -> (runCatching { res("$dir${if (frame == frames[a]) a else b}.recent.ansi") }.getOrNull() ?: frame).lines().takeLast(n).joinToString("\n") }
                    val card = card(list)
                    out.append("$agent $a>$b list=$list ")
                    if (card == null || card.choices.isEmpty()) { out.append("NO CARD ${card?.question?.take(50)} review=${card?.terminalReview}\n"); return@both }
                    out.append("top=${card.topOffScreen} reb=${card.rebuiltTallDialog} rec=${card.recoveredClippedApproval} n=${card.choices.size} ")
                    frame = frames.getValue(b)
                    afterSend = "Done."
                    val label = card.choices.last { !it.label.startsWith("None") && !it.label.startsWith("Type") && !it.label.startsWith("Other") }.label
                    runCatching { tap(card, label, list); settle() }.onFailure { out.append("EX $it ") }
                    out.append("tap=${label.take(20)} sent=$sent phase=${held()?.phase} note=${held()?.note?.take(60)} changed=${held()?.changed} why=${held()?.stopped}\n")
                }
            }
        }
        assertEquals("", out.toString())
    }

    private val rule = "─".repeat(94)
    private val dashed = "╌".repeat(94)
    /** Claude's permission dialog as captured, with a command of [rows] rows. */
    private fun permission(rows: List<String>, title: String = "List the parts") = listOf("● Listing the parts", "", rule, " Bash command", " $title", "", dashed) +
        rows.map { " $it" } + listOf(dashed, "", " Rule Bash from command line arguments says to ask.", " /permissions to update rules", "",
            " Do you want to proceed?", " ❯ 1. Yes", "   2. No", "", " tab to amend · ctrl+x r to report unwanted prompt · esc to cancel")
    private val parts = (1..12).map { "ls part$it &&" } + "ls end"
    private fun screen(rows: List<String>) = rows.joinToString("\n")

    /** The list read the dialog on a low pane, without the start of its command; the pane is tall again when he taps. */
    @Test fun aYesToAPartOfACommandWaitsForTheWholeOne() = both("claude", screen(permission(parts).takeLast(18))) { list ->
        val part = checkNotNull(card(list))
        assertTrue("$part", part.topOffScreen && part.choices.isNotEmpty())
        frame = screen(permission(parts))
        tap(part, "Yes", list); settle(4_000)
        assertEquals("list=$list", emptyList<String>() to "The command is longer than the card showed.", sent to (held()?.changed ?: vm.carriedChange))
        val whole = checkNotNull(card(list))
        assertTrue("ls part1 " in whole.shownParts().command.orEmpty())
        afterSend = "● Done.\n\n❯ "
        tap(whole, "Yes", list); settle()
        assertEquals("the next tap sends", listOf("enter"), sent)
    }

    @Test fun aNoToAPartOfACommandGoes() = both("claude", screen(permission(parts).takeLast(18))) { list ->
        val part = checkNotNull(card(list))
        frame = screen(permission(parts))
        tap(part, "No", list); drainWithTime { sent.isNotEmpty() }
        assertEquals("list=$list ${held()?.stopped}", "down", sent.first().substringBefore(' '))
    }

    /** Only the title was off the screen, so the command he saw is the whole one. */
    @Test fun aYesToTheWholeCommandGoesWhenOnlyTheTitleWasCut() = both("claude", screen(permission(parts).drop(6))) { list ->
        val part = checkNotNull(card(list))
        frame = screen(permission(parts))
        afterSend = "● Done.\n\n❯ "
        tap(part, "Yes", list); settle()
        assertEquals("list=$list card=$part ${held()?.stopped}", listOf("enter"), sent)
    }

    /** Another command that ends in the same rows is not the one he saw. */
    @Test fun anotherCommandGetsNoAnswerAndTheCardShowsIt() = both("claude", screen(permission(parts))) { list ->
        val card = checkNotNull(card(list))
        if (list) vm.questionsFeed.show()
        frame = screen(permission(listOf("rm -r old &&") + parts.drop(1)))
        tap(card, "Yes", list); settle(4_000)
        assertEquals(emptyList<String>() to "The command is different now.", sent to (held()?.changed ?: vm.carriedChange))
        val line = DiagLog.text().lines().last { "not sent from" in it || "marked on the new card from" in it }
        assertTrue(line, "different: command; card whole; pane whole" in line && (if (list) "Waiting on you" else "the chat") in line)
        assertFalse("no words of the question", "part1" in line || "rm -r" in line)
        if (list) {
            assertTrue("the list shows the new one", "rm -r old" in checkNotNull(vm.questionsFeed.entries.single().prompt).shownParts().command.orEmpty())
            settle(7_000)
            assertEquals("and the note goes by itself", null to null, vm.questionsFeed.entries.single().note to held())
        }
    }

    /** A menu approves nothing: the part of its text that was on the screen is enough. */
    @Test fun aMenuReadInPartTakesItsAnswer() {
        val whole = res("captures/hd2232/typed-answer/b1-0open.ansi")
        val rows = whole.lines()
        both("claude", rows.drop(rows.indexOfFirst { "whole allotment and counts" in stripAnsi(it) }).joinToString("\n")) { list ->
            val part = checkNotNull(card(list))
            assertTrue("$part", part.choices.isNotEmpty())
            frame = whole
            afterKeys = { k -> if (k == "enter") res("captures/hd2232/typed-answer/b1-3after.ansi") else null }
            tap(part, "\$240", list); settle()
            assertEquals("list=$list ${held()?.stopped} $part", listOf("enter"), sent)
        }
    }
}
