package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.questions.*
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.bangStateText
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BangProgress235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val ask = TextItem("ask", "Please run `! make install`.")
    private val input = UserItem("run", "! make install")

    private fun fixture(block: Fixture.(BangCard) -> Unit) {
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("run-cards", 0).edit().clear().commit()
        val phone = Fixture("claude", "idle")
        try {
            phone.vm.readBangCards("bang", phone.pane, listOf(ask))
            phone.block(phone.vm.bangCards.cards.single())
        } finally {
            phone.vm.clearForTest()
        }
    }

    @Test fun onlyTheResultOfThisRunCompletesItsCard() = fixture { card ->
        vm.bangCards.put(card, BangRun(BangState.QUEUED, rowId = 42L))
        vm.bangCards.endRow(42L, ran = true)
        fun status() = bangStateText(card, vm.bangRun(card))
        val before = listOf(UserItem("old", input.text), NoteItem("old-out", "done"), ask)
        vm.readBangCards("bang", pane, before)
        assertEquals("Sending…", status())
        vm.readBangCards("bang", pane, before + input)
        assertEquals("Running…", status())
        assertEquals(0, vm.bangCardsWaiting())
        assertEquals(card, vm.bangCardsInPane(pane, includeReceipts = true).single())
        vm.runBangCommand(card)
        assertTrue(vm.queued.isEmpty())
        vm.readBangCards("bang", pane, before + input + NoteItem("out", "(no output)"))
        assertTrue(vm.bangCards.cards.isEmpty())
        assertEquals("Claude ran the command: (no output)", vm.notice)
        vm.readBangCards("bang", pane, before + input)
        assertTrue(vm.bangCards.cards.isEmpty())
    }

    @Test fun aManualRunThatMovesToTheBackgroundWaitsForItsOwnResult() = fixture { card ->
        val log = listOf(ask, input, NoteItem("move", "Moved to the background (ID b1) and still running."),
            NoteItem("other", "Background command (ID b2) finished."))
        vm.readBangCards("bang", pane, log)
        assertEquals("Running…", bangStateText(card, vm.bangRun(card)))
        vm.readBangCards("bang", pane, log + NoteItem("end", "Background command (ID b1) finished."))
        assertTrue(vm.bangCards.cards.isEmpty())
        assertEquals("Claude ran the command: Background command (ID b1) finished.", vm.notice)
        assertTrue(vm.bangCardsShown(includeReceipts = true).isEmpty())
    }
}
