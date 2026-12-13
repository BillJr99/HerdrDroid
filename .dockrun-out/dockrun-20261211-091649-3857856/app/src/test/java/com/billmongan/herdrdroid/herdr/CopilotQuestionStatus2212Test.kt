package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

class CopilotQuestionStatus2212Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()
    private val capture = res("/screens/copilot/live-2026-11-29/hook-permission.txt")
    private val busy = res("/screens/copilot/captured-1.0.116-busy/after-enter.txt")

    private fun pane(status: Status, label: String = "copilot") =
        Pane("p1", "tab", "w1", "copilot", status, "", "/fixture", tabLabel = label)

    @Test fun copilotPanesAreReadExceptProbesAndNeedsYou() {
        for (s in listOf(Status.WORKING, Status.DONE, Status.IDLE)) assertEquals(1, screenAskable(listOf(pane(s))).size)
        assertTrue(screenAskable(listOf(pane(Status.NEEDS_YOU))).isEmpty())
        assertTrue(screenAskable(listOf(pane(Status.WORKING, "probe-copilot"))).isEmpty())
    }

    @Test fun hookPermissionBoxShowsNeedsYouWhateverHerdrSaysAndKeepsSendStatus() {
        for (s in listOf(Status.WORKING, Status.DONE, Status.IDLE)) {
            val shown = markScreenNeedsYou(listOf(pane(s)), mapOf("p1" to capture)).single()
            assertEquals(Status.NEEDS_YOU, shown.status)
            assertEquals(s, shown.sendStatus)
        }
        val prompt = checkNotNull(detectPrompt(capture, blocked = false, agent = "copilot"))
        assertEquals(listOf("Yes", "No (Esc)"), prompt.choices.map { it.label })
        assertEquals(listOf("1", "2"), prompt.choices.map { it.keys })
    }

    @Test fun probeTabIsNotPromoted() {
        val shown = markScreenNeedsYou(listOf(pane(Status.WORKING, "probe-copilot")), mapOf("p1" to capture)).single()
        assertEquals(Status.WORKING, shown.status)
    }

    @Test fun normalWorkingScreenIsNotAQuestion() {
        val shown = markScreenNeedsYou(listOf(pane(Status.WORKING)), mapOf("p1" to busy)).single()
        assertEquals(Status.WORKING, shown.status)
    }

    @Test fun bareEscFooterIsNotAQuestion() {
        val bare = "Thinking about it\n\n╭──────╮\n│ > │\n╰──────╯\n esc to stop\n"
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(pane(Status.WORKING)), mapOf("p1" to bare)).single().status)
    }

    @Test fun answeredDialogScrolledAboveNewOutputIsNotAQuestion() {
        val later = capture + "\n● Ran the command, continuing.\n\n╭──────────╮\n│ >        │\n╰──────────╯\n"
        for (s in listOf(Status.WORKING, Status.DONE))
            assertEquals(s, markScreenNeedsYou(listOf(pane(s)), mapOf("p1" to later)).single().status)
    }

    private fun reason(t: String) = copilotNeedsYouReason(t)
    private val rule = "╰" + "─".repeat(20) + "╯"
    private val nav = "↑/↓ navigate · esc"

    @Test fun realCaptureGivesReason() = assertNotNull(reason(capture))

    @Test fun codexFalseTailGivesNothing() =
        assertNull(reason("Previous output\n1. Is this done?\n$nav\n╰ continued output\n"))

    @Test fun clippedOneOptionCaptureGivesNothing() =
        assertNull(reason("Do you want to allow this tool call?\n\n❯ 1. Yes\n$nav\n$rule\n"))

    @Test fun questionMarkOnlyOnOptionRowGivesNothing() =
        assertNull(reason("Previous output\n❯ 1. Is this done?\n  2. No\n$nav\n$rule\n"))

    @Test fun incompleteBorderGivesNothing() {
        assertNull(reason("Do you want to allow this?\n❯ 1. Yes\n  2. No\n$nav\n╰────────\n"))
        assertNull(reason("Do you want to allow this?\n❯ 1. Yes\n  2. No\n$nav\n╰ more\n"))
    }

    @Test fun outOfOrderOptionsOrNoFocusMarkerGivesNothing() {
        assertNull(reason("Do you want to allow this?\n❯ 2. Yes\n  3. No\n$nav\n$rule\n"))
        assertNull(reason("Do you want to allow this?\n  1. Yes\n  2. No\n$nav\n$rule\n"))
    }

    @Test fun wellFormedSyntheticBoxGivesReason() =
        assertNotNull(reason("Do you want to allow this?\n❯ 1. Yes\n  2. No\n$nav\n$rule\n"))
}
