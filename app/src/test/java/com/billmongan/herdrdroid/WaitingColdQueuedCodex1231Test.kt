package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CodexQueuedQuestion
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneScreen
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.transcript.ChatStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A saved queue can explain a wait but cannot authorize an answer. */
@RunWith(AndroidJUnit4::class)
class WaitingColdQueuedCodex1231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val folder = org.junit.rules.TemporaryFolder()

    private val question = "The build host has 8.5 GiB free and the remaining Ferrite checks reuse a task-owned Docker build-cache volume. " +
        "The approval hook blocked scripted removal. After the active run exits, may I remove only codex-ferrite-build on the build host " +
        "and rebuild that cache for the remaining checks?"

    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/screens/codex/derived-2.2.15-queued-question/$name")) { name }.readText().trimEnd()

    /** The Codex pane of the open server, working, with a queued question. */
    private fun codexPane(rig: AskRig) = rig.a.pane().copy(
        agent = "codex", status = Status.WORKING, tabLabel = "codex", terminalId = "t-codex")

    /**
     * Cold start: seal [screen] as [pane]'s last kept screen with the listed [status], then warm the
     * preview with no server open and no pane loaded. Nothing has been opened.
     */
    private fun coldStart(rig: AskRig, pane: Pane, screen: String, status: String) {
        val store = ChatStore(folder.root, { bytes: ByteArray -> bytes.reversedArray() }, { bytes: ByteArray -> bytes.reversedArray() })
        val now = SystemClock.elapsedRealtime()
        val rows = screen.lines()
        val kept = PaneScreen(pane.id, pane.terminalId.orEmpty(), "", status, "digest", rows, rows, rows, now, pane.agent.orEmpty())
        check(store.saveScreens(rig.a.server.id, KeptScreens.encode(listOf(pane), listOf(kept), System.currentTimeMillis(), now)))
        rig.vm.chatStoreForTest = store
        rig.state("panes", emptyList<Any>())
        rig.state("current", null)
        rig.vm.waiting.preview.clear()
        rig.vm.waiting.preview.warm()
        val until = System.nanoTime() + 3_000_000_000L
        while (entry(rig, pane) == null && System.nanoTime() < until) { rig.idle(); Thread.sleep(5) }
    }

    private fun entry(rig: AskRig, pane: Pane) =
        rig.vm.visibleInboxQuestions().singleOrNull { it.source.pane.id == pane.id }


    @Test fun coldOpenQueuedQuestionAppearsWithNoPaneOpened() {
        val rig = AskRig()
        try {
            val pane = codexPane(rig)
            coldStart(rig, pane, res("queued.txt"), "working")
            val entry = entry(rig, pane)
            assertNotNull("the open queued question must appear in Waiting for You on a cold start", entry)
            assertEquals(EntryState.READING, entry!!.state)
            assertNull("a kept screen is never an answer target", entry.target)
            assertEquals(question, entry.prompt?.question)
        } finally { rig.close() }
    }

    @Test fun coldFoldedQueueStillCounts() {
        val rig = AskRig()
        try {
            val pane = codexPane(rig)
            val folded = res("queued.txt").lines().filterNot { it.startsWith("? ") }.joinToString("\n")
            coldStart(rig, pane, folded, "working")
            val entry = entry(rig, pane)
            assertNotNull("a folded queue count is still a question", entry)
            assertTrue(entry!!.prompt!!.codexQuestion)
            assertTrue(entry.prompt!!.terminalReview)
            assertEquals(1, CodexQueuedQuestion.collapsedCount(entry.prompt))
        } finally { rig.close() }
    }

    @Test fun coldPluralQueueShowsTheFoldedCount() {
        val rig = AskRig()
        try {
            val pane = codexPane(rig)
            val folded = res("queued.txt").lines().filterNot { it.startsWith("? ") }
                .joinToString("\n").replace("? 1 question", "? 2 questions")
            coldStart(rig, pane, folded, "working")
            val entry = entry(rig, pane)
            assertNotNull("a plural folded queue is still a question", entry)
            assertEquals(2, CodexQueuedQuestion.collapsedCount(entry!!.prompt))
            assertTrue(entry.prompt!!.question.contains("2 questions"))
        } finally { rig.close() }
    }

    @Test fun coldPartlyDrawnQueueStillCounts() {
        val rig = AskRig()
        try {
            val pane = codexPane(rig)
            val partly = """
                • Queued follow-up inputs

                  1 of 3
                  Choose a color?

                  enter submit   ^] skip   shift+→ main prompt   shift+← next question
            """.trimIndent()
            coldStart(rig, pane, partly, "working")
            val entry = entry(rig, pane)
            assertNotNull("a partly drawn picker is still a question", entry)
            assertTrue(entry!!.prompt!!.codexQuestion)
        } finally { rig.close() }
    }


    @Test fun coldBlockedQueuedQuestionStillAppears() {
        val rig = AskRig()
        try {
            val pane = codexPane(rig).copy(status = Status.NEEDS_YOU)
            coldStart(rig, pane, res("queued.txt"), "blocked")
            val entry = entry(rig, pane)
            assertNotNull(entry)
            assertEquals(question, entry!!.prompt?.question)
        } finally { rig.close() }
    }

    /** An ordinary working pane has no queue. */
    @Test fun coldWorkingPaneWithNoQuestionDoesNotAppear() {
        val rig = AskRig()
        try {
            val pane = codexPane(rig)
            coldStart(rig, pane, res("after.txt"), "working")
            assertNull(entry(rig, pane))
            assertTrue(rig.vm.visibleInboxQuestions().isEmpty())
        } finally { rig.close() }
    }

}
