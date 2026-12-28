package com.billmongan.herdrdroid

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.junit.runners.MethodSorters
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.coroutines.ContinuationInterceptor

/**
 * The 2.1.4 test-order hazard as a fixed sequence in one Robolectric sandbox (see IdleMainLooperRule):
 * a Compose render, then a test that changes Compose state and ends without idling the main looper,
 * then another Compose render. The methods run in name order. Without IdleMainLooperRule's drain,
 * c_ finds Compose's main-thread dispatcher stuck and its composition never runs; without the frame
 * time reset, c_'s first idle moves the clock forward by about 10 seconds.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ComposeMainLooperRegressionTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /**
     * Renders a composable in a fresh activity, then changes the state it reads; true when the
     * recomposition ran. The first composition happens inside setContent, so only the recomposition
     * shows whether Compose's main-thread dispatcher still runs.
     */
    private fun render(): Boolean {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val shown = mutableStateOf(0)
        var seen = -1
        activity.get().setContent { val v = shown.value; SideEffect { seen = v }; Text("regression $v") }
        shadowOf(Looper.getMainLooper()).idle()
        shown.value = 1
        shadowOf(Looper.getMainLooper()).idle()
        activity.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return seen == 1
    }

    @Test fun a_aComposeRenderStartsComposesMainThreadDispatcher() {
        assertTrue(render())
        // Draw one more frame 10 seconds into this test's clock, so the dispatcher's Choreographer
        // remembers a late frame time.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        mutableStateOf(0).value = 1
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun b_aStateChangeEndsWithItsCallbackQueued() {
        mutableStateOf(0).value = 1
        // Compose's callback is waiting on the main looper; the test ends here without idling it.
        assertFalse(shadowOf(Looper.getMainLooper()).isIdle)
    }

    @Test fun c_aLaterComposeRenderRunsAndTheClockStaysPut() {
        val start = SystemClock.uptimeMillis()
        mutableStateOf(0).value = 1
        shadowOf(Looper.getMainLooper()).idle()
        val moved = SystemClock.uptimeMillis() - start
        assertTrue("one idle moved the clock $moved ms", moved < 1_000)
        assertTrue("the composition did not run: Compose's main-thread dispatcher is stuck", render())
    }

    /**
     * The repair must run even when the main looper still holds a queued task: the old early return
     * on `nextScheduledTaskTime != Duration.ZERO` left a dispatcher whose own trampoline flag was
     * stuck waiting forever. Queues a task, sets the dispatcher's own flags, and checks the repair
     * clears them.
     */
    @Test fun d_repairClearsAStuckDispatcherEvenWithAQueuedTask() {
        // Force AndroidUiDispatcher.Main into existence.
        AndroidUiDispatcher.Main
        shadowOf(Looper.getMainLooper()).idle()
        Handler(Looper.getMainLooper()).post {}
        assertFalse("no task was queued on the main looper", shadowOf(Looper.getMainLooper()).isIdle)

        val dispatcher = checkNotNull(AndroidUiDispatcher.Main[ContinuationInterceptor])
        val type = dispatcher.javaClass
        val lock = type.getDeclaredField("lock").apply { isAccessible = true }.get(dispatcher)!!
        val tramp = type.getDeclaredField("scheduledTrampolineDispatch").apply { isAccessible = true }
        val frame = type.getDeclaredField("scheduledFrameDispatch").apply { isAccessible = true }
        val choreographer = type.getDeclaredField("choreographer").apply { isAccessible = true }.get(dispatcher) as Choreographer
        val mFrameScheduled = Choreographer::class.java.getDeclaredField("mFrameScheduled").apply { isAccessible = true }
        synchronized(lock) {
            tramp.setBoolean(dispatcher, true)
            frame.setBoolean(dispatcher, true)
            mFrameScheduled.setBoolean(choreographer, true)
        }

        IdleMainLooperRule.repairComposeDispatcher()

        val stuck = synchronized(lock) { tramp.getBoolean(dispatcher) || frame.getBoolean(dispatcher) }
        assertFalse("repairComposeDispatcher left the dispatcher stuck", stuck)
    }

    /**
     * The other half of the queued-task rule: a real queued task with only the frame wait stuck is
     * another test's work in flight, so the repair must leave it alone. Dropping the old early return
     * entirely made the repair run a callback into a Choreographer that already had a pending vsync.
     */
    @Test fun e_repairLeavesAFrameWaitWhenARealTaskIsQueued() {
        AndroidUiDispatcher.Main
        shadowOf(Looper.getMainLooper()).idle()
        Handler(Looper.getMainLooper()).post {}
        assertFalse("no task was queued on the main looper", shadowOf(Looper.getMainLooper()).isIdle)

        val dispatcher = checkNotNull(AndroidUiDispatcher.Main[ContinuationInterceptor])
        val type = dispatcher.javaClass
        val lock = type.getDeclaredField("lock").apply { isAccessible = true }.get(dispatcher)!!
        val tramp = type.getDeclaredField("scheduledTrampolineDispatch").apply { isAccessible = true }
        val frame = type.getDeclaredField("scheduledFrameDispatch").apply { isAccessible = true }
        val choreographer = type.getDeclaredField("choreographer").apply { isAccessible = true }.get(dispatcher) as Choreographer
        val mFrameScheduled = Choreographer::class.java.getDeclaredField("mFrameScheduled").apply { isAccessible = true }
        synchronized(lock) {
            tramp.setBoolean(dispatcher, false)
            frame.setBoolean(dispatcher, true)
            mFrameScheduled.setBoolean(choreographer, true)
        }

        IdleMainLooperRule.repairComposeDispatcher()

        val stillWaiting = synchronized(lock) { frame.getBoolean(dispatcher) }
        assertTrue("repairComposeDispatcher ran a callback into a busy Choreographer", stillWaiting)
    }

    /** A plain seal left behind made the next class's view models reload an earlier fixture's queued rows. */
    @Test fun f_theRulePutsTheDraftSealBack() {
        val seal = DraftSeal.seal
        val open = DraftSeal.open
        IdleMainLooperRule().apply(object : Statement() {
            override fun evaluate() {
                DraftSeal.seal = { it }
                DraftSeal.open = { it }
            }
        }, Description.EMPTY).evaluate()
        assertSame(seal, DraftSeal.seal)
        assertSame(open, DraftSeal.open)
    }
}
