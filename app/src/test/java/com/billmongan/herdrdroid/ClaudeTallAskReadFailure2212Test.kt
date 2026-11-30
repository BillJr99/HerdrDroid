package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ClaudeTallAskScanVm2212Test.Fixture
import com.billmongan.herdrdroid.ClaudeTallAskScanVm2212Test.SlidingDialog
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.2.12 crash on every launch after the biometric unlock. The likely cause, found by reading the code
 * (there is no device trace): the last pane reopened at sign-in showed a Claude Ask dialog taller than
 * the pane, and readPane's tall-dialog recovery made its SSH reads (history, the 3-second visible
 * reads, pane get) outside `quietly`, so a read that timed out (exit -2) could escape readPane and
 * AgentScreen's LaunchedEffect and end the activity. Each test fails one kind
 * of read inside the recovery and checks that the read is absorbed: readPane returns, the card falls
 * back to the text the screen shows (a review card), and the pane's dispatch lease is released.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ClaudeTallAskReadFailure2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun corpus(path: String): String =
        checkNotNull(javaClass.getResource("/claudecorpus/$path")) { path }.readText()

    /** True while the read comes from inside the tall Claude Ask recovery or the manual rescan. */
    private fun inTallRecovery(): Boolean = Thread.currentThread().stackTrace.any {
        "recoverTallClaudeAsk" in it.methodName || "recoverTallClaudeAsk" in it.className
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.tallAsk() {
        val dialog = SlidingDialog(corpus("q3-longdesc/t3-60.visible.ansi"), corpus("q3-longdesc/t3-60x21.visible.ansi"), initialFocus = 5)
        dynamicScreen = { dialog.render() }
        onKeySent = { dialog.sendKey(it) }
    }

    /** The startup shape: the last agent, this Claude pane, reopened right after sign-in, then read. */
    private fun Fixture.openAndReadTwice() {
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
    }

    private fun Fixture.assertFellBackToShownText(label: String) {
        assertTrue("$label: the pane shows the screen's text", vm.paneText.isNotBlank())
        val card = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText)
        assertTrue("$label: falls back to the review card of the shown text: $card", card == null || card.terminalReview)
        val released = paneDispatch().tryAcquire("fixture-g8" to "p1")
        assertNotNull("$label: the pane dispatch lease is released", released)
        released?.invoke()
    }

    @Test fun historyReadTimeoutInsideRecoveryDoesNotEscapeReadPane() = fixture {
        tallAsk()
        failImmediate = { command, _ -> inTallRecovery() && "'--source' 'recent'" in command }
        openAndReadTwice()
        assertFellBackToShownText("history exit -2")
        // A failed history read is not "no more history": no arrow scan starts on a link that just failed.
        assertTrue("no key sent after a failed history read: $sent", sent.isEmpty())
        runBlocking { vm.readPane("p1") }
        assertTrue("still no key on the next read: $sent", sent.isEmpty())
    }

    @Test fun visibleThreeSecondReadTimeoutInsideRecoveryDoesNotEscapeReadPane() = fixture {
        tallAsk()
        failImmediate = { command, timeout -> inTallRecovery() && timeout == 3L && "'--source' 'visible'" in command }
        openAndReadTwice()
        assertFellBackToShownText("visible 3 s exit -2")
        // The aborted scan is remembered, so later reads don't scan again on every poll.
        val sends = sent.size
        runBlocking { vm.readPane("p1") }
        assertEquals("no new scan after an aborted one", sends, sent.size)
    }

    @Test fun paneGetTimeoutInsideRecoveryDoesNotEscapeReadPane() = fixture {
        tallAsk()
        failImmediate = { command, _ -> inTallRecovery() && command.endsWith("'pane' 'get' 'p1'") }
        openAndReadTwice()
        assertFellBackToShownText("pane get exit -2")
        assertTrue("no arrow went out without a guarded pane read: $sent", sent.isEmpty())
    }

    @Test fun everyReadInsideRecoveryFailingDoesNotEscapeReadPane() = fixture {
        tallAsk()
        failImmediate = { _, _ -> inTallRecovery() }
        openAndReadTwice()
        assertFellBackToShownText("all reads exit -2")
    }

    @Test fun manualRescanWithTimedOutReadsReportsFailureInsteadOfThrowing() = fixture {
        tallAsk()
        openAndReadTwice()
        // Every 3-second visible read now times out, the rescan's own first read included.
        failImmediate = { command, timeout -> timeout == 3L && "'--source' 'visible'" in command }
        assertFalse(runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") })
        assertEquals(QUESTION_RESCAN_FAILED, vm.questionRescanNote("fixture-g8", "p1"))
        assertFalse(vm.isScanningTallAsk("fixture-g8", "p1"))
        val released = paneDispatch().tryAcquire("fixture-g8" to "p1")
        assertNotNull("the pane dispatch lease is released", released)
        released?.invoke()
    }

    /** The backstop: whatever a screen read throws, AgentScreen's read loop says so and keeps going. */
    @Test fun agentScreenReadLoopSurvivesAThrowingScreenRead() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val target = Pane("w1:p1", "w1:t1", "w1", "claude", Status.NEEDS_YOU, "", "/fixture")
        var reads = 0
        try {
            rule.runOnUiThread {
                @Suppress("UNCHECKED_CAST")
                (AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }.get(vm)
                    as androidx.compose.runtime.MutableState<List<Pane>>).value = listOf(target)
                vm.openPane(target.id)
            }
            rule.mainClock.autoAdvance = false
            rule.setContent {
                AgentScreen(vm, target.id, readScreen = { reads++; throw HerdrError("timed out after 3 s", -2) })
            }
            rule.mainClock.advanceTimeBy(100)
            rule.runOnUiThread { Snapshot.sendApplyNotifications() }
            rule.mainClock.advanceTimeBy(2_000)
            rule.runOnUiThread {
                assertTrue("the read loop kept going after a failed read: $reads", reads >= 2)
                assertEquals("the failure is shown with the fixed message", SCREEN_READ_FAILED, vm.paneReadProblem)
            }
        } finally {
            vm.clearForTest()
        }
    }
}
