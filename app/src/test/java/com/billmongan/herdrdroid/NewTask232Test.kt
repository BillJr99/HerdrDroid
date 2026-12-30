package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ssh.ConnectionChanged
import com.billmongan.herdrdroid.ssh.ExecResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.2 New task through the view model, against a fake server. */
@RunWith(AndroidJUnit4::class)
class NewTask232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: NewTaskRig.() -> Unit) {
        val r = NewTaskRig()
        try {
            r.test()
        } finally {
            r.vm.clearForTest()
        }
    }

    private fun NewTaskRig.states() = vm.newTask.steps.map { it.state }

    private fun NewTaskRig.awaitSplitFinished() {
        val deadline = System.nanoTime() + 5_000_000_000L
        while ((vm.newTask.checking || vm.newTask.running) && System.nanoTime() < deadline) idle()
        assertTrue("Split still active: ${states()}", !vm.newTask.checking && !vm.newTask.running)
    }

    private fun NewTaskRig.reviewThree(): List<NewTaskPlan> {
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
        awaitSplitFinished()
        return requireNotNull(draft.review) { "Split review failed: ${vm.newTask.problem}" }
    }

    @Test fun splitLaunchBindsThreeMessagesAndCreatesThreeLinkedCards() = rig {
        val plans = reviewThree()
        val token = requireNotNull(vm.newTask.split).token
        vm.startSplit(plans)
        awaitSplitFinished()
        assertEquals(vm.newTask.problem, List(12) { StepState.DONE }, states())
        assertEquals(List(3) { listOf("copy", "folder", "tab", "agent", "card") }.flatten(), writes)
        assertEquals(List(3) { token }, cards.map { org.json.JSONObject(it).getJSONObject("extra").getString("job") })
        assertEquals(plans.map { it.label }, vm.queued.map { it.splitLabel })
        assertEquals(plans.map { it.message }, vm.queued.map { it.text })
        assertEquals(listOf("p0", "p1", "p2"), vm.queued.map { it.occupant?.id })
    }

    @Test fun splitQueueSurvivesClosedPanesWithoutBecomingAnUnboundDraft() = rig {
        vm.startSplit(reviewThree())
        awaitSplitFinished()
        val rows = vm.queued
        assertEquals(3, rows.size)
        val prefs = vm.getApplication<android.app.Application>().getSharedPreferences("test-split-queue", 0)
        val store = QueuedPromptStore(prefs)
        val seal = DraftSeal.seal
        val open = DraftSeal.open
        val restored = try {
            DraftSeal.seal = { it }
            DraftSeal.open = { it }
            assertTrue(store.save(rows))
            store.load()
        } finally {
            DraftSeal.seal = seal
            DraftSeal.open = open
        }
        assertEquals(rows.map { it.splitLabel }, restored.map { it.splitLabel })
        assertTrue(restored.all { it.needsTap && it.occupant != null })
        state("panes", emptyList<com.billmongan.herdrdroid.herdr.Pane>())
        vm.queuePass()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        vm.queuePass()
        assertEquals(rows.map { it.id }, vm.queued.map { it.id })
    }

    @Test fun splitDeliveryRequiresFreshQuotaAndTheSameOccupant() = rig {
        val plans = reviewThree()
        // The rig advances time while waiting for delivery. Keep the three-second foreground
        // poll from replacing the local inventory with the fake server's separate quota reply.
        vm.foreground = false
        vm.startSplit(plans)
        awaitSplitFinished()
        val row = vm.queued.first()
        val pane = requireNotNull(row.occupant)
        vm.publishForegroundInventory(row.serverId, listOf(pane), complete = true)
        var admitted = 0
        fun tryDelivery() {
            vm.updateQueued(row.id) { it.copy(leaving = true, sending = true, sendingSince = System.currentTimeMillis()) }
            assertTrue(vm.queuedById(row.id)?.leaving == true)
            // Finish this check before the next attempt changes the fake server's reply.
            val before = admitted
            vm.checkSplitDelivery(row, pane) { admitted++ }
            val deadline = System.nanoTime() + 5_000_000_000L
            fun finished() = admitted != before || vm.queuedById(row.id)?.leaving == false
            while (!finished() && System.nanoTime() < deadline) idle()
            assertTrue("Delivery check did not finish", finished())
        }
        holdReply = """{"${row.splitLabel}":null}"""
        tryDelivery()
        assertEquals(0, admitted)
        holdReply = """{"another":null}"""
        val fresh = kotlinx.coroutines.runBlocking {
            vm.splitRecipient(row.serverId, requireNotNull(connection), pane.id, requireNotNull(row.splitLabel), requireNotNull(pane.agent))
        }
        assertTrue("recipient changed", fresh.sameCardOccupant(pane))
        // A fresh remote read alone must not override a hold still displayed in the local list.
        val held = com.billmongan.herdrdroid.herdr.PaneQuotaHold(null, java.time.Instant.now())
        vm.publishForegroundInventory(row.serverId, listOf(pane.copy(quotaHold = held)), complete = true)
        tryDelivery()
        assertEquals(held, vm.pane(pane.id)?.quotaHold)
        assertEquals("local hold still applies", 0, admitted)
        vm.publishForegroundInventory(row.serverId, listOf(fresh), complete = true)
        assertTrue("fresh hold", !vm.adviceQuotaHold(row.serverId, requireNotNull(vm.pane(pane.id))))
        assertTrue("local privacy", vm.paneIsPrivate(row.serverId, pane) != true)
        tryDelivery()
        assertEquals("live=${vm.pane(pane.id)?.id} note=${vm.queuedById(row.id)?.note}", 1, admitted)
        holdReply = ""
        tryDelivery()
        assertEquals("A cached unrelated hold cannot prove the recipient is available", 1, admitted)
        holdReply = "{}"
        vm.publishForegroundInventory(row.serverId, listOf(pane.copy(terminalId = "replacement")), complete = true)
        tryDelivery()
        assertEquals(1, admitted)
    }

    @Test fun privateAfterLaunchStopsBeforeCardOrMessage() = rig {
        val plans = reviewThree()
        privateAfterStart = true
        vm.startSplit(plans)
        awaitSplitFinished()
        assertEquals(listOf("copy", "folder", "tab", "agent"), writes)
        assertTrue(cards.isEmpty() && vm.queued.isEmpty())
        assertTrue(states().drop(2).all { it == StepState.WAITING })
    }

    @Test fun failedFirstSplitCopyStopsAllRowsAndRepeatedStartCannotRetryIt() = rig {
        val plans = reviewThree()
        fail["copy"] = { ExecResult(3, "", "existing folder") }
        vm.startSplit(plans)
        vm.startSplit(plans)
        awaitSplitFinished()
        assertEquals(vm.newTask.problem, listOf("copy"), writes)
        assertEquals(StepState.FAILED, states().first())
        assertTrue(states().drop(1).all { it == StepState.WAITING })
        vm.startSplit(plans)
        idle()
        assertEquals(listOf("copy"), writes)
        assertTrue(cards.isEmpty())
    }

    @Test fun theReviewShowsWhatWillHappenAndChangesNothing() = rig {
        fill()
        review()
        val plan = checkNotNull(vm.newTask.plan)
        assertEquals("/home/demo/fix-the-login", plan.copy!!.path)
        assertEquals("fix-the-login", plan.label)
        assertEquals("Fix the login\nDone when: tests pass\nSay so when it is done.", plan.message)
        assertEquals("Fix the login", plan.cardTitle)
        assertNotNull(plan.board)
        assertEquals(emptyList<String>(), writes)
    }

    @Test fun aDoubleTapStartsOneTaskWithEachStepOnceInOrder() = rig {
        fill()
        review()
        vm.startNewTask()
        vm.startNewTask()
        idle()
        vm.startNewTask()
        idle()
        assertEquals(listOf("copy", "folder", "tab", "agent", "card"), writes)
        val row = vm.queued.single()
        assertEquals("fixture", row.serverId)
        assertEquals("p9", row.paneId)
        assertEquals("Fix the login\nDone when: tests pass\nSay so when it is done.", row.text)
        assertTrue(cards.single(), "tests pass" in cards.single())
        assertTrue(commands.single { "'tab' 'create'" in it }, "'/home/demo/fix-the-login'" in commands.single { "'tab' 'create'" in it })
    }

    @Test fun aRunWatchedToTheEndClosesTheSheetClearsTheFormAndOpensTheAgent() = rig {
        fill()
        review()
        start()
        val t = vm.newTask
        assertEquals(false, t.open)
        assertEquals("", t.goal)
        assertEquals("", t.doneWhen)
        assertTrue(t.steps.isEmpty())
        assertNull(t.plan)
        assertNull(t.git)
        assertEquals(Screen.Agent("p9"), vm.screen)
    }

    @Test fun aSheetClosedDuringTheRunLeavesTheUserWhereTheyAreAndSaysItStarted() = rig {
        fill()
        review()
        vm.screen = Screen.Agent("p1")
        vm.startNewTask()
        vm.backNewTask()
        idle()
        assertEquals(listOf("copy", "folder", "tab", "agent", "card"), writes)
        assertEquals(Screen.Agent("p1"), vm.screen)
        assertEquals("New task started: fix-the-login", vm.lastToast)
        assertEquals("", vm.newTask.goal)
        assertTrue(vm.newTask.steps.isEmpty())
    }

    @Test fun withoutACopyOrCardTheAgentStartsInTheFolderItself() = rig {
        fill()
        vm.newTask.separate = false
        vm.newTask.makeCard = false
        vm.newTask.folder = "/home/demo/my folder's"
        review()
        start()
        assertEquals(listOf("folder", "tab", "agent"), writes)
        assertEquals("mkdir -p '/home/demo/my folder'\"'\"'s'", commands.first { it.startsWith("mkdir") })
    }

    @Test fun aConnectionReplacedAfterTheReviewStartsNothing() = rig {
        fill()
        review()
        connection = Any()
        start()
        assertEquals(emptyList<String>(), writes)
        assertNull(vm.newTask.plan)
        assertTrue(vm.newTask.problem!!, "Review again" in vm.newTask.problem!!)
    }

    @Test fun aLinkLostDuringTheCopyMayHaveHappenedAndIsNotRepeated() = rig {
        fill()
        review()
        fail["copy"] = { throw IOException("gone") }
        start()
        idle()
        assertEquals(listOf("copy"), writes)
        assertEquals(listOf(StepState.UNKNOWN, StepState.WAITING, StepState.WAITING, StepState.WAITING), states())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun aConnectionReplacedBeforeTheCommandIsAPlainFailure() = rig {
        fill()
        review()
        fail["copy"] = { throw ConnectionChanged() }
        start()
        assertEquals(StepState.FAILED, states().first())
    }

    @Test fun aRefusedCopyStopsAndSaysWhy() = rig {
        fill()
        review()
        fail["copy"] = { ExecResult(3, "", "Something is already at that path.\n") }
        start()
        assertEquals(listOf("copy"), writes)
        assertEquals(StepState.FAILED, states().first())
        assertEquals("Something is already at that path.", vm.newTask.steps.first().detail)
    }

    @Test fun anAgentThatFailsInItsTabSaysWhatWasAlreadyMade() = rig {
        fill()
        review()
        fail["agent"] = { ExecResult(1, "", "agent start timed out") }
        start()
        assertEquals(listOf(StepState.DONE, StepState.UNKNOWN, StepState.WAITING, StepState.WAITING), states())
        val made = vm.newTask.made!!
        assertTrue(made, "/home/demo/fix-the-login" in made && "the tab fix-the-login" in made && "deleted nothing" in made)
        assertTrue(vm.queued.isEmpty())
        assertTrue(cards.isEmpty())
    }

    @Test fun aCardTheBoardRefusesStopsTheFirstMessage() = rig {
        fill()
        review()
        fail["card"] = { ExecResult(1, """{"ok":false,"error":{"code":"frozen","message":"The board is frozen."}}""", "") }
        start()
        assertEquals(listOf(StepState.DONE, StepState.DONE, StepState.FAILED, StepState.WAITING), states())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun whatWasTypedAndRunIsKeptOutsideTheScreen() = rig {
        fill()
        vm.newTask.open = false
        vm.openNewTask()
        assertEquals("Fix the login", vm.newTask.goal)
        review()
        fail["card"] = { throw IOException("gone") }
        start()
        vm.backNewTask()
        assertEquals(false, vm.newTask.open)
        // Kept after a stop.
        assertEquals("Fix the login", vm.newTask.goal)
        assertTrue(vm.newTask.steps.isEmpty())
    }
}
