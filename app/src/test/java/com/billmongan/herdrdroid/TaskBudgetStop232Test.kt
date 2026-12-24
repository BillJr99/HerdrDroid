package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BudgetState
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2: the one Stop a per task limit sends, against a fake server. */
@RunWith(AndroidJUnit4::class)
class TaskBudgetStop232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun fixture(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", "working on it")
        try {
            f.status(Status.WORKING)
            f.reads(31.0)
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun SuccessiveCardAnswerTest.Fixture.reads(percent: Double, at: Long = System.currentTimeMillis()) {
        val field = AppViewModel::class.java.getDeclaredField("quotas\$delegate").apply { isAccessible = true }
        (field.get(vm) as MutableState<Any?>).value =
            mapOf("claude" to QuotaReading(at, listOf(QuotaItem("Current week (all models)", percent, null))))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun SuccessiveCardAnswerTest.Fixture.armed() = assertTrue(vm.setTaskBudget("p1", "week", 10))

    /** A look at the limits, and time for whatever it started. */
    private fun SuccessiveCardAnswerTest.Fixture.look() {
        vm.checkTaskBudgets()
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(2) }
    }

    @Test fun atTheLimitStopIsSentOnceAndTheChatAsks() = fixture {
        armed()
        reads(40.0); look()
        assertTrue(sent.isEmpty())
        reads(43.0); look()
        assertEquals(listOf("esc"), sent)
        assertEquals(BudgetState.STOPPED, vm.taskBudget("p1")?.state)
        assertEquals(43.0, vm.taskBudget("p1")!!.last, 0.001)
        reads(80.0); look(); look()
        assertEquals("never again", listOf("esc"), sent)
    }

    @Test fun twoLooksAtOnceSendOneStop() = fixture {
        armed()
        reads(50.0)
        vm.checkTaskBudgets()
        look()
        assertEquals(listOf("esc"), sent)
    }

    @Test fun anAgentThatIsNotWorkingGetsNothing() = fixture {
        armed()
        reads(50.0)
        for (status in listOf(Status.IDLE, Status.NEEDS_YOU)) {
            status(status); look()
            assertTrue(sent.isEmpty())
        }
        assertEquals(BudgetState.ARMED, vm.taskBudget("p1")?.state)
    }

    @Test fun anotherAgentInThePaneGetsNothingAndTheLimitGoes() = fixture {
        armed()
        reads(50.0)
        liveAgent = "codex"
        status(Status.WORKING)
        look()
        assertTrue(sent.isEmpty())
        assertNull(vm.taskBudget("p1"))
    }

    /** The list still shows the old agent: the read just before the keys is what refuses. */
    @Test fun anAgentReplacedSinceTheListWasReadGetsNothing() = fixture {
        armed()
        reads(50.0)
        liveAgent = "codex"
        look()
        assertTrue(sent.isEmpty())
    }

    @Test fun anOldReadingNeverStops() = fixture {
        armed()
        // As after hours away: what was last counted is older still, so only the reading's age holds it back.
        val prefs = vm.prefs
        TaskBudgets.put(prefs, TaskBudgets.key("fixture", "p1"), vm.taskBudget("p1")!!.copy(lastAt = 0))
        reads(50.0, at = System.currentTimeMillis() - 3 * 3_600_000L); look()
        reads(50.0, at = System.currentTimeMillis() - 3 * 86_400_000L); look()
        assertTrue(sent.isEmpty())
        assertNotNull(vm.taskBudget("p1"))
    }

    @Test fun aLockedAppSendsNothing() = fixture {
        armed()
        reads(50.0)
        locked(true); look()
        assertTrue(sent.isEmpty())
    }

    @Test fun aLinkThatDropsAfterTheKeysSaysItMayHaveAndSendsNoMore() = fixture {
        armed()
        dropLinkOnKeys = "esc"
        reads(50.0); look()
        assertEquals(BudgetState.UNSURE, vm.taskBudget("p1")?.state)
        val count = sent.size
        reconnected(); reads(60.0); look()
        assertEquals(count, sent.size)
    }
}
