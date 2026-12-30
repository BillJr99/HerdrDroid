package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

class AgyQuestionStatus2212Test {
    private val capture = checkNotNull(javaClass.getResource(
        "/screens/agy/live-2026-11-29/file-access-done.txt")).readText()

    private fun pane(status: Status) = Pane("p1", "tab", "w1", "agy", status, "", "/fixture", tabLabel = "agy")

    private val survey = """
        How's the CLI experience so far? Help us improve:
        [1] Good  [2] Fine  [3] Bad  [0] Skip

        ? for shortcuts                                      accept-edits · Gemini
    """.trimIndent()

    @Test fun feedbackPromotesThePaneAndEachChoiceSendsOnlyItsDigit() {
        assertTrue(Regex(checkNotNull(extraScreenWakeRegex("agy"))).containsMatchIn(survey))
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) {
            val shown = markScreenNeedsYou(listOf(pane(s)), mapOf("p1" to survey)).single()
            assertEquals(Status.NEEDS_YOU, shown.status)
            assertEquals(s, shown.sendStatus)
        }
        for (blocked in listOf(false, true)) {
            val card = checkNotNull(detectPrompt(survey, blocked, "agy"))
            assertEquals(listOf("Good", "Fine", "Bad", "Skip"), card.choices.map { it.label })
            assertEquals(listOf("1", "2", "3", "0").map { listOf(it) }, card.choices.map { menuKeys(card, it) })
            assertTrue(questionRead(survey, card, "agy", null, blocked).complete)
        }
    }

    @Test fun feedbackRequiresTheLiveAgyFooterAndAllFourOptions() {
        for (text in listOf(survey.substringBefore("? for shortcuts"), survey.replace("[0] Skip", ""),
            survey + "\nGenerating...\n> \nesc to cancel", survey.replace("How's", "> How's"))) {
            assertNull(agyFeedback(text))
            assertEquals(Status.DONE, markScreenNeedsYou(listOf(pane(Status.DONE)), mapOf("p1" to text)).single().status)
        }
        assertNull(detectPrompt(survey, false, "claude"))
    }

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
