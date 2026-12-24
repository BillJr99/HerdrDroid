package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.detectPrompt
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

    private fun SuccessiveCardAnswerTest.Fixture.held() = vm.heldAnswer("fixture", "p1")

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

    /** An approval whose card had [rows] of its command; [cut] when what stood above them was off the screen. */
    private fun approval(rows: List<String>, cut: Boolean) = Prompt("Would you like to run the following command?",
        listOf(Choice("Yes, proceed", "1", true), Choice("No, and tell Codex what to do differently", "2", true)), selected = "1", topOffScreen = cut,
        parts = QuestionParts(tabs = emptyList(), blocks = listOf(QBlock(QKind.COMMAND, rows.joinToString("\n")))))
    private val command = listOf("echo the-first-half-of-the-command-is-here &&", "echo the-second-half-of-the-command-is-here")
    private fun goes(shown: Prompt, live: Prompt, label: String): Follow = follow(shown, live, AnswerAct.Pick(shown.choices.first { it.label.startsWith(label) }))

    @Test fun aYesNeedsTheWholeCommandOnTheCardAndANoDoesNot() {
        val whole = approval(command, cut = false)
        val part = approval(command.drop(1), cut = true)
        assertEquals("command not shown in full", goes(part, whole, "Yes").why)
        assertEquals("The command is longer than the card showed.", whatChanged(part, whole))
        assertEquals("2", (goes(part, whole, "No").act as AnswerAct.Pick).choice.keys)
        // Only the title was off the screen, so the command he saw is the whole one.
        assertEquals("1", (goes(approval(command, cut = true), whole, "Yes").act as AnswerAct.Pick).choice.keys)
        assertEquals(null, goes(approval(listOf("rm -r other"), cut = true), whole, "No").act)
    }

    /** Another command that ends in the same rows is not the one he saw. */
    @Test fun anotherCommandGetsNoAnswerAndTheCardShowsIt() = both("claude", screen(permission(parts))) { list ->
        val card = checkNotNull(card(list))
        if (list) vm.questionsFeed.show()
        frame = screen(permission(listOf("rm -r old &&") + parts.drop(1)))
        DiagLog.clear()     // an entry can have several rows, so its size is no place in the text
        tap(card, "Yes", list); drainWithTime { said() != null }
        assertTrue("${said()} $card", said() in listOf("The command is different now.", "The request is different now."))
        fun line() = DiagLog.text().lines().lastOrNull { "not sent from" in it || "marked on the new card from" in it }
        drainWithTime { line() != null }
        assertEquals(emptyList<String>(), sent)
        val line = checkNotNull(line())
        assertTrue(line, "card whole; pane whole" in line && (if (list) "Waiting on you" else "the chat") in line)
        assertFalse("no words of the question", "part1" in line || "rm -r" in line)
        if (list) {
            // The list shows the new one by itself.
            drainWithTime { "rm -r old" in vm.questionsFeed.entries.single().prompt.toString() }
            drainWithTime { vm.questionsFeed.entries.single().note == null && held() == null }
            assertEquals("and the note goes by itself", null to null, vm.questionsFeed.entries.single().note to held())
        }
    }

    /** A menu approves nothing: the part of its text that was on the screen is enough. Its options were wrapped in the narrow pane. */
    @Test fun aMenuReadInPartTakesItsAnswer() {
        fun read(size: String) = checkNotNull(detectPrompt(res("captures/hd2215-tall/agy/tall-$size.visible.ansi"), blocked = true, agent = "agy")).forCard()
        val (part, whole) = read("44x21") to read("134x47")
        assertTrue("$part", part.topOffScreen && part.choices.size == 5)
        val follow = goes(part, whole, "Remote cache")
        assertEquals("${follow.why} $part $whole", whole.choices.single { it.label.startsWith("Remote cache") }, (follow.act as? AnswerAct.Pick)?.choice)
    }

    /** The highlight moved between the read and the tap: the same question on both paths. */
    @Test fun aMovedHighlightChangesNothing() = both("claude", res("captures/hd2215-tall/claude/long4-50x24-initial.visible.ansi")) { list ->
        val card = checkNotNull(card(list))
        frame = res("captures/hd2215-tall/claude/long4-50x24-focus4.visible.ansi")
        tap(card, "Named volume", list); drainWithTime { "enter" in typedKeys || said() != null }
        assertTrue("list=$list ${said()} $typedKeys", typedKeys.endsWith("enter"))
    }
}
