package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 (the user, 2026-11-30: "it won't let me click approve from herdrdroid"; then the card still showed a
 * question answered at the computer). Oh My Pi's approval box for a tool with nothing to show (commit) has
 * only a blank row above its options, and its status row carries a git segment ("> ⑂ master *1 ▶──").
 * Goldens: live captures from a probe pane (2026-11-30): the box, and the same pane after it was answered.
 */
class OmpApprovalNoCommand2213Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val ansi = res("/screens/omp/live-2026-11-30-approval/commit-approval.ansi")
    private val after = res("/screens/omp/live-2026-11-30-approval/after-answered.ansi")
    private fun card(s: String) = detectPrompt(stripAnsi(s), true, "omp")

    @Test fun theBoxWithoutACommandIsACard() {
        val p = checkNotNull(card(ansi)) { "no card" }
        assertTrue(p.ompApproval)
        assertEquals(listOf("Approve", "Deny"), p.choices.filter { it.keys != OMP_STEER }.map { it.label })
        assertEquals("1", p.selected)
        assertTrue(p.question, p.question.contains("commit"))
    }

    @Test fun approveSendsEnterAndDenyArrowThenEnter() {
        val p = checkNotNull(card(ansi))
        val approve = p.choices.first { it.label == "Approve" }
        val deny = p.choices.first { it.label == "Deny" }
        assertEquals(listOf("enter"), menuKeys(p, approve))
        assertEquals(listOf("down", "enter"), menuKeys(p, deny))
        assertFalse("never typed", cardMayTypeChoice(p, approve))
    }

    @Test fun theGuardSurvivesTheSpinnerAndTimerTickingWithAGitSegment() {
        val p = checkNotNull(card(ansi))
        val guard = cardGuardScreen(ansi, p, "omp")
        assertTrue(guard, guard.startsWith("r:"))
        val ticked = Regex("([⠀-⣿]) ([0-9]+)s").replace(ansi) { m -> "${m.groupValues[1]} ${m.groupValues[2].toInt() + 5}s" }
        assertNotEquals(ansi, ticked)
        assertTrue(cardGuardScreenMatches(ticked, guard, "omp"))
        val spun = ticked.replace(Regex("[⠀-⣿]"), "⠋")
        assertTrue(cardGuardScreenMatches(spun, guard, "omp"))
        assertFalse(cardGuardScreenMatches(ansi.replace("❯ Approve", "  Approve").replace("  Deny", "❯ Deny"), guard, "omp"))
    }

    @Test fun aChangedGitBranchOrDirtyCountRefusesTheSend() {
        val p = checkNotNull(card(ansi))
        val guard = cardGuardScreen(ansi, p, "omp")
        for ((from, to) in listOf("master *1" to "master *2", "⑂ master" to "⑂ other", "master *1" to "master ?1", "master *1" to "main *1")) {
            val changed = ansi.replace(from, to)
            assertNotEquals("$from -> $to", ansi, changed)
            assertFalse("$from -> $to", cardGuardScreenMatches(changed, guard, "omp"))
        }
    }

    @Test fun theStatusRowDigestKeepsEverythingButTheSpinnerAndTimer() {
        val rows = cardScreenRows(ansi.lines(), "omp").map { stripAnsi(it) }
        val status = rows.single { it.startsWith("<status> ") }
        assertTrue(status, "⑂ master *1 ▶" in status && "27s" !in status && "⠧" !in status)
        assertEquals("<status> > ⬢ llmproxy/flagship__free > 📁 ~/scratch/probe-omp-approve > ⑂ master *1",
            status.substringBefore(" ▶"))
        // An idle status row (no timer cell) keeps its model, folder and Git segment too.
        assertEquals("<status> > ⬢ m > 📁 f > ⑂ b *1 ▶─", cardOmpStatusRow("π > ⬢ m > 📁 f > ⑂ b *1 ▶─"))
        assertEquals("<status> > ⬢ m > 📁 f > ⑂ b *1 ▶─", cardOmpStatusRow("⠋ 3m > ⬢ m > 📁 f > ⑂ b *1 ▶─"))
    }

    @Test fun aDialogAnsweredAtTheComputerLeavesNoCard() {
        assertNotNull(card(ansi))
        assertNull("the capture after the answer shows no dialog", card(after))
        assertFalse(stripAnsi(after).contains("Allow tool"))
    }
}
