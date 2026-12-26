package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6, wanted item 1: "within 100 ms the card shows the chosen answer with a tick and Sending".
 *
 * These tests hold the state the card reads. They cannot run a Compose layout here (no emulator), so they
 * assert the two halves the card draws from: the tap is marked before any round trip begins, and it is
 * cleared only when the answer settles.
 */
@RunWith(AndroidJUnit4::class)
class CardTapOptimisticTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun vm() = AppViewModel(ApplicationProvider.getApplicationContext<Application>())

    private fun choice(label: String = "Approve") =
        com.billmongan.herdrdroid.herdr.Choice(label = label, keys = "1", pressEnter = false)

    @Test fun theTapIsMarkedBeforeAnyRoundTrip() {
        val model = vm()
        model.markTapped("srv", "pane-1", choice())
        // The card reads this set synchronously, so the tick and "Sending" can appear at once.
        assertEquals(setOf(AppViewModel.TappedChoice("srv", "pane-1", "1", "Approve")), model.tappedChoices)
    }

    @Test fun theMarkIsPerPaneAndTheNewestTapWins() {
        val model = vm()
        model.markTapped("srv", "pane-1", choice("Approve"))
        model.markTapped("srv", "pane-1", choice("Deny"))
        model.markTapped("srv", "pane-2", choice("Approve"))
        assertEquals(2, model.tappedChoices.size)
        assertTrue(model.tappedChoices.any { it.paneId == "pane-1" && it.label == "Deny" })
        assertFalse(model.tappedChoices.any { it.paneId == "pane-1" && it.label == "Approve" })
    }

    @Test fun clearingOnePaneLeavesAnotherTappedRowAlone() {
        val model = vm()
        model.markTapped("srv", "pane-1", choice())
        model.markTapped("srv", "pane-2", choice())
        model.clearTapped("srv", "pane-1")
        assertFalse(model.tappedChoices.any { it.paneId == "pane-1" })
        assertTrue(model.tappedChoices.any { it.paneId == "pane-2" })
    }

    @Test fun aTapWithNoServerIsNotMarked() {
        val model = vm()
        model.markTapped(null, "pane-1", choice())
        assertTrue(model.tappedChoices.isEmpty())
    }
}
