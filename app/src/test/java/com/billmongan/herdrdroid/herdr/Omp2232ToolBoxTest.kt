package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.2.32: Oh My Pi running a command drew a question card; its tool boxes are never prompts. */
class Omp2232ToolBoxTest {
    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/screens/omp/synthetic-2.2.32-tool-box/$name")) { name }.readText()

    private val approval = """
╭─ Allow tool: bash ────────────────────────────╮
│ Command: cd /home/user/work/app               │
│ ❯ Approve                                     │
│   Approve bash for this session               │
│   Deny                                        │
├───────────────────────────────────────────────┤
│ ↑/↓ choose · ⏎ select · Ctrl+⏎/Ctrl+Q approve · ⎋ deny · Ctrl+O details · type to deny and steer │
╰───────────────────────────────────────────────╯
""".trim('\n')

    private fun running(): List<Pair<String, String>> = listOf("running-docker.txt", "running-script.txt").flatMap { name ->
        val s = screen(name)
        val noOutputYet = s.lines().filterNot { "─ Output ─" in it }.joinToString("\n")
        val topScrolledOff = s.lines().drop(2).joinToString("\n")
        listOf(name to s, "$name, no output rule" to noOutputYet, "$name, top off screen" to topScrolledOff)
    }

    @Test fun aRunningCommandIsNoQuestionAndNoAlert() {
        for ((name, s) in running()) {
            for (blocked in listOf(false, true)) {
                val card = detectPrompt(s, blocked, "omp")
                assertEquals("$name blocked=$blocked: $card", 0, card?.choices?.size ?: 0)
            }
            assertNull(name, screenChoicePromptReason(s, "omp"))
            assertNull(name, extraScreenNeedsYouReason(s, "omp"))
        }
    }

    @Test fun anApprovalUnderAFinishedToolStillMakesItsCard() {
        val s = screen("running-docker.txt").lines().takeWhile { "⎋ Rerunning" !in it }.joinToString("\n") + "\n" + approval
        val card = detectPrompt(s, false, "omp")
        assertNotNull(card)
        assertEquals(listOf("Approve", "Approve bash for this session", "Deny", OMP_STEER_LABEL), card!!.choices.map { it.label })
        assertEquals("a tool approval is open", extraScreenNeedsYouReason(s, "omp"))
    }
}
