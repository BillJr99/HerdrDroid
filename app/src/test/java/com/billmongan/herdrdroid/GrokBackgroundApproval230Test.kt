package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.approveAllAsk
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.menuKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.0: the approval Grok 1.0.116 drew for one of its other sessions (rows 1, 3, 4, 5 and the always-approve row). */
class GrokBackgroundApproval230Test {
    private val screen = checkNotNull(javaClass.getResource("/captures/hd230-grok/question.ansi")).readText()
    private val command = "ssh -o BatchMode=yes user@192.0.2.6 docker run --rm -v host-dockrun-proj-target:/t " +
        "eclipse-temurin:17-jdk ls -l /t/thumbv7em-none-eabihf/release/meterfw"
    private fun card(): Prompt = checkNotNull(detectPrompt(forPhone(screen), true, "grok"))

    @Test fun cardShowsTheWholeCommandTheReasonAndEveryNumberedRow() {
        val p = card()
        val shown = p.parts!!.blocks.joinToString("\n") { it.text }
        assertTrue(p.toString(), command in shown)
        assertTrue(shown, "raw docker run" in shown && "Bill" !in shown && "through host-dockrun" in shown)
        assertEquals(listOf("1", "3", "4", "5"), p.choices.map { it.keys }.filter { it.length == 1 })
        assertEquals("3", p.selected)
    }

    @Test fun plainYesAndNoComeFirstAndStandingRowsNeedTheDialog() {
        val p = card()
        val rows = p.answerRows()
        assertEquals(p.toString(), listOf("Yes, proceed", "No, reject (type to add feedback)"), rows.take(2).map { it.label })
        assertEquals(5, rows.size)
        rows.take(2).forEach { assertNull(it.label, approveAllAsk(p, it)) }
        assertNotNull(approveAllAsk(p, rows.single { it.label.startsWith("Always allow:") }))
        assertNull(approveAllAsk(p, rows.last())!!.keys)
    }

    @Test fun aReasonGrokCutShortIsSaid() {
        val p = card()
        assertTrue(p.parts!!.blocks.joinToString("\n") { it.text }, p.parts!!.blocks.any { "cut" in it.text && "Ctrl+F" in it.text })
    }

    /** Synthetic: the capture with its second command row ending as Grok ends a row it cut ("…  Ctrl+F"). */
    @Test fun aCommandRowGrokCutShortClipsTheCard() {
        val tail = "release/meterfw"
        assertTrue(tail in screen)
        val cut = checkNotNull(detectPrompt(forPhone(screen.replace(tail, "rel…  Ctrl+F")), true, "grok"))
        assertTrue(cut.toString(), cut.clipped)
        assertTrue(cut.parts!!.blocks.any { "cut" in it.text && "Ctrl+F" in it.text })
    }

    /** The captured screen cuts only the reason row: the note is enough, the command is whole. */
    @Test fun aReasonRowCutShortDoesNotClipTheCard() = assertFalse(card().clipped)

    /** The rows skip 2, so the arrows count drawn rows, not numbers. */
    @Test fun arrowsCountTheDrawnRows() {
        val p = card()
        val always = p.choices.first { it.keys == "1" }
        assertEquals(listOf("up", "enter"), menuKeys(p, always))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices.first { it.keys == "4" }))
        assertEquals(listOf("enter"), menuKeys(p, p.choices.first { it.keys == "3" }))
    }
}
