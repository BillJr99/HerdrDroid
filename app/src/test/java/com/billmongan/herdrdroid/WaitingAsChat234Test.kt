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
        val whole = res("long-dialog-2211/agy.txt").trimEnd('\n')
        both("agy", whole.lines().takeLast(36).joinToString("\n")) { list ->
            recentCapture = { n -> whole.lines().takeLast(n).joinToString("\n") }
            val card = card(list)
            out.append("list=$list entries=${vm.questionsFeed.entries.map { "${it.state} ${it.note} ${it.prompt?.toString()?.length}" }} card=${card.toString().take(1500)}\n${DiagLog.text().lines().takeLast(12)}\n")
        }
        both("claude", screen(permission(parts))) { list -> out.append("claude list=$list ${card(list)}\n") }
        assertEquals("", out.toString())
    }

    /** What went, as one line of keys. */
    private val SuccessiveCardAnswerTest.Fixture.typedKeys get() = sent.joinToString(" ")
    private fun SuccessiveCardAnswerTest.Fixture.said() = held()?.changed ?: vm.carriedChange
    private fun screen(rows: List<String>) = rows.joinToString("\n")

    private val rule = "─".repeat(94)
    private val dashed = "╌".repeat(94)
    private val parts = (1..6).map { "ls part$it &&" } + "ls end"
    /** Claude's permission dialog as captured, with a command of [rows] rows. */
    private fun permission(rows: List<String>) = listOf("● Listing the parts", "", rule, " Bash command", " List the parts", "", dashed) +
        rows.map { " $it" } + listOf(dashed, "", " Rule Bash from command line arguments says to ask.", " /permissions to update rules", "",
            " Do you want to proceed?", " ❯ 1. Yes", "   2. No", "", " tab to amend · ctrl+x r to report unwanted prompt · esc to cancel")

    /** Codex's approval. Its [part] is what a low pane shows when the first rows are off the screen. */
    private val command = listOf("  $ echo the-first-half-of-the-command-is-here &&", "    echo the-second-half-of-the-command-is-here")
    private fun codex(rows: List<String> = command) = listOf("  Would you like to run the following command?", "") + rows +
        listOf("", "› 1. Yes, proceed (y)", "  2. No, and tell Codex what to do differently (esc)", "", "  Press enter to confirm or esc to cancel")
    private fun part(from: Int) = screen(codex().drop(from))

    @Test fun aYesToAPartOfACommandWaitsForTheWholeOne() = both("codex", part(3)) { list ->
        val part = checkNotNull(card(list))
        assertTrue("$part", part.topOffScreen && part.choices.size == 2)
        frame = screen(codex())
        tap(part, "Yes", list); drainWithTime { said() != null }
        assertEquals("list=$list $part", "The command is longer than the card showed.", said())
        settle(500)
        assertEquals(emptyList<String>(), sent)
        val whole = checkNotNull(card(list))
        assertTrue("$whole", "the-first-half" in whole.shownParts().command.orEmpty())
        tap(whole, "Yes", list); drainWithTime { sent.isNotEmpty() }
    }

    @Test fun aNoToAPartOfACommandGoes() = both("codex", part(3)) { list ->
        val part = checkNotNull(card(list))
        frame = screen(codex())
        tap(part, "No", list); drainWithTime { sent.isNotEmpty() || said() != null }
        assertTrue("list=$list $typedKeys ${said()}", sent.isNotEmpty() && typedKeys != "enter" && typedKeys != "y")
    }

    /** Only the title was off the screen, so the command he saw is the whole one. */
    @Test fun aYesToTheWholeCommandGoesWhenOnlyTheTitleWasCut() = both("codex", part(2)) { list ->
        val part = checkNotNull(card(list))
        assertTrue("$part", part.topOffScreen)
        frame = screen(codex())
        tap(part, "Yes", list); drainWithTime { sent.isNotEmpty() || said() != null }
        assertTrue("list=$list ${said()} $part", sent.isNotEmpty())
    }

    /** Another command that ends in the same rows is not the one he saw. */
    @Test fun anotherCommandGetsNoAnswerAndTheCardShowsIt() = both("claude", screen(permission(parts))) { list ->
        val card = checkNotNull(card(list))
        if (list) vm.questionsFeed.show()
        frame = screen(permission(listOf("rm -r old &&") + parts.drop(1)))
        tap(card, "Yes", list); drainWithTime { said() != null }
        assertTrue("${said()} $card", said() in listOf("The command is different now.", "The request is different now."))
        settle(500)
        assertEquals(emptyList<String>(), sent)
        val line = DiagLog.text().lines().last { "not sent from" in it || "marked on the new card from" in it }
        assertTrue(line, "card whole; pane whole" in line && (if (list) "Waiting on you" else "the chat") in line)
        assertFalse("no words of the question", "part1" in line || "rm -r" in line)
        if (list) {
            assertTrue("the list shows the new one", "rm -r old" in vm.questionsFeed.entries.single().prompt.toString())
            settle(1_000)
            assertEquals("and the note goes by itself", null to null, vm.questionsFeed.entries.single().note to held())
        }
    }

    /** A menu approves nothing: the part of its text that was on the screen is enough. */
    @Test fun aMenuReadInPartTakesItsAnswer() = both("agy", res("captures/hd2215-tall/agy/tall-44x21.visible.ansi")) { list ->
        val part = checkNotNull(card(list))
        assertTrue("$part", part.topOffScreen && part.choices.size == 5)
        frame = res("captures/hd2215-tall/agy/tall-134x47.visible.ansi")
        tap(part, "Remote cache", list); drainWithTime { "enter" in typedKeys || said() != null }
        assertEquals("list=$list ${said()} $part", "down enter", typedKeys)
    }

    /** The highlight moved between the read and the tap: the same question on both paths. */
    @Test fun aMovedHighlightChangesNothing() = both("claude", res("captures/hd2215-tall/claude/long4-50x24-initial.visible.ansi")) { list ->
        val card = checkNotNull(card(list))
        frame = res("captures/hd2215-tall/claude/long4-50x24-focus4.visible.ansi")
        tap(card, "Named volume", list); drainWithTime { "enter" in typedKeys || said() != null }
        assertTrue("list=$list ${said()} $typedKeys", typedKeys.endsWith("enter"))
    }
}
