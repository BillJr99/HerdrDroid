package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

class ApprovalLayouts2220Test {
    private val hint = "↑↓ navigate  enter select  escape/ctrl+c cancel"
    private val original = checkNotNull(javaClass.getResource("/screens/pi/live-2026-11-29-gate/approval-60x21.txt")).readText()

    @Test fun piWrapKeepsQuestionAndChoices() {
        val expected = checkNotNull(activePiQuestion(original, null))
        for (help in listOf("↑↓ navigate  enter select\n escape/ctrl+c cancel",
            "↑↓ navigate\n enter select\n escape/ctrl+c cancel")) {
            val wrapped = original.replace(hint, help)
            assertNotEquals(original, wrapped)
            val p = checkNotNull(activePiQuestion(wrapped, null))
            assertEquals(expected.question, p.question)
            assertEquals(expected.choices.map { it.label }, p.choices.map { it.label })
            assertNull(activePiQuestion(wrapped + "\nNew output", null))
            assertNull(screenChoicePromptReason(wrapped + "\nNew output", "pi"))
        }
    }

    @Test fun piDoesNotJoinAcrossOutputOrAcceptPartialHints() {
        for (gap in listOf("\n\n", "\n busy\n", "\n other ")) {
            assertNull(activePiQuestion(original.replace(hint, "↑↓ navigate  enter select" + gap + "escape/ctrl+c cancel"), null))
        }
        assertNull(activePiQuestion(original.replace(hint, "↑↓ navigate  enter select"), null))
    }

    private fun tall() = checkNotNull(javaClass.getResource("/captures/hd2219/opencode/251-permission-wide.ansi"))
        .readText().lines().toMutableList().apply {
            val command = indexOfLast { "git clean" in it }
            this[command] = "  ┃  $ echo start"
            addAll(command + 1, List(63) { "  ┃  echo row-$it" })
        }.joinToString("\n")

    @Test fun tallPermissionKeepsTheCommandAndRequiresFocusForApproval() {
        val text = tall()
        val p = checkNotNull(detectPrompt(text, true, "opencode")).forCard()
        assertFalse(p.terminalReview)
        assertTrue((p.question + p.parts).contains("echo start"))
        assertTrue((p.question + p.parts).contains("echo row-62"))
        assertEquals(listOf("enter"), menuKeys(p, p.choices.first()))
        val plain = checkNotNull(detectPrompt(stripAnsi(text), true, "opencode")).forCard()
        assertNull(menuKeys(plain, plain.choices.first()))
        assertEquals(listOf("esc"), menuKeys(plain, plain.choices.last()))
    }

    @Test fun tallPermissionNeverReachesAcrossABreakOrAnotherDialog() {
        for (gap in listOf("new output", "  ┃  ⇆ select enter confirm", "  ┃  ...")) {
            val text = tall().replace("  ┃  echo row-30", gap)
            assertTrue(detectPrompt(text, true, "opencode")?.choices.isNullOrEmpty())
        }
    }
}
