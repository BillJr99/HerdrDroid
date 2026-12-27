package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneWarningResult
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class PaneWarningDetails2211VmTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val diagnostic = "Couldn't save diagnostic logs to its local database."
    private val generic = "A separate warning."
    private val changed = "A changed warning."

    private fun fixture(block: Fixture.() -> Unit) {
        val fixture = Fixture()
        try { fixture.block() } finally {
            fixture.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun idleReviewCountsOnlyUndismissedTextsAndChangedTextReappears() = fixture {
        seedCount(2)
        show(diagnostic, generic)
        assertEquals(2, vm.warningFor(pane))
        vm.dismissPaneWarning(pane.id, diagnostic)
        assertEquals(1, vm.warningFor(pane))
        vm.dismissPaneWarning(pane.id, generic)
        assertNull(vm.warningFor(pane))
        assertEquals(2, vm.rawWarningFor(pane))
        show(diagnostic, changed)
        assertEquals(listOf(changed), vm.paneWarningReview!!.warnings.map { it.text })
        assertEquals(1, vm.warningFor(pane))
    }

    @Test
    fun visibleWarningUsesCachedTextWithoutSendingKeysAndReappearsWhenTextChanges() = fixture {
        useClaude()
        val first = "⚠ Your login expires in 2 days · run /login to renew"
        val next = "⚠ Your login expires in 1 day · run /login to renew"
        seedCount(1, listOf(first))
        vm.openPaneWarnings(pane.id) { _, _, _ -> error("A visible warning does not open a panel") }
        val warning = vm.paneWarningReview!!.warnings.single()
        assertEquals("Renew login", warning.actionLabel)
        assertTrue(warning.actionGuidance.orEmpty().contains("/login"))
        vm.dismissPaneWarning(pane.id, first)
        assertNull(vm.warningFor(pane))
        seedCount(1, listOf(next))
        assertEquals(1, vm.warningFor(pane))
        vm.openPaneWarnings(pane.id)
        assertEquals(next, vm.paneWarningReview!!.warnings.single().text)
    }

    @Test
    fun refreshKeepsDismissedVisibleWarningWhenAnotherWarningDisappears() = fixture {
        useClaude()
        val login = "⚠ Your login expires in 2 days · run /login to renew"
        val hook = "⎿ SessionStart:startup hook failed"
        seedCount(2, listOf(login, hook))
        vm.openPaneWarnings(pane.id)
        vm.dismissPaneWarning(pane.id, login)

        refreshViewport(login)
        assertEquals(1, vm.rawWarningFor(pane))
        assertNull(vm.warningFor(pane))
        vm.openPaneWarnings(pane.id)
        assertTrue(vm.paneWarningReview!!.warnings.isEmpty())
    }

    @Test
    fun visibleReviewClearsWhenFreshViewportNoLongerHasTheWarning() = fixture {
        useClaude()
        val login = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(login))
        vm.openPaneWarnings(pane.id)
        assertEquals(listOf(login), vm.paneWarningReview!!.warnings.map { it.text })

        refreshViewport("Idle")
        assertNull(vm.warningFor(pane))
        assertNull(vm.paneWarningReview)
    }

    @Test
    fun nativeWarningActionDoesNotReplaceAnActiveWarningJob() = fixture {
        useClaude()
        val warning = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(warning))
        vm.openPaneWarnings(pane.id)
        val active = Job()
        try {
            warningJob(active)
            var submitted = false
            vm.runPaneWarningAction(pane.id, warning) { _, _ -> submitted = true; true }
            assertFalse(submitted)
            assertTrue(active.isActive)
        } finally {
            active.cancel()
        }
    }

    @Test
    fun nativeActionOnlyInvokesTheReviewedWarningAndLosesPermissionOnOccupantChange() = fixture {
        useClaude()
        val warning = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(warning))
        vm.openPaneWarnings(pane.id)
        vm.runPaneWarningAction(pane.id, "Unrecognized") { _, _ -> error("Wrong warning reached submit") }
        vm.runPaneWarningAction(pane.id, warning) { _, allowed ->
            assertTrue(allowed())
            replaceOccupant()
            assertFalse(allowed())
            false
        }
        assertNull(vm.paneWarningReview)
    }

    @Test
    fun chooseModelSendsOnlyOnExplicitActionAndRechecksTheLiveWarning() = fixture {
        useClaude()
        val viewport = checkNotNull(javaClass.getResource("/warnings-2212/claude-model-retirement-60x21.txt")).readText()
        refreshViewport(viewport)
        assertEquals(1, vm.warningFor(pane))
        vm.openPaneWarnings(pane.id)
        val warning = checkNotNull(vm.paneWarningReview).warnings.single()
        assertEquals("Choose model", warning.actionLabel)
        assertTrue(warning.canSubmitAction)
        assertTrue(writes.isEmpty())

        setLiveViewport(viewport.replace("Feb 19", "Feb 20"))
        var submitted = 0
        vm.runPaneWarningAction(pane.id, warning.text) { submitted++ }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, submitted)
        assertTrue(writes.isEmpty())

        setLiveViewport(viewport)
        vm.runPaneWarningAction(pane.id, warning.text) { submitted++ }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, submitted)
        assertEquals("'pane' 'run' 'p1' '/model'", writes.single().substringAfter("'pane' 'run'", "")
            .let { "'pane' 'run'$it" })
    }

    @Test
    fun diagnosticRestartGuidanceRequiresAConfirmationAndCurrentOccupant() = fixture {
        show(diagnostic, generic)
        assertFalse(vm.confirmWarningRestart())
        vm.requestWarningRestart(pane.id, generic)
        assertNull(vm.warningRestartConfirmation)
        vm.requestWarningRestart(pane.id, diagnostic)
        assertEquals(diagnostic, vm.warningRestartConfirmation?.text)
        replaceOccupant()
        assertNull(vm.warningRestartConfirmation)
        assertFalse(vm.confirmWarningRestart())
        show(diagnostic)
        vm.requestWarningRestart(pane.id, diagnostic)
        assertTrue(vm.confirmWarningRestart())
        assertFalse(vm.confirmWarningRestart())
    }

    @Test
    fun lateWarningReadDoesNotPaintAReplacedPane() = fixture {
        vm.openPaneWarnings(pane.id) { _, allowed, _ ->
            assertTrue(allowed())
            replaceOccupant()
            assertFalse(allowed())
            PaneWarningResult.Ready(listOf(diagnostic))
        }
        assertNull(vm.paneWarningReview)
    }

    /**
     * W1 link loss: the warning read's transport fails (nonzero exit, then a thrown LinkDown on
     * independent rounds). Each failure must leave a readable reason with no partial warnings
     * and zero guarded writes; nothing is fabricated by the fixture, the real read path fails.
     */
    @Test
    fun linkLossDuringWarningReadShowsReasonWithNoPartialWarningsOrWrites() = fixture {
        // Seed a valid viewport first: cardPaneGuarded's pane get must succeed, so the failure
        // lands on the styled read itself (where the injection is consumed), not earlier.
        setLiveViewport("Idle")
        // Round 1: nonzero exit from the styled viewport read.
        failNextRead = true
        vm.openPaneWarnings(pane.id)
        shadowOf(Looper.getMainLooper()).idle()
        val first = checkNotNull(vm.paneWarningReview)
        assertEquals("exact reason from readPaneWarnings' catch",
            "The pane could not be verified. Open Terminal to check it.", first.issue)
        assertTrue("no partial warnings: ${first.warnings}", first.warnings.isEmpty())
        assertFalse("injected failure must have been consumed by the styled read", failNextRead)
        assertTrue("zero guarded writes (run or send-keys): $writes", writes.isEmpty())
        vm.closePaneWarnings()
        assertNull(vm.paneWarningReview)

        // Round 2: the read throws LinkDown instead of returning an exit code.
        failNextRead = true
        throwOnRead = true
        vm.openPaneWarnings(pane.id)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        val second = checkNotNull(vm.paneWarningReview)
        assertEquals("The pane could not be verified. Open Terminal to check it.", second.issue)
        assertTrue(second.warnings.isEmpty())
        assertFalse("injected failure must have been consumed by the styled read", failNextRead)
        assertTrue("zero guarded writes (run or send-keys): $writes", writes.isEmpty())
    }

    @Test
    fun unsuccessfulPanelReadShowsItsReason() = fixture {
        vm.openPaneWarnings(pane.id) { _, _, _ ->
            PaneWarningResult.Unavailable("The warning footer changed. Open in terminal to read.")
        }
        assertEquals("The warning footer changed. Open in terminal to read.", vm.paneWarningReview?.issue)
        assertTrue(vm.paneWarningReview!!.warnings.isEmpty())
    }

    @Test
    fun closingAfterF2KeepsTheNativeWarningAndClosesThePanel() = fixture {
        val initial = "›\n  GPT default · /project\n  ← for agents · ? for shortcuts    ⚠ 1 warning · f2 to view"
        val modal = "  Warnings · 1 of 1 · Warning\n\n  $diagnostic\n\n  k keep & next · esc dismiss & close"
        var viewport = initial
        val keys = mutableListOf<String>()
        vm.openPaneWarnings(pane.id) { target, allowed, canOpen ->
            com.billmongan.herdrdroid.herdr.readCodexWarningPages(target.pane, allowed,
                { com.billmongan.herdrdroid.herdr.WarningPaneFrame(pane, "occupant", viewport) },
                { _, key ->
                    keys += key
                    if (key == "f2") {
                        viewport = modal
                        vm.closePaneWarnings()
                    } else viewport = initial
                    true
                }, {}, canOpen = canOpen)
        }
        assertEquals(listOf("f2", "k"), keys)
        assertNull(vm.paneWarningReview)
    }

    @Test
    fun closingDuringInitialReadDoesNotOpenNativePanel() = fixture {
        val initial = "›\n  GPT default · /project\n  ← for agents · ? for shortcuts    ⚠ 1 warning · f2 to view"
        val keys = mutableListOf<String>()
        val frameReady = kotlinx.coroutines.CompletableDeferred<Unit>()
        vm.openPaneWarnings(pane.id) { target, allowed, canOpen ->
            com.billmongan.herdrdroid.herdr.readCodexWarningPages(target.pane, allowed,
                {
                    frameReady.await()
                    com.billmongan.herdrdroid.herdr.WarningPaneFrame(pane, "occupant", initial)
                }, { _, key -> keys += key; true }, {}, canOpen = canOpen)
        }
        assertNotNull(vm.paneWarningReview)
        vm.closePaneWarnings()
        frameReady.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(keys.isEmpty())
        assertNull(vm.paneWarningReview)
    }

    /**
     * 2.2.13 (the user: a codex warning tap said "The pane is busy. Try again when it is idle."): a tap on a busy pane shows
     * the footer's warning at once and waits; it reads the full text once the pane is idle. Never the busy refusal.
     */
    @Test
    fun aWarningTapOnABusyPaneShowsTheWarningAndReadsItWhenIdle() = fixture {
        seedCount(1)
        var busy = true
        var reads = 0
        vm.openPaneWarnings(pane.id) { _, _, _ ->
            reads++
            if (busy) PaneWarningResult.Busy else PaneWarningResult.Ready(listOf(diagnostic))
        }
        val waiting = checkNotNull(vm.paneWarningReview)
        assertTrue(waiting.waitingForIdle)
        assertEquals("Codex reported 1 warning.", waiting.summary)
        assertNull(waiting.issue)
        assertFalse(waiting.issue.orEmpty().contains("busy"))
        busy = false
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(listOf(diagnostic), vm.paneWarningReview!!.warnings.map { it.text })
        assertEquals(2, reads)
    }

    /** A warning's action on a busy pane is queued (shown, with Cancel), never refused, and Cancel drops it. */
    @Test
    fun aWarningActionOnABusyPaneIsQueuedAndCanBeCancelled() = fixture {
        useClaude()
        val warning = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(warning))
        vm.openPaneWarnings(pane.id)
        busy()
        var submitted = 0
        vm.runPaneWarningAction(pane.id, warning) { _, _ -> submitted++; true }
        val queued = checkNotNull(vm.paneWarningReview)
        assertEquals(warning, queued.queuedAction)
        assertNull(queued.issue)
        assertEquals(0, submitted)
        vm.cancelQueuedWarningAction()
        assertNull(vm.paneWarningReview!!.queuedAction)
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(0, submitted)
    }

    @Test
    fun dismissWhileQueuedDoesNotDropTheDispatch() = fixture {
        useClaude()
        val warning = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(warning))
        vm.openPaneWarnings(pane.id)
        busy()
        var submitted = 0
        vm.runPaneWarningAction(pane.id, warning) { _, _ -> submitted++; true }
        vm.dismissPaneWarning(pane.id, warning)
        assertEquals(warning, vm.paneWarningReview?.queuedAction)
        assertEquals(warning, vm.paneWarningReview?.warnings?.single()?.text)
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(1, submitted)
        assertNull(vm.paneWarningReview)
    }

    /** A queued action goes once the pane is idle. */
    @Test
    fun aQueuedWarningActionGoesWhenThePaneIsIdle() = fixture {
        useClaude()
        val warning = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(warning))
        vm.openPaneWarnings(pane.id)
        busy()
        var submitted = 0
        vm.runPaneWarningAction(pane.id, warning) { _, _ -> submitted++; false }
        assertEquals(warning, vm.paneWarningReview!!.queuedAction)
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(1, submitted)
    }

    @Test
    fun aStaleCancelDuringDispatchDoesNotHideUncertainDelivery() = fixture {
        useClaude()
        val warning = "⚠ Your login expires in 2 days · run /login to renew"
        seedCount(1, listOf(warning))
        vm.openPaneWarnings(pane.id)
        busy()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        vm.runPaneWarningAction(pane.id, warning) { _, _ ->
            finish.await()
            throw com.billmongan.herdrdroid.herdr.DeliveryUncertain("fixture")
        }
        assertEquals(warning, vm.paneWarningReview?.queuedAction)
        idle()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofSeconds(2))
        assertNull(vm.paneWarningReview?.queuedAction)
        assertTrue(vm.paneWarningReview?.dispatchingAction == true)
        vm.cancelQueuedWarningAction()
        finish.complete(Unit)
        looper.idle()
        assertTrue(vm.paneWarningReview?.issue.orEmpty().contains("may have gone through"))
        assertFalse(vm.paneWarningReview?.dispatchingAction == true)
    }

    /**
     * 2.2.20 (the user: a busy pane waited forever): a pane that never goes idle stops the wait after a short bound,
     * says so and leaves the card ready for another tap, instead of polling for the life of the app.
     */
    @Test
    fun aStuckPaneStopsWaitingAndCanBeTriedAgain() = fixture {
        seedCount(1)
        vm.warningIdleTimeoutMs = 2_000L
        busy()
        var reads = 0
        vm.openPaneWarnings(pane.id) { _, _, _ -> reads++; PaneWarningResult.Busy }
        assertTrue(checkNotNull(vm.paneWarningReview).waitingForIdle)
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofSeconds(2))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        looper.idleFor(java.time.Duration.ofSeconds(1))
        val stuck = checkNotNull(vm.paneWarningReview)
        assertFalse(stuck.loading)
        assertTrue(stuck.issue.orEmpty().contains("still working"))
        assertFalse("the wait job ended", checkNotNull(warningReadJob()).isActive)
        assertTrue("the busy pane was read at least once", reads >= 1)
        // A new tap retries rather than being swallowed by the old job.
        val beforeRetry = reads
        vm.openPaneWarnings(pane.id) { _, _, _ -> reads++; PaneWarningResult.Ready(listOf(diagnostic)) }
        looper.idleFor(java.time.Duration.ofSeconds(1))
        assertEquals(listOf(diagnostic), vm.paneWarningReview!!.warnings.map { it.text })
        assertEquals(beforeRetry + 1, reads)
    }

    /** 2.2.20: a second open shows the details already read for the same occupant at once, even while busy. */
    @Test
    fun reopeningShowsKnownSameOccupantDetailsAtOnce() = fixture {
        show(diagnostic)
        busy()
        var busyNow = true
        var reads = 0
        vm.openPaneWarnings(pane.id) { _, _, _ -> reads++; if (busyNow) PaneWarningResult.Busy else PaneWarningResult.Ready(listOf(diagnostic)) }
        val review = checkNotNull(vm.paneWarningReview)
        assertTrue(review.loading)
        assertEquals(listOf(diagnostic), review.warnings.map { it.text })
        assertEquals(1, reads)
        busyNow = false
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(listOf(diagnostic), vm.paneWarningReview!!.warnings.map { it.text })
        assertEquals(2, reads)
    }

    /** 2.2.20: a cached detail belongs to its occupant; a different session in the pane never sees it. */
    @Test
    fun knownDetailsDoNotCrossToADifferentOccupant() = fixture {
        show(diagnostic)
        replaceOccupant()
        vm.openPaneWarnings(pane.id) { _, _, _ -> PaneWarningResult.Busy }
        assertTrue(checkNotNull(vm.paneWarningReview).warnings.isEmpty())
    }

    /** 2.2.20 (the user: hide warnings): Hide works during a busy wait, hides the badge at once and cancels the wait. */
    @Test
    fun hideDuringAWaitHidesTheBadgeAndCancelsTheWait() = fixture {
        seedCount(1)
        busy()
        var reads = 0
        vm.openPaneWarnings(pane.id) { _, _, _ -> reads++; PaneWarningResult.Busy }
        assertTrue(checkNotNull(vm.paneWarningReview).waitingForIdle)
        vm.hidePaneWarnings(pane.id)
        assertNull(vm.paneWarningReview)
        assertNull(vm.warningFor(pane))
        assertTrue(vm.warningsHidden(pane))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertNull(vm.paneWarningReview)
        assertNull(vm.warningFor(pane))
        assertEquals(1, reads)
    }

    /** 2.2.20: Show warnings brings a hidden warning back and reads it again. */
    @Test
    fun showAfterHideBringsTheWarningBack() = fixture {
        seedCount(1)
        busy()
        var busyNow = true
        vm.openPaneWarnings(pane.id) { _, _, _ -> if (busyNow) PaneWarningResult.Busy else PaneWarningResult.Ready(listOf(diagnostic)) }
        vm.hidePaneWarnings(pane.id)
        assertTrue(vm.warningsHidden(pane))
        busyNow = false
        idle()
        vm.showPaneWarnings(pane.id) { _, _, _ -> if (busyNow) PaneWarningResult.Busy else PaneWarningResult.Ready(listOf(diagnostic)) }
        assertFalse(vm.warningsHidden(pane))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertEquals(listOf(diagnostic), vm.paneWarningReview!!.warnings.map { it.text })
    }

    /** 2.2.20: a read in flight when Hide is tapped finishes its guarded cleanup and never repaints the card. */
    @Test
    fun hideDuringAReadLetsItFinishWithoutRepaintingOrSendingMore() = fixture {
        seedCount(1)
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var reads = 0
        vm.openPaneWarnings(pane.id) { _, _, _ ->
            reads++
            finish.await()
            PaneWarningResult.Ready(listOf(diagnostic))
        }
        assertNotNull(vm.paneWarningReview)
        vm.hidePaneWarnings(pane.id)
        assertNull(vm.paneWarningReview)
        assertTrue(vm.warningsHidden(pane))
        finish.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(vm.paneWarningReview)
        assertTrue(vm.warningsHidden(pane))
        assertEquals(1, reads)
    }

    /** 2.2.20: a busy wait that gives up keeps the details already read for this occupant and offers Try again. */
    @Test
    fun aTimeoutKeepsTheKnownDetailsAndOffersRetry() = fixture {
        show(diagnostic)
        busy()
        vm.warningIdleTimeoutMs = 1_000L
        vm.openPaneWarnings(pane.id) { _, _, _ -> PaneWarningResult.Busy }
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofSeconds(1))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        looper.idleFor(java.time.Duration.ofSeconds(1))
        val stuck = checkNotNull(vm.paneWarningReview)
        assertTrue(stuck.retry)
        assertEquals(listOf(diagnostic), stuck.warnings.map { it.text })
        assertTrue(stuck.issue.orEmpty().contains("still working"))
    }

    /** 2.2.20: a stuck busy read ends, so a later Show starts a fresh read instead of being swallowed. */
    @Test
    fun aStuckReadDoesNotBlockFutureShow() = fixture {
        seedCount(1)
        busy()
        vm.warningIdleTimeoutMs = 1_000L
        vm.openPaneWarnings(pane.id) { _, _, _ -> PaneWarningResult.Busy }
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofSeconds(1))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        looper.idleFor(java.time.Duration.ofSeconds(1))
        assertTrue(checkNotNull(vm.paneWarningReview).retry)
        val oldJob = warningReadJob()
        vm.hidePaneWarnings(pane.id)
        vm.showPaneWarnings(pane.id)
        assertNotSame("Show started a fresh read", oldJob, warningReadJob())
    }

    /** 2.2.20: Hide only hides its own pane; it never reaches a pane the app cannot target. */
    @Test
    fun hideHidesOnlyItsOwnPane() = fixture {
        seedCount(1)
        vm.hidePaneWarnings("other")
        assertFalse(vm.warningsHidden(pane))
        assertEquals(1, vm.warningFor(pane))
    }

    /** 2.2.22 (the user: a busy pane's warnings must come from the busy pane, not a temporary one): a busy
     * codex pane is read in place, with no temporary pane, and its warning is dismissed per occupant. */
    @Test fun busyCodexReadsTheMainPaneInPlaceAndDismissHidesThisOccupant() = fixture {
        busy()
        seedCount(1)
        var reads = 0
        vm.openPaneWarnings(pane.id) { target, _, _ -> assertEquals(pane.id, target.pane.id); reads++; PaneWarningResult.Ready(listOf(diagnostic)) }
        assertEquals(1, reads)
        val review = checkNotNull(vm.paneWarningReview)
        assertEquals(pane.id, review.paneId)
        assertEquals(listOf(diagnostic), review.warnings.map { it.text })
        vm.dismissPaneWarning(pane.id, diagnostic)
        assertNull(vm.paneWarningReview)
        assertTrue(vm.warningsHidden(pane))
        replaceOccupant()
        assertFalse(vm.warningsHidden(pane))
    }

    /** 2.2.22: a busy read is retried inline in the same card; no toast, no temporary pane. */
    @Test fun busyDuringReadRetriesTheMainPaneInline() = fixture {
        seedCount(1)
        var reads = 0
        vm.openPaneWarnings(pane.id) { _, _, _ -> reads++; PaneWarningResult.Busy }
        assertTrue(checkNotNull(vm.paneWarningReview).waitingForIdle)
        assertTrue(reads >= 1)
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "source", name = "Board source", host = "example.invalid", port = 1,
            user = "reader", herdrPath = "herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override val connection = Any()
        private val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        var pane = Pane(
            "p1", "tab", "w1", "codex", Status.IDLE, "", ".", scrollOffset = 0, terminalId = "terminal-1",
        )
            private set

        init {
            field("herdr").set(vm, client)
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(pane))
            vm.screen = Screen.Agent(pane.id)
        }

        fun show(vararg texts: String) {
            vm.openPaneWarnings(pane.id) { _, allowed, _ ->
                assertTrue(allowed())
                PaneWarningResult.Ready(texts.toList())
            }
        }

        fun replaceOccupant() {
            pane = pane.copy(terminalId = "terminal-2")
            state("panes", listOf(pane))
        }

        fun busy() {
            pane = pane.copy(status = Status.WORKING)
            state("panes", listOf(pane))
        }

        fun idle() {
            pane = pane.copy(status = Status.IDLE)
            state("panes", listOf(pane))
        }

        fun useClaude() {
            pane = pane.copy(agent = "claude")
            state("panes", listOf(pane))
        }

        fun seedCount(count: Int, texts: List<String>? = null) {
            val reading = nested("WarningReading", pane, count, android.os.SystemClock.elapsedRealtime(), texts)
            state("warningBatch", nested("WarningBatch", server.id, client, connection, mapOf(pane.id to reading)))
        }

        private var viewport: String? = null
        val writes = mutableListOf<String>()
        /** When set, the next pane read fails as a lost link would: nonzero exit, or a thrown failure. */
        @Volatile var failNextRead: Boolean = false
        @Volatile var throwOnRead: Boolean = false

        fun setLiveViewport(text: String) { viewport = text }

        fun refreshViewport(text: String) {
            viewport = text
            field("lastWarningRefreshAt").set(vm, null)
            AppViewModel::class.java.getDeclaredMethod("refreshWarnings", String::class.java, Herdr::class.java, Collection::class.java)
                .apply { isAccessible = true }.invoke(vm, server.id, client, listOf(pane))
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun warningJob(job: Job) = field("warningPanelRead").set(vm, job)

        fun warningReadJob(): Job? = field("warningPanelRead").get(vm) as Job?

        override suspend fun bulk(command: String): ExecResult = error("Unexpected command")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            // Record every guarded write kind so a stray send-keys cannot hide behind the catch.
            if ("'pane' 'run'" in command || "'pane' 'send-keys'" in command) {
                writes += command
                return ExecResult(0, "", "")
            }
            // Consume the injection on the styled read itself, after pane get has succeeded.
            if (failNextRead && "'pane' 'read'" in command) {
                failNextRead = false
                if (throwOnRead) throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("fixture link loss"))
                return ExecResult(1, "", "")
            }
            val text = checkNotNull(viewport) { "Unexpected command" }
            val data = when {
                "'pane' 'get'" in command -> """{"result":{"pane":{"pane_id":"${pane.id}","workspace_id":"w1",
                    "tab_id":"tab","agent":"${pane.agent}","agent_status":"idle","cwd":".","terminal_id":"${pane.terminalId}",
                    "scroll":{"offset_from_bottom":0}}}}"""
                "'pane' 'read'" in command -> text
                else -> error("Unexpected command: $command")
            }
            return ExecResult(0, data, "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }

        private fun nested(name: String, vararg args: Any?): Any = AppViewModel::class.java.declaredClasses
            .single { it.simpleName == name }.declaredConstructors.single().apply { isAccessible = true }.newInstance(*args)
    }
}
