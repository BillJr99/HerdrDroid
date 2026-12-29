package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

class AgyQuestionStatus2212Test {
    private val capture = checkNotNull(javaClass.getResource(
        "/screens/agy/live-2026-11-29/file-access-done.txt")).readText()

    private fun pane(status: Status) = Pane("p1", "tab", "w1", "agy", status, "", "/fixture", tabLabel = "agy")

    @Test fun doneAndIdleAgyPanesAreReadForADialog() {
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) assertEquals(1, screenAskable(listOf(pane(s))).size)
        assertTrue(screenAskable(listOf(pane(Status.NEEDS_YOU))).isEmpty())
        assertTrue(screenAskable(listOf(pane(Status.DONE).copy(tabLabel = "probe-agy"))).isEmpty())
    }

    @Test fun fileAccessWhileHerdrSaysDoneShowsNeedsYouWithThreeOptionsAndKeys() {
        for (s in listOf(Status.DONE, Status.IDLE)) {
            val shown = markScreenNeedsYou(listOf(pane(s)), mapOf("p1" to capture)).single()
            assertEquals(Status.NEEDS_YOU, shown.status)
            assertEquals(s, shown.sendStatus)
        }
        val prompt = checkNotNull(agyFileAccess(capture))
        assertEquals(listOf("Yes, allow access", "Yes, and always allow non-workspace access",
            "No, deny access", "Cancel"), prompt.choices.map { it.label })
        assertEquals(listOf("1", "2", "3", "esc"), prompt.choices.map { it.keys })
    }

    @Test fun workingScreenWithEscToCancelFooterIsNotAQuestion() {
        val working = "Thinking about the change\n\n> \n\nesc to cancel" + " ".repeat(40) + "Orchestrator · Gemini 4 Neon · high\n"
        val shown = markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to working)).single()
        assertEquals(Status.DONE, shown.status)
    }

    @Test fun workingScreenFooterStillNamesTheModelAndUnknownShapesDoNot() {
        val working = "Thinking about the change\n\n> \n\nesc to cancel" + " ".repeat(40) + "Orchestrator · Gemini 4 Neon · high\n"
        assertEquals("Orchestrator · Gemini 4 Neon · high", footerModel("agy", working))
        assertNull(footerModel("agy", "esc to cancel   Orchestrator · Gemini 4 Neon"))
    }

    @Test fun answeredDialogScrolledAboveNewOutputIsNotAQuestion() {
        val later = capture + "\nRead the file, continuing.\n> \n\nesc to cancel   Orchestrator · Gemini 4 Neon · high\n"
        val shown = markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to later)).single()
        assertEquals(Status.DONE, shown.status)
    }
}
