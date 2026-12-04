package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.14: the keys a card sends, checked against real question dialogs captured from each harness
 * (styled reads, captures/hd2214-keys). Each case names the key fact from the capture notes that a
 * wrong sequence would break: a wrong row answered, or an empty answer submitted.
 */
class HarnessKeys2214Test {
    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2214-keys/$h/$n.ansi")) { "$h/$n" }.readText()

    private fun card(h: String, n: String, styled: String = screen(h, n)) =
        checkNotNull(detectPrompt(styled, blocked = true, agent = h)) { "$h/$n did not parse" }

    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }
    private fun Prompt.key(k: String) = choices.single { it.keys == k }

    // Copilot: Enter on "Other" before typing submits the row highlighted before it. The typed row only
    // moves there; the text goes first and Enter after it.
    @Test fun copilotOtherMovesWithoutEnterBeforeTheText() {
        val p = card("copilot", "02-question")
        val other = p.choice("Other (type your answer)")
        assertTrue(isTypedAnswerChoice(other.label))
        assertEquals(listOf("down", "down", "down"), moveKeys(p, other))
    }

    // omp: Enter on an empty Other submits "(no answer)". The typed row moves there without Enter, and the
    // text goes only on the empty Other row (the Ask path then reads it back before its Enter).
    @Test fun ompOtherMovesWithoutEnterAndIsTheEmptyRow() {
        val p = card("omp", "07-q2")
        assertNotNull(p.ompAsk)
        val other = p.choice("Other")
        assertTrue(OmpAsk.isEmptyOther(other.label))
        assertEquals(listOf("down", "down", "down"), moveKeys(p, other))
        assertFalse("moved onto Other, nothing more to press", moveKeys(card("omp", "03-on-other"),
            card("omp", "03-on-other").choice("Other"))!!.contains("enter"))
    }

    // Codex: free text is a note on a row: Tab ("Add notes") opens it before the text.
    @Test fun codexNoteRowEndsWithTabBeforeTheText() {
        val p = card("codex", "02-question")
        assertTrue(p.codexQuestion)
        assertEquals(listOf("down", "down", "down", "tab"), moveKeys(p, p.choice("None of the above")))
        val on = card("codex", "08-on-none")
        assertEquals(listOf("tab"), moveKeys(on, on.choice("None of the above")))
    }

    // Hermes: the clarify countdown "(86354s)" changes every frame and is not a changed question.
    @Test fun hermesCountdownIsNotAChangedQuestion() {
        val q = screen("hermes", "02-question")
        val later = q.replace(Regex("""\((\d+)s\)""")) { "(" + (it.groupValues[1].toLong() - 7) + "s)" }
        assertTrue(q != later)
        val a = card("hermes", "02-question")
        val b = card("hermes", "02-question", later)
        assertEquals(a.forCard(), b.forCard())
        assertEquals(a.question, b.question)
        assertTrue("Other opens the answer field, it is not typed into from the card", a.hermesClarify)
    }

    // Vibe: the highlighted row is shown only by reverse video. A styled read takes it from there, so a
    // tap never counts from a guessed first row.
    @Test fun vibeReadsTheHighlightFromReverseVideo() {
        val first = card("vibe", "02-question")
        assertEquals("1", first.selected)
        val moved = screen("vibe", "02-question")
            .replace("\u001B[48;5;7m  1. Red", "  1. Red")
            .replace("\u001B[0m   2. Green", "\u001B[0m \u001B[1m\u001B[38;5;0m\u001B[48;5;7m  2. Green")
        val p = card("vibe", "02-question", moved)
        assertEquals("2", p.selected)
        assertEquals(listOf("enter"), menuKeys(p, p.key("2")))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.key("3")))
        assertEquals(listOf("up", "enter"), menuKeys(p, p.key("1")))
    }

    @Test fun vibeStyledReadWithNoHighlightGuessesNoRow() {
        val none = screen("vibe", "02-question").replace("\u001B[48;5;7m", "")
        val p = card("vibe", "02-question", none)
        assertNull(p.selected)
        assertNull(menuKeys(p, p.key("2")))
    }

    // Vibe's write-in row: typed straight in, no Enter to open it; it is a typed row, never a plain tap
    // (Enter on it empty would submit nothing).
    @Test fun vibeWriteInRowIsTypedAndFocusedByItsFooter() {
        val q = card("vibe", "06-q2")
        val other = q.choice("Type your answer")
        assertTrue(isTypedAnswerChoice(other.label))
        assertEquals(listOf("down", "down", "down"), moveKeys(q, other))
        val on = card("vibe", "07-on-other")
        assertEquals("4", on.selected)
        assertEquals(emptyList<String>(), moveKeys(on, on.choice("Type your answer")))
    }

    // Grok (2.2.14 left it to Terminal; 2.2.15 reads it, FreeText2215Test): the "z" write-in row is its own
    // row, a digit answers a numbered row at once, and the write-in row is never tapped or moved to.
    @Test fun grokQuestionKeysAreDigitsAndTheWriteInRowIsTyped() {
        val p = card("grok", "02-question")
        assertTrue(p.grokAsk)
        assertEquals(listOf("1"), menuKeys(p, p.key("1")))
        val write = p.choice("Type your answer here")
        assertTrue(isTypedAnswerChoice(write.label))
        assertNull(menuKeys(p, write))
        assertNull(moveKeys(p, write))
    }

    // Copilot after moving to Other (a second input box opens): 2.2.15 reads it as the same row, focused,
    // its box empty, so the text goes next and Enter only after it is read back (FreeText2215Test).
    @Test fun copilotOnOtherIsReadWithItsEmptyBox() {
        val on = card("copilot", "03-on-other")
        assertTrue(on.copilotAsk)
        assertEquals("", on.copilotOtherInput)
        assertEquals(on.choice("Other (type your answer)").keys, on.selected)
        assertEquals(emptyList<String>(), moveKeys(on, on.choice("Other (type your answer)")))
    }
}
