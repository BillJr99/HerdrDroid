package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.18 (the user, 2026-12-16: "Hermes had a message that herdrdroid couldnt parse please fix in 2.2.18"). Hermes's log
 * shows a clarify question open from 06:31 to 06:40 and, from 06:33, a subagent's execute_code approval waiting at the
 * same time. Hermes's classic CLI then draws both panels: the approval box, the clarify box right under it, and the
 * approval's hint ("Enter to confirm") under both, because the approval owns the arrows and Enter. The app found
 * neither: the clarify parser wants its own hint under its box, and the approval parser read the clarify box as the
 * approval. The fixtures (captures/hd2218-hermes-unparsed/hermes) are the 2.2.15 approval capture with the clarify panel drawn
 * by Hermes's own wrapping rules for the exact question, host names replaced with ones of the same length; the
 * answered screen holds the summary lines from the Hermes pane that morning.
 */
@RunWith(AndroidJUnit4::class)
class HermesClarifyUnderApproval2218Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2218-hermes-unparsed/hermes/$name.txt")).readText()

    private fun card(text: String): Prompt? =
        detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(text)), blocked = false, agent = "hermes")?.forCard()

    private val approvalLabels = listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny", "Show full command")
    private val question = "HostPC can check HostPC2 over SSH, but neither HostPC nor Oracle has a confirmed way to send " +
        "Telegram alerts independently. Which delivery route should the reverse monitor use? Please don’t send credentials."

    /** Both panels: the approval is the card (it takes the keys), and the clarify question is shown in it, not dropped. */
    @Test fun aClarifyUnderAnApprovalMakesTheApprovalCardAndKeepsTheQuestion() {
        val s = screen("approval-over-clarify")
        val c = checkNotNull(card(s)) { "no card for the stacked panels" }
        assertFalse(c.terminalReview)
        assertFalse(c.unreadQuestion)
        assertEquals(approvalLabels, c.choices.map { it.label })
        assertEquals("1", c.selected)
        assertTrue(c.question, c.question.contains("Dangerous Command"))
        // Arrows and Enter only: a digit would answer the clarify panel underneath instead.
        for (choice in c.choices) assertTrue("${menuKeys(c, choice)}", menuKeys(c, choice)!!.all { it in setOf("up", "down", "enter") })
        val shown = c.shownParts().details.joinToString(" ")
        assertTrue(shown, shown.contains(question))
        assertTrue(shown, shown.contains("I’ll provision a send-only Telegram command on HostPC (Recommended)"))
        assertTrue(cardGuardScreenMatches(s, cardGuardScreen(s, c, "hermes"), "hermes"))
    }

    /** Once the approval is answered, the same clarify panel alone is its own question card with every choice. */
    @Test fun theClarifyAloneIsAQuestionCard() {
        val c = checkNotNull(card(screen("clarify-alone")))
        assertTrue(c.hermesClarify)
        assertFalse(c.terminalReview)
        assertEquals(question, c.question)
        assertEquals(listOf("I’ll provision a send-only Telegram command on HostPC (Recommended)",
            "I’ll identify an existing independent sender", "Defer reverse alerts and keep the current HostPC monitor", "Other"),
            c.choices.map { it.label })
        assertEquals("1", c.selected)
        assertEquals(listOf("down", "enter"), menuKeys(c, c.choices[1]))
    }

    /** The one-line summaries Hermes leaves in its history ("? Clarify: … → answer", "→ allowed once") are no question. */
    @Test fun theAnsweredSummariesAreNoCard() {
        assertNotNull(screen("answered"))
        assertNull(card(screen("answered")))
    }
}
