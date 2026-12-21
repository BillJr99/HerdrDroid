package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ui.terminalDialogState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 2.2.13 (the user, 2026-12-03: "Grok is stuck with a question that won't render in herdrdroid even in terminal
 * view"). Grok 4.7 in auto-review mode draws its approval box with the options numbered from 2, because the
 * always-approve row is unnumbered and sits last. Two real screens (paths sanitized).
 */
@RunWith(RobolectricTestRunner::class)
class GrokPromptRender2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/grok-4.7-2213/$name")).readText()

    private fun check(name: String, header: String) {
        val screen = capture(name)
        assertTrue(showsQuestionDialog(screen))
        for (blocked in listOf(true, false)) {
            val p = assertNotNull_(detectPrompt(screen, blocked = blocked, agent = "grok"))
            assertEquals(listOf("2", "3"), p.choices.filter { blockedChoiceReason(it) == null }.map { it.keys })
            assertEquals("Yes, proceed", p.choices.first { it.keys == "2" }.label)
            assertEquals("No, reject (type to add feedback)", p.choices.first { it.keys == "3" }.label)
            assertEquals("2", p.selected)
            assertTrue(p.question, p.question.contains(header))
            // The always-approve row is shown, never offered as a tap.
            val always = p.choices.filter { it.label.contains("always-approve") }
            assertEquals(1, always.size)
            assertEquals(GROK_ALWAYS_APPROVE, always.single().keys)
            assertNotNull(blockedChoiceReason(always.single()))
            assertEquals(listOf("enter"), menuKeys(p, p.choices.first { it.keys == "2" }))
            assertEquals(listOf("down", "enter"), menuKeys(p, p.choices.first { it.keys == "3" }))
        }
    }

    private fun <T> assertNotNull_(v: T?): T { assertNotNull("no prompt detected", v); return v!! }

    @Test fun autoReviewCardIsAQuestion() = check("grok-prompt-auto-review.txt", "Auto-review can't approve")
    @Test fun permissionRuleCardIsAQuestion() = check("grok-prompt-permission-rule.txt", "permission rule asks")

    private val older = "  ┃\n  ┃  ›  Earlier command\n  ┃  │ ls\n  ┃\n  ┃  2 (●) Yes, proceed\n  ┃  3 (○) No, reject (type to add feedback)\n  ┃    (○) Yes, and don't ask again for anything (always-approve mode)\n  ┃\n\n  2/3:select  │  Tab:next option  │  Ctrl+f:expand  │  Ctrl+c:cancel  │  Esc:scrollback\n\n   ◆ Working… 3s\n"

    @Test fun variantsOfTheScreenStillParse() {
        for (name in listOf("grok-prompt-auto-review.txt", "grok-prompt-permission-rule.txt")) {
            val raw = capture(name)
            val screens = mapOf(
                "trailing blanks" to raw + "\n".repeat(20),
                "scrollback above" to older + raw,
                "scrollback above and blanks" to older + raw + "\n".repeat(12),
                "forPhone" to forPhone(raw),
            )
            for ((label, s) in screens) for (agent in listOf("grok", null)) {
                val p = detectPrompt(s, blocked = true, agent = agent)
                assertNotNull("$name / $label / agent=$agent: no prompt", p)
                assertEquals("$name / $label", "Yes, proceed", p!!.choices.first { it.keys == "2" }.label)
            }
        }
    }

    @Test fun terminalViewKeepsTheDialogFocused() {
        for (name in listOf("grok-prompt-auto-review.txt", "grok-prompt-permission-rule.txt")) {
            for (s in listOf(capture(name), capture(name) + "\n".repeat(15))) {
                val p = detectPrompt(s, blocked = true, agent = "grok")
                val st = terminalDialogState(s, "grok", null, p, com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU)
                assertTrue("$name: identity ${st.identity}", st.identity?.startsWith("dialog:") == true)
                assertNotNull("$name: no focused line", st.focusedLine)
            }
        }
    }

    private fun state(screen: String, agent: String?, status: com.billmongan.herdrdroid.herdr.Status = com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU) =
        terminalDialogState(screen, agent, null, detectPrompt(screen, blocked = true, agent = agent), status)

    private val strayRow = "  (○) stray output (always-approve mode)"

    /** Finding 1 of the f6790ce7 review: the Grok-only row is never evidence for another harness's dialog. */
    @Test fun theUnnumberedRowIsNotEvidenceForOtherHarnessesDialogs() {
        val codex = "  Would you like to run the following command?\n\n  $ echo hi\n\n› 1. Yes, proceed (y)\n  2. No, and tell Codex what to do differently (esc)\n"
        val footer = "  Press enter to confirm or esc to cancel\n"
        assertTrue("baseline", state(codex + footer, "codex").identity?.startsWith("dialog:") == true)
        assertTrue("codex", state(codex + strayRow + "\n" + footer, "codex").identity?.startsWith("dialog:") != true)
        val claude = " Do you want to proceed?\n ❯ 1. Yes\n   2. No, and tell Claude what to do differently (esc)\n"
        val cf = "\n Esc to cancel · Tab to amend\n"
        assertTrue("baseline claude", state(claude + cf, "claude").identity?.startsWith("dialog:") == true)
        assertTrue("claude", state(claude + strayRow + cf, "claude").identity?.startsWith("dialog:") != true)
        val menu = "  Pick one\n  ❯ 1. Alpha\n    2. Beta\n"
        for (agent in listOf("opencode", "omp", null)) {
            assertTrue("$agent", state(menu + strayRow + "\n  ↑↓ select · enter confirm · esc dismiss\n", agent).identity?.startsWith("dialog:") != true)
        }
    }

    @Test fun grokOnlyAcceptsTheRowDirectlyUnderItsOwnBox() {
        val raw = capture("grok-prompt-permission-rule.txt")
        assertTrue(state(raw, "grok").identity?.startsWith("dialog:") == true)
        // The same screen read as another harness, or as no harness: no Grok sentinel, no evidence.
        for (agent in listOf("claude", "codex", "opencode", "omp")) assertTrue(agent, state(raw, agent).identity?.startsWith("dialog:") != true)
        // Extra text between the row and the footer is still refused.
        val extra = raw.replace("  ┃\n\n  2/3:select", "  ┃\n  some stray output\n  2/3:select")
        assertTrue(extra != raw)
        assertTrue(state(extra, "grok").identity?.startsWith("dialog:") != true)
        // An unframed or non-adjacent copy of the row is refused too.
        val unframed = raw.replace("  ┃    (○) Yes, and", "       (○) Yes, and")
        assertTrue(unframed != raw)
        assertTrue(state(unframed, "grok").identity?.startsWith("dialog:") != true)
        // A non-Grok dialog under agent "grok" with the row below it has no sentinel either.
        val menu = "  Pick one\n  ❯ 1. Alpha\n    2. Beta\n" + strayRow + "\n  ↑↓ select · enter confirm · esc dismiss\n"
        assertTrue(state(menu, "grok").identity?.startsWith("dialog:") != true)
    }
}
