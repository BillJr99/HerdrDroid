package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** Card hd2213-agy-blocked: the agy "Create file" dialog, and the file access dialog, as a question card. */
class AgyCreateFile2213Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/screens/agy/captured-2.2.13-live/$name")).readText()

    private val create = res("create-file.txt")
    private val access = res("file-access.txt")

    private fun pane(status: Status) = Pane("p1", "tab", "w1", "agy", status, "", "/fixture", tabLabel = "agy")

    @Test fun createFileDialogHasThreeOptionsAndKeys() {
        val prompt = checkNotNull(agyFileAccess(create))
        assertEquals("Allow creation of this file?", prompt.question)
        assertEquals(listOf("Yes, allow creation", "Yes, and always allow non-workspace access",
            "No, deny creation", "Cancel"), prompt.choices.map { it.label })
        assertEquals(listOf("1", "2", "3", "esc"), prompt.choices.map { it.keys })
        assertEquals("1", prompt.selected)
        assertFalse(prompt.terminalReview)
        val text = prompt.parts!!.blocks.joinToString("\n") { it.text }
        assertTrue(text, "/home/user/scratch/probe-other/created-probe.txt" in text)
        assertTrue(text, "Reason: policy: no objection; agy rules decide" in text)
    }

    @Test fun fileAccessLiveCaptureStillHasThreeOptionsAndKeys() {
        val prompt = checkNotNull(agyFileAccess(access))
        assertEquals("Allow access to this file?", prompt.question)
        assertEquals(listOf("1", "2", "3", "esc"), prompt.choices.map { it.keys })
        assertFalse(prompt.terminalReview)
    }

    @Test fun detectPromptUsesTheCreateCardForAgy() {
        val prompt = checkNotNull(detectPrompt(create, true, "agy"))
        assertEquals("Allow creation of this file?", prompt.question)
        assertEquals(4, prompt.choices.size)
    }

    @Test fun createDialogShowsNeedsYouWhateverHerdrSays() {
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) {
            val shown = markScreenNeedsYou(listOf(pane(s)), mapOf("p1" to create)).single()
            assertEquals(Status.NEEDS_YOU, shown.status)
            assertEquals(s, shown.sendStatus)
        }
    }

    @Test fun createDialogWithBareNavigateHintAlsoParses() {
        val bare = create.replace("↑/↓ Navigate · f full diff", "↑/↓ Navigate")
        assertFalse(checkNotNull(agyFileAccess(bare)).terminalReview)
    }

    @Test fun createDialogWithChangedChoiceLabelFallsBackToTerminalReview() {
        val odd = create.replace("3. No, deny creation", "3. No, deny the creation")
        assertTrue(checkNotNull(agyFileAccess(odd)).terminalReview)
    }

    @Test fun createDialogWithoutPathIsTerminalReview() {
        val odd = create.replace(Regex("/home/user\\S+\\s+\\+1"), "created-probe.txt")
        assertTrue(checkNotNull(agyFileAccess(odd)).terminalReview)
    }

    @Test fun answeredCreateDialogScrolledAboveNewOutputIsNotAQuestion() {
        val later = create + "\n  Created the file.\n> \n\nesc to cancel   Orchestrator · Gemini 4 Neon · high\n"
        assertNull(agyFileAccess(later))
        assertEquals(Status.DONE, markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to later)).single().status)
    }

    @Test fun declinedCreateDialogIsNotAQuestion() {
        val declined = "Create file\n  ⎿  User declined the tool call\n\n  ⎿  Interrupted · What should Antigravity CLI do instead?\n" +
            "─".repeat(80) + "\n>\n" + "─".repeat(80) + "\n? for shortcuts   Orchestrator · Gemini 4 Neon · high\n"
        assertNull(agyFileAccess(declined))
    }

    @Test fun workingScreenIsNotAQuestion() {
        val working = "Thinking about the change\n" + "─".repeat(80) + "\n>\n" + "─".repeat(80) +
            "\nesc to cancel" + " ".repeat(40) + "Orchestrator · Gemini 4 Neon · high\n"
        assertNull(agyFileAccess(working))
        assertEquals(Status.DONE, markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to working)).single().status)
    }

    @Test fun wakeRegexCoversTheCreateQuestion() {
        val rx = Regex(checkNotNull(extraScreenWakeRegex("agy")))
        assertTrue(rx.containsMatchIn("Allow creation of this file?"))
        assertTrue(rx.containsMatchIn("Allow access to this file?"))
        assertEquals("a file access or create approval is open", extraScreenNeedsYouReason(create, "agy"))
    }
}
