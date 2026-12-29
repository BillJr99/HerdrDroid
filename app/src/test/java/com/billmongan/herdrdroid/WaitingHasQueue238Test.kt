package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.WaitingPlace
import com.billmongan.herdrdroid.ui.ChatOwn
import com.billmongan.herdrdroid.ui.QuestionsScreen
import com.billmongan.herdrdroid.ui.WaitingList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd238-waiting-has-queue: the page always holds every open request, including the chat's own (marked),
 * never says nothing while something is open, keeps last rows with a reason when a server cannot be read,
 * and gives one quiet line to a request that ran out.
 */
@RunWith(AndroidJUnit4::class)
class WaitingHasQueue238Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun hasTextShown(text: String): Boolean =
        rule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The chat's own request is listed too, and marked as also being in that chat. */
    @Test fun theChatsOwnRequestIsListedAndMarked() {
        val rig = AskRig(AskSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            rig.a.ask("Q-own", summary = "Make an alpha marker.")
            rig.read()
            val row = rig.row("Q-own")
            val own = ChatOwn(rig.a.server.id, rig.a.pane(), setOf(row.noteKey), emptySet())
            rule.setContent { Column { WaitingList(rig.vm, "list", own, WaitingPlace()) } }
            rule.waitForIdle()
            assertTrue("the chat's own request is on the page", hasTextShown("Make an alpha marker."))
            assertTrue("it is marked as also in the chat", hasTextShown("Also in this chat"))
            // The badge may leave it out of the chat's own screen, but never says 0 while it is open.
            assertEquals(1, rig.vm.waiting.count(own))
        } finally {
            rig.close()
        }
    }

    /** A server whose read failed keeps its last rows, says why, and recovers when the read works. */
    @Test fun afailedReadSaysSoAndRecovers() {
        val rig = AskRig(AskSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            rig.a.ask("Q-a", summary = "Alpha marker.")
            rig.b.ask("Q-b", summary = "Beta marker.")
            rig.b.listFails = true
            rig.read()
            rule.setContent { QuestionsScreen(rig.vm) }
            rule.waitForIdle()
            assertTrue(hasTextShown("Could not read the approval queue on Server-Beta"))
            assertFalse("never nothing while a server is unread", hasTextShown("Nothing is waiting"))
            rig.b.listFails = false
            rig.read()
            rule.waitForIdle()
            assertFalse(hasTextShown("Could not read the approval queue on Server-Beta"))
        } finally {
            rig.close()
        }
    }

    /** A request that ran out of time gets one quiet line, until dismissed. */
    @Test fun aranOutRequestGetsOneQuietLineUntilDismissed() {
        val rig = AskRig(AskSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            rig.a.ask("Q-out", summary = "Expiring marker.")
            rig.read()
            val outKey = rig.row("Q-out").noteKey
            rig.a.items.getValue("Q-out").put("expires", System.currentTimeMillis() / 1000 - 1)
            rig.read()
            rule.setContent { QuestionsScreen(rig.vm) }
            rule.waitForIdle()
            assertTrue(hasTextShown("Ran out: Expiring marker."))
            rule.onNodeWithTag("ran-out-dismiss-$outKey", useUnmergedTree = true).performClick()
            rule.waitForIdle()
            assertFalse(hasTextShown("Ran out: Expiring marker."))
            rig.read()
            rule.waitForIdle()
            assertFalse("a dismissed line stays away at the next read", hasTextShown("Ran out: Expiring marker."))
        } finally {
            rig.close()
        }
    }

    /** With every server read and nothing open, the page says so. */
    @Test fun nothingWaitsOnlyWhenEveryConnectedServerWasReadEmpty() {
        val rig = AskRig(AskSide("Server-Alpha"), AskSide("Server-Beta"))
        try {
            rig.read()
            rule.setContent { QuestionsScreen(rig.vm) }
            rule.waitForIdle()
            assertTrue(hasTextShown("Nothing is waiting"))
        } finally {
            rig.close()
        }
    }
}
