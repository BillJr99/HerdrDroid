package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.herdr.OmpLongApproval.COMMAND
import com.billmongan.herdrdroid.herdr.OmpLongApproval.OTHER
import com.billmongan.herdrdroid.herdr.OmpLongApproval.WIDTHS
import com.billmongan.herdrdroid.herdr.OmpLongApproval.screen
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 2.3.1: an Oh My Pi approval of a long command showed no card that could be answered, in chat or in Waiting on you. */
class OmpLongApproval231Test {
    private fun plain(s: String) = sanitizeLivePaneText(stripUntrustedAnsi(s))
    private fun read(s: String, blocked: Boolean = true) = checkNotNull(detectPrompt(plain(s), blocked, "omp")) { "no card" }.forCard()
    private val calls = listOf(PiCall("c", COMMAND))
    private val labels = listOf("Approve", "Approve bash for this session", "Deny")

    @Test fun theBoxIsReadAtEveryWidth() {
        for (w in WIDTHS) for (blocked in listOf(true, false)) {
            val p = read(screen(w), blocked)
            assertTrue("$w", p.ompApproval)
            assertFalse("$w", p.terminalReview)
            assertEquals("$w", labels, p.choices.filter { it.keys != OMP_STEER }.map { it.label })
            assertEquals("$w", listOf(listOf("enter"), listOf("down", "enter"), listOf("down", "down", "enter")), p.choices.take(3).map { menuKeys(p, it) })
            assertTrue("$w", isOmpCut(p))
            assertEquals("$w", COMMAND, withOmpLog(p, calls)!!.parts!!.command)
            assertEquals("$w", "a tool approval is open", extraScreenNeedsYouReason(screen(w), "omp"))
            assertTrue("$w", Regex(extraScreenWakeRegex("omp")!!).containsMatchIn(plain(screen(w))))
        }
    }

    /** The fault: a card with the command from the log, or with the note that a part is hidden, never counted as read. */
    @Test fun twoReadsConfirmTheCardWithAndWithoutTheLog() {
        for (w in WIDTHS) for (log in listOf(calls, emptyList())) {
            val confirm = QuestionConfirm()
            val shows = (0..1).map { tick ->
                val s = plain(screen(w, tick))
                confirm.decide("p", questionRead(s, withOmpLog(read(s), log)!!.forCard(), "omp", null, true)).shows
            }
            assertEquals("$w log=${log.size}", listOf(CardShows.READING, CardShows.CARD), shows)
        }
    }

    /** "type to deny and steer" starts to show: the box takes text. Cut before those words, nothing says so. */
    @Test fun theTypedRowIsOfferedWhenItsHintIsCut() {
        for ((w, there) in listOf(134 to true, 93 to true, 91 to true, 60 to false, 57 to false))
            assertEquals("$w", there, read(screen(w)).choices.any { it.keys == OMP_STEER })
        // Other words that start the same are not that hint.
        assertFalse(read(screen(134).replace("type to deny and steer", "type to deny all of it")).choices.any { it.keys == OMP_STEER })
    }

    @Test fun theGuardHoldsWhileTheTimesMoveAndRefusesAnotherDialog() {
        for (w in WIDTHS) {
            val s = screen(w)
            val guard = cardGuardScreen(s, read(s), "omp")
            assertTrue("$w: $guard", guard.startsWith("r:"))
            for (tick in 1..3) assertTrue("$w tick $tick", cardGuardScreenMatches(screen(w, tick), guard, "omp"))
            for ((what, other) in changed(w)) assertFalse("$w $what", cardGuardScreenMatches(other, guard, "omp"))
        }
    }

    @Test fun bothChecksOnTheComputerAgree() {
        val hasPython = listOf("/usr/bin/python3", "/bin/python3").any { File(it).canExecute() }
        val run = OmpApproval2212Test()
        for (python in listOfNotNull(false, true.takeIf { hasPython })) for (w in WIDTHS) {
            for (tick in 0..2) assertEquals("$w python=$python tick $tick", 0, run.runCheck(python, screen(w), screen(w, tick)))
            for ((what, other) in changed(w)) assertEquals("$w python=$python $what", CARD_CHANGED_EXIT, run.runCheck(python, screen(w), other))
        }
    }

    private fun changed(w: Int) = listOf("command" to screen(w, command = OTHER), "highlight" to screen(w, selected = 2),
        "closed" to OmpLongApproval.running(w), "another model or folder" to screen(w).replace("garden ▶", "meadow ▶").replace("…rden ▶", "…adow ▶"))

    @Test fun theToolBoxAloneIsNoQuestion() {
        for (w in WIDTHS) for (blocked in listOf(true, false)) {
            val s = plain(OmpLongApproval.running(w))
            assertEquals("$w", emptyList<Choice>(), detectPrompt(s, blocked, "omp")?.choices.orEmpty())
            assertNull("$w", ompToolApproval(s))
            assertNull("$w", extraScreenNeedsYouReason(s, "omp"))
        }
    }

    /** An answered box over newer text is history, and a box whose hint row is something else is not this one. */
    @Test fun anOldBoxOrAnotherHintIsNoApproval() {
        assertNull(ompToolApproval(plain(screen(93)) + "\nThe tests ran."))
        assertNull(ompToolApproval(plain(screen(93)).replace("↑/↓ choose · ⏎ select", "↑/↓ scroll · ⏎ close")))
    }
}
