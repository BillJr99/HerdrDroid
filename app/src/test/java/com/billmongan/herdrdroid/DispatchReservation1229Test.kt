package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ssh.ExecResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * dispatch-recovery-1229: a stable job or task ID is reserved for the whole launch.
 *
 * A rapid second tap, a caller whose transient form state was lost, or an ambiguous reply can never
 * start the same task twice. A definite end releases the ID; an UNKNOWN step keeps it until the user
 * leaves the run. No host, no network.
 */
@RunWith(AndroidJUnit4::class)
class DispatchReservation1229Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: NewTaskRig.() -> Unit) {
        val r = NewTaskRig()
        try {
            r.test()
        } finally {
            r.vm.clearForTest()
        }
    }

    private fun NewTaskRig.reviewSingle(): NewTaskPlan {
        fill()
        review()
        return checkNotNull(vm.newTask.plan)
    }

    private fun NewTaskRig.reviewSplit(): List<NewTaskPlan> {
        fill()
        splitServer = true
        val names = listOf("claude", "codex", "pi")
        val draft = SplitDraft()
        vm.newTask.agents = names
        vm.newTask.split = draft
        draft.independent = true
        draft.parts.forEachIndexed { i, row ->
            row.title = "Task $i"
            row.agent = names[i]
            row.paths = "src/$i"
            row.deliverable = "Example $i"
            row.acceptance = "Check $i"
        }
        vm.reviewSplit()
        idle()
        return requireNotNull(draft.review)
    }

    private val singleTask = "task:fixture:fix-the-login"

    @Test fun differentStableIdsReserveIndependently() = rig {
        assertFalse(vm.newTask.reserveLaunch(""))
        assertTrue(vm.newTask.reserveLaunch("job:a"))
        assertTrue(vm.newTask.reserveLaunch("job:b"))
        assertFalse(vm.newTask.reserveLaunch("job:a"))
        vm.newTask.releaseLaunch("job:a")
        assertTrue(vm.newTask.reserveLaunch("job:a"))
        assertTrue(vm.newTask.launchReserved("job:b"))
    }

    @Test fun rapidSingleTaskStartsStillReserveOneTask() = rig {
        reviewSingle()
        vm.startNewTask()
        vm.startNewTask()
        idle()
        assertEquals(listOf("copy", "folder", "tab", "agent", "card"), writes)
        assertFalse(vm.newTask.launchReserved(singleTask))
    }

    @Test fun anAmbiguousCopyKeepsTheTaskReservedSoTheSameTaskIsNotLaunchedAgain() = rig {
        reviewSingle()
        fail["copy"] = { throw IOException("gone") }
        start()
        assertEquals(StepState.UNKNOWN, vm.newTask.steps.first().state)
        assertTrue(vm.newTask.launchReserved(singleTask))

        // The transient steps are gone, but the stable ID is still held: this starts nothing.
        vm.newTask.steps = emptyList()
        val original = connection
        connection = Any()
        vm.startNewTask()
        idle()
        assertEquals(listOf("copy"), writes)
        assertTrue(vm.newTask.problem.orEmpty().contains("may already have started"))
        assertTrue(vm.newTask.launchReserved(singleTask))
        connection = original

        // Back is the explicit leave; afterwards the same reviewed task may start again.
        vm.backNewTask()
        assertFalse(vm.newTask.launchReserved(singleTask))
        fail.remove("copy")
        review()
        vm.startNewTask()
        idle()
        assertEquals(listOf("copy", "copy", "folder", "tab", "agent", "card"), writes)
    }

    @Test fun connectionChangeBeforeAnyWriteReleasesTheReservation() = rig {
        reviewSingle()
        connection = Any()
        start()
        assertTrue(writes.isEmpty())
        assertFalse(vm.newTask.launchReserved(singleTask))
        assertTrue(vm.newTask.plan == null)
    }

    @Test fun aDefiniteFailureReleasesTheTaskReservation() = rig {
        reviewSingle()
        fail["copy"] = { ExecResult(3, "", "already there") }
        start()
        assertEquals(StepState.FAILED, vm.newTask.steps.first().state)
        assertFalse(vm.newTask.launchReserved(singleTask))
    }

    @Test fun anAmbiguousSplitStepKeepsTheJobReservedAndBlocksAnotherLaunch() = rig {
        val plans = reviewSplit()
        val draft = requireNotNull(vm.newTask.split)
        val launchId = "job:" + draft.token
        fail["agent"] = { throw IOException("gone") }

        kotlinx.coroutines.runBlocking { vm.launchParts(draft, plans) }
        idle()
        assertEquals(StepState.DONE, vm.newTask.steps[0].state)
        assertEquals(StepState.UNKNOWN, vm.newTask.steps[1].state)
        assertTrue(vm.newTask.launchReserved(launchId))
        assertEquals(listOf("copy", "folder", "tab", "agent"), writes)

        // A second launch of the same job token is refused before any write.
        kotlinx.coroutines.runBlocking { vm.launchParts(draft, plans) }
        idle()
        assertEquals(listOf("copy", "folder", "tab", "agent"), writes)

        // Leaving the run releases the job; a different job reserves independently.
        vm.backNewTask()
        assertFalse(vm.newTask.launchReserved(launchId))
        kotlinx.coroutines.runBlocking { vm.launchParts(draft, plans) }
        assertFalse(vm.newTask.launchReserved(launchId))
        assertEquals(listOf("copy", "folder", "tab", "agent"), writes)
        assertTrue(vm.newTask.reserveLaunch("job:another"))
    }

    @Test fun aDefiniteSplitFailureReleasesTheJobReservation() = rig {
        val plans = reviewSplit()
        val draft = requireNotNull(vm.newTask.split)
        val launchId = "job:" + draft.token
        fail["copy"] = { ExecResult(3, "", "already there") }

        kotlinx.coroutines.runBlocking { vm.launchParts(draft, plans) }
        idle()
        assertEquals(StepState.FAILED, vm.newTask.steps.first().state)
        assertFalse(vm.newTask.launchReserved(launchId))
    }
}
