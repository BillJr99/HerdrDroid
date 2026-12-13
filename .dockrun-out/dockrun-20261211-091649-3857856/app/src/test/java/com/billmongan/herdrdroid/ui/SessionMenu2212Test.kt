package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.billmongan.herdrdroid.HermesSessionGone
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.PastSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Sessions dialog's list identity, a cleared pick error, and a vanished row that needs no second read. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1200dp")
class SessionMenu2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun menuIdentityFollowsTheAgent() {
        val hermes = SessionMenuIdentity("example", "p1", "terminal-a", "/demo", "hermes")
        assertNotEquals(hermes, hermes.copy(agent = "claude"))
        assertNotEquals(hermes, hermes.copy(cwd = "/other"))
        assertNotEquals(hermes, hermes.copy(terminalId = "terminal-b"))
        assertNotEquals(hermes, hermes.copy(serverId = "other"))
    }

    @Test fun changingTheAgentClearsTheShownRows() {
        val identity = mutableStateOf(SessionMenuIdentity("example", "p1", "terminal-a", "/demo", "hermes"))
        val seen = mutableListOf<SessionMenuModel>()
        rule.setContent {
            val menu = rememberSessionMenu(identity.value)
            SideEffect { if (seen.lastOrNull() !== menu) seen += menu }
            Text(menu.sessions?.firstOrNull()?.title ?: "loading")
        }
        rule.runOnIdle {
            seen.last().sessions = listOf(PastSession("session-a", "/demo/state.db", 1, "First stored session", 0))
        }
        rule.onNodeWithText("First stored session").assertIsDisplayed()
        identity.value = identity.value.copy(agent = "claude")
        rule.waitForIdle()
        rule.onNodeWithText("loading").assertIsDisplayed()
        rule.onNodeWithText("First stored session").assertDoesNotExist()
        assertNull(seen.last().sessions)
    }

    @Test fun aSuccessfulRefreshClearsThePickError() = runBlocking {
        val menu = SessionMenuModel()
        menu.pickProblem = "That session is no longer available."
        menu.refresh { Result.success(listOf(PastSession("session-b", "/demo/state.db", 1, "Next", 0))) }
        assertNull(menu.pickProblem)
        assertEquals("session-b", menu.sessions!!.single().ref)
    }

    @Test fun aFollowUpReadKeepsThePickErrorUntilTheNextPoll() = runBlocking {
        val menu = SessionMenuModel()
        menu.pickProblem = "Couldn't switch sessions: the pane isn't idle."
        menu.refresh(clearPick = false) { Result.success(listOf(PastSession("session-b", "/demo/state.db", 1, "Next", 0))) }
        assertEquals("Couldn't switch sessions: the pane isn't idle.", menu.pickProblem)
        menu.refresh { Result.success(listOf(PastSession("session-b", "/demo/state.db", 1, "Next", 0))) }
        assertNull(menu.pickProblem)
    }

    @Test fun aVanishedSessionUsesTheListItAlreadyRead() {
        val menu = SessionMenuModel()
        val fresh = listOf(PastSession("session-b", "/demo/state.db", 2, "Next", 0))
        val gone = HermesSessionGone("That session is no longer available. The list has been refreshed.", fresh)
        assertTrue(menu.takeFailure(gone))
        assertEquals(fresh, menu.sessions)
        assertEquals(gone.message, menu.pickProblem)
        assertFalse(menu.takeFailure(IllegalStateException("Hermes is working. Switch sessions once it's done.")))
    }

    @Test fun oneSessionReadDoesNotWaitForTheNextPoll() = runBlocking {
        withTimeout(1_000) {
            var reads = 0
            pollSessionList(keepPolling = false, picking = { false }, pollMs = 60_000) { reads++ }
            assertEquals(1, reads)
        }
    }

    @Test fun cancellingTheOpenSessionPollStopsIt() = runBlocking {
        withTimeout(2_000) {
            var reads = 0
            val job = launch {
                pollSessionList(keepPolling = true, picking = { false }, pollMs = 60_000) { reads++ }
            }
            while (reads < 1) yield()
            job.cancel()
            job.join()
            assertEquals(1, reads)
            assertTrue(job.isCancelled)
        }
    }

    @Test fun aTapDropsTheListReadAlreadyInFlight() = runBlocking {
        val menu = SessionMenuModel()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val job = launch {
            menu.refresh {
                started.complete(Unit)
                release.await()
                Result.success(listOf(PastSession("stale", "/demo/state.db", 1, "Stale", 0)))
            }
        }
        started.await()
        menu.beginPick()
        release.complete(Unit)
        job.join()
        assertNull(menu.sessions)
    }
}
