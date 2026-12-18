package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.notify.alertPlan
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20: a recorded dialog must reach its card in Chat, not only parse. Junie's approval parsed but never passed
 * the confirm step ([QuestionConfirm]), so its card said the app could not read the question.
 */
class DialogConfirm2220Test {
    private fun screen(name: String) = requireNotNull(javaClass.getResource("/screens/$name") ?: javaClass.getResource("/captures/$name")) { name }.readText()

    /** What Chat shows after [reads] reads of the same screen. */
    private fun shows(text: String, agent: String, reads: Int = FALLBACK_READS): CardShows {
        val gate = QuestionConfirm()
        var shows = CardShows.NONE
        repeat(reads) {
            val card = detectPrompt(text, true, agent)?.forCard()
            shows = gate.decide("p1", card?.let { questionRead(text, it, agent, null, true) }).shows
        }
        return shows
    }

    private fun failures(dialogs: List<String>) = dialogs.mapNotNull { name ->
        val agent = name.substringBefore('/').substringBefore("-2214")
        shows(screen(name), agent).takeIf { it != CardShows.CARD }?.let { "$name: $it" }
    }

    @Test fun everyAgentsApprovalPassesTheConfirmStep() = assertEquals(emptyList<String>(), failures(listOf(
        "agy/sim/approval.ansi", "claude/sim/approval.ansi", "codex/sim/approval.ansi", "copilot/sim/approval.ansi",
        "grok/sim/approval.ansi", "hermes/sim/sim-approval.ansi", "junie/sim/approval.ansi", "kiro/sim/approval.ansi",
        "muse/sim/approval.ansi", "omp/sim/approval.ansi", "opencode/sim/permission.ansi", "pi/sim/approval.ansi",
        "vibe/sim/approval.ansi")))

    /** Known gap: Freehand's picker has a blank row under its heading, which the confirm step does not accept yet. */
    @Test fun everyAgentsQuestionButFreehandsPassesTheConfirmStep() = assertEquals(listOf("freehand/sim/question.ansi: READING"), failures(listOf(
        "agy/sim/question.ansi", "claude-2214-composer/question.txt", "codex/sim/question.ansi", "copilot/sim/question.ansi",
        "freehand/sim/question.ansi", "grok/sim/question.ansi", "hermes/sim/sim-question.ansi", "junie/sim/question.ansi",
        "omp/sim/ask-recommend.ansi", "opencode/sim/question.ansi", "pi/sim/question.ansi", "vibe/sim/question.ansi")))

    @Test fun juniesRecordedDialogsPassTheConfirmStep() = assertEquals(emptyList<String>(), failures(
        listOf("permission", "question-single", "trust").map { "junie/captured-2.2.17/fixture-$it.txt" } +
            "junie/phantom-2218/live-question.txt"))

    /** One read may be half drawn, so Junie's card still takes two. */
    @Test fun juniesCardStillTakesTwoReads() {
        assertEquals(CardShows.READING, shows(screen("junie/sim/approval.ansi"), "junie", reads = 1))
        assertEquals(CardShows.CARD, shows(screen("junie/sim/approval.ansi"), "junie", reads = 2))
    }

    @Test fun juniesApprovalAlertOffersAllowAndDeny() = runBlocking {
        val text = screen("junie/sim/approval.ansi")
        val confirmed = confirmByReads(text, requireNotNull(detectPrompt(text, true, "junie")), "junie", null) { text }
        assertNotNull("the alert never confirms the dialog", confirmed)
        val card = requireNotNull(alertCard(confirmed!!.first, confirmed = true, agent = "Junie"))
        val buttons = alertPlan(card, "junie").buttons.map { it.title }
        assertTrue("$buttons", buttons.any { it.startsWith("Allow") } && buttons.any { it.startsWith("Deny") })
    }

    /** An answered dialog with newer rows under it is history and gets no card. */
    @Test fun aJunieDialogWithRowsUnderItHasNoCard() {
        for (name in listOf("junie/sim/approval.ansi", "junie/sim/question.ansi"))
            assertNull(name, detectPrompt(screen(name) + "\n\n  Done.\n", false, "junie"))
    }

    /** Only Junie's parsers vouch for a dialog this way: no recorded screen changes for any other agent. */
    @Test fun noOtherAgentsScreenIsTrustedAsJunies() {
        val agents = listOf("agy", "claude", "codex", "copilot", "freehand", "grok", "hermes", "kiro", "muse", "omp", "opencode", "pi", "vibe", null)
        val root = File(requireNotNull(javaClass.getResource("/screens/junie")).toURI()).parentFile!!
        val files = root.walkTopDown().filter { it.extension == "ansi" || it.extension == "txt" }.toList()
        assertTrue("only ${files.size} screens", files.size > 100)
        val wrong = files.flatMap { file ->
            val text = file.readText()
            val own = file.relativeTo(root).path.substringBefore('/')
            // Every screen as its own agent's, and Junie's screens as every other agent's.
            (if (own == "junie") agents else agents.filter { it != null && own.startsWith(it) })
                .filter { detectPrompt(text, true, it)?.junieDialog == true }.map { "${file.name} as $it" }
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
