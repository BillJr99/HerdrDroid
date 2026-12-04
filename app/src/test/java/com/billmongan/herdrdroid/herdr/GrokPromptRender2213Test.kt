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
 * 2.2.13 (Bill, 2026-12-03: "Grok is stuck with a question that won't render in herdrdroid even in terminal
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
            assertTrue(always.all { blockedChoiceReason(it) != null })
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
}
