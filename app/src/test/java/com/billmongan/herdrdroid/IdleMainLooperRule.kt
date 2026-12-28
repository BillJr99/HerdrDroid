package com.billmongan.herdrdroid

import android.os.Looper
import android.view.Choreographer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.store.Vaults
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.coroutines.ContinuationInterceptor

/**
 * Keeps a Robolectric test that changes Compose state (an AppViewModel's mutableStateOf fields, or
 * a rendered screen) from harming the tests after it, or being harmed by the ones before. Every
 * Robolectric test class declares it, outside any Compose rule:
 * `@get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()` (in src/sharedTest,
 * `idleMainLooperRule()`, which does nothing on an emulator). ComposeRuleGuardTest enforces this.
 *
 * Once any Compose test has run in the JVM, Compose's GlobalSnapshotManager watches every state
 * write and, on the first one, posts a callback to the main looper through AndroidUiDispatcher.Main.
 * That dispatcher is a process-wide singleton, made in the first Compose test, and two things about
 * it outlive the test that made it:
 *
 * 1. It posts once and then waits for its callback to run (scheduledTrampolineDispatch stays true
 *    until it does). Robolectric empties the main looper's queue between tests, so a test that ends
 *    with the callback still queued leaves the dispatcher waiting forever: nothing on it runs again,
 *    and every later Compose test fails after 60 seconds with AppNotIdleException ("Compose did not
 *    get idle"). HandsFreeAppLockTest did this in 2.1.4. [after] drains the looper to prevent it,
 *    and [before] runs a lost callback (repairComposeDispatcher) in case an earlier class without
 *    the rule, or a write that raced the drain, left the dispatcher waiting (2.2.0 CI).
 *
 * 2. It keeps the first test's Choreographer, and that Choreographer keeps the time of the last
 *    frame it drew. Robolectric starts every test's clock again at 100 ms, so in a later test the
 *    frame time looks as if it went backwards, and the Choreographer asks for one more frame every
 *    millisecond until the clock catches up. Robolectric moves its clock forward for each of those
 *    frames, so one idle() after a state write can jump the clock by as long as an earlier test ran
 *    (29 s after HeldAcrossServersTest), firing delayed work such as the 5-second notice timer.
 *    [before] and [after] set that frame time back to zero.
 *
 * The rule also puts [DraftSeal] back: it is process-wide, and Robolectric classes share it. A class
 * that swaps in a plain seal (so that drafts and the send queue really persist) must not leave it for
 * the classes after it, whose view models would then load an earlier fixture's queued rows.
 *
 * It also makes [KeyWorker] do its work where it is asked, so that what a test keeps is there on the next line. A test of the
 * worker itself turns that off.
 *
 * The rule's after() runs after the class's @After methods, so cancel view models there first.
 * ComposeMainLooperRegressionTest covers both; AaaComposeOrderProbeTest is a smoke sentinel.
 */
class IdleMainLooperRule : ExternalResource() {
    // Before the test's own fields: a view model made there works with it already.
    init { KeyWorker.inline = true }
    private var seal = DraftSeal.seal
    private var open = DraftSeal.open

    override fun before() {
        seal = DraftSeal.seal
        open = DraftSeal.open
        KeyWorker.resetForTest()
        Vaults.resetForTest()
        KeyWorker.inline = true
        repairComposeDispatcher()
        resetComposeFrameTime()
        // A test's own fields can write Compose state before any screen exists. In a fresh JVM nothing hands those writes
        // on, and the Compose rule then waits for idle until it gives up, before the test's first line.
        Snapshot.sendApplyNotifications()
    }

    override fun after() {
        DraftSeal.seal = seal
        DraftSeal.open = open
        KeyWorker.resetForTest()
        Vaults.resetForTest()
        KeyWorker.inline = true
        var failure: Throwable? = null
        try {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
        } catch (t: Throwable) {
            failure = t
        }
        try {
            resetComposeFrameTime()
        } catch (t: Throwable) {
            if (failure == null) failure = t else failure.addSuppressed(t)
        }
        failure?.let { throw it }
    }

    companion object {
        /**
         * Sets the frame time of the Choreographer that AndroidUiDispatcher.Main keeps back to zero.
         * Does nothing until a Compose test has made that dispatcher (this never makes it), and
         * fails loudly if the fields it needs have changed in Compose or Robolectric.
         */
        fun resetComposeFrameTime() {
            composeChoreographer()?.let { lastFrameTime.setLong(it, 0L) }
        }

        /**
         * The frame time, in milliseconds of the paused clock, that AndroidUiDispatcher.Main's
         * Choreographer keeps; null until a Compose test has made that dispatcher.
         */
        fun keptComposeFrameTimeMillis(): Long? = composeChoreographer()?.let { lastFrameTime.getLong(it) / 1_000_000 }

        /**
         * Repairs AndroidUiDispatcher.Main if a test before this one left it waiting for a callback
         * that Robolectric dropped (point 1 above), so Compose's main-thread work runs again. Called
         * before a test. The dispatcher's own flags decide: while one of them says a dispatch is
         * scheduled, the wait is real, whether or not the looper still holds that callback:
         *
         * - The dispatcher's own callback: running it does what the lost one would have done. It
         *   runs the waiting tasks and clears both of the dispatcher's flags once nothing is left.
         * - The kept Choreographer's next frame (mFrameScheduled): while it stays set, that
         *   Choreographer never asks for another frame, so a recomposition that waits for one never
         *   comes. It is cleared, and work still waiting for a frame gets a new frame callback.
         *
         * A queued task on the looper is not a reason to skip: a test that writes Compose state and
         * then ends (LostComposeCallbackTest, and ComposeFrameTimeOrderTest right after it) leaves
         * exactly the dispatcher's trampoline queued, so the wait and the queue are the same thing.
         * Skipping here is what made the next activity's composition depend on which classes ran
         * before it.
         */
        fun repairComposeDispatcher() {
            val dispatcher = composeDispatcher() ?: return
            guarded {
                val type = dispatcher.javaClass
                fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
                val lock = field("lock").get(dispatcher)!!
                val tramp = field("scheduledTrampolineDispatch")
                val frame = field("scheduledFrameDispatch")
                val choreographer = field("choreographer").get(dispatcher) as Choreographer
                val (trampolineScheduled, frameScheduled) = synchronized(lock) {
                    tramp.getBoolean(dispatcher) to frame.getBoolean(dispatcher)
                }
                if (!trampolineScheduled && !frameScheduled) return@guarded
                // A queued task on the looper is not a reason to skip when the dispatcher's own
                // trampoline is queued (LostComposeCallbackTest leaves exactly that), but a real queued
                // task with only the frame wait stuck is another test's work in flight: leave it alone.
                if (!trampolineScheduled &&
                    shadowOf(Looper.getMainLooper()).nextScheduledTaskTime != Duration.ZERO
                ) return@guarded
                Choreographer::class.java.getDeclaredField("mFrameScheduled").apply { isAccessible = true }.setBoolean(choreographer, false)
                val callback = field("dispatchCallback").get(dispatcher)
                (callback as Runnable).run()
                val waitsForFrame = synchronized(lock) { frame.getBoolean(dispatcher) }
                if (waitsForFrame) {
                    choreographer.removeFrameCallback(callback as Choreographer.FrameCallback)
                    choreographer.postFrameCallback(callback)
                }
            }
        }

        private val lastFrameTime by lazy {
            guarded { Choreographer::class.java.getDeclaredField("mLastFrameTimeNanos").apply { isAccessible = true } }
        }

        /** AndroidUiDispatcher.Main's dispatcher; null until a Compose test has made it (this never makes it). */
        private fun composeDispatcher(): Any? = guarded {
            val lazy = AndroidUiDispatcher::class.java.getDeclaredField("Main\$delegate").apply { isAccessible = true }.get(null) as Lazy<*>
            if (!lazy.isInitialized()) return@guarded null
            checkNotNull(AndroidUiDispatcher.Main[ContinuationInterceptor]) { "AndroidUiDispatcher.Main has no dispatcher" }
        }

        private fun composeChoreographer(): Choreographer? = composeDispatcher()?.let { dispatcher ->
            guarded { dispatcher.javaClass.getDeclaredField("choreographer").apply { isAccessible = true }.get(dispatcher) as Choreographer }
        }

        private fun <T> guarded(block: () -> T): T {
            try {
                return block()
            } catch (e: ReflectiveOperationException) {
                throw AssertionError("IdleMainLooperRule could not reach Compose's main-thread dispatcher; Compose or Robolectric changed: $e", e)
            } catch (e: ClassCastException) {
                throw AssertionError("IdleMainLooperRule could not reach Compose's main-thread dispatcher; Compose or Robolectric changed: $e", e)
            }
        }
    }
}
