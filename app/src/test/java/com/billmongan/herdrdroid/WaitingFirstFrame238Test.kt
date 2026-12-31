package com.billmongan.herdrdroid

import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class WaitingFirstFrame238Test {
    @get:org.junit.Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun agedWorkingQueueShowsOnlyTextUntilChecked() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val server = rig.a.server.id
            val pane = rig.a.pane().copy(agent = "codex", status = Status.WORKING)
            val prompt = Prompt("Which folder should hold the report?", listOf(Choice("Here", "1", false)),
                codexQuestion = true, codexQueued = true)
            rig.state("panes", listOf(pane))
            vm.cardCache.put(server, CachedCard(pane, prompt, "", SystemClock.elapsedRealtime() - CardCache.UNCONFIRMED_MS))
            assertNull(vm.cardCache.get(server, pane.id, pane))
            val row = vm.visibleInboxQuestions().single { it.key == "$server|${pane.id}" }
            assertEquals(EntryState.READING, row.state)
            val preview = checkNotNull(row.prompt)
            assertEquals(prompt.question, preview.question)
            assertTrue(preview.terminalReview)
            assertTrue(preview.choices.isEmpty())
            assertNull(row.target)
            rig.state("panes", listOf(pane.copy(status = Status.UNKNOWN)))
            val unknown = vm.visibleInboxQuestions().single { it.key == row.key }
            assertEquals(prompt.question, unknown.prompt?.question)
            assertNull(unknown.target)
            rig.state("panes", listOf(pane.copy(terminalId = "replacement")))
            assertTrue(vm.visibleInboxQuestions().none { it.key == row.key })
            vm.cardCache.drop(server, pane.id)
            rig.state("panes", listOf(pane))
            assertTrue(vm.visibleInboxQuestions().none { it.key == row.key })
        } finally { rig.close() }
    }

    @Test fun aLateRedrawCannotReviveAnAnsweredQueueOrEraseItsSuccessor() {
        var now = 100L
        val cache = CardCache { now }
        val pane = com.billmongan.herdrdroid.herdr.Pane("p", "tab", "w", "codex", Status.WORKING, "", "/work", terminalId = "t")
        val q = Prompt("Keep this?", listOf(Choice("Yes", "1", false)), codexQuestion = true, codexQueued = true)
        val next = q.copy(question = "Keep that?")
        cache.put("s", CachedCard(pane, q, "", now))
        cache.dropAnsweredQueue("s", pane, q)
        cache.put("s", CachedCard(pane, q, "", now))
        assertNull(cache.queuedPreview("s", pane))
        assertFalse(cache.answeredQueue("s", pane.copy(terminalId = "new"), q))
        cache.put("s", CachedCard(pane, next, "", now))
        cache.dropAnsweredQueue("s", pane, q)
        assertEquals(next, cache.get("s", pane.id, pane)?.prompt)
        now += 8_001L
        assertFalse(cache.answeredQueue("s", pane, q))
    }

    @Test fun blockedPaneWithoutTextHasAReadOnlyRowBeforeTheFirstRead() {
        val rig = AskRig()
        try {
            val pane = rig.a.pane().copy(status = Status.NEEDS_YOU)
            rig.state("panes", listOf(pane))
            val row = rig.vm.visibleInboxQuestions().single { it.source.pane.id == pane.id }
            assertEquals(EntryState.READING, row.state)
            assertNull(row.prompt)
            assertNull(row.target)
            assertEquals(1, rig.vm.serverWaitingCount(rig.a.server.id))
        } finally { rig.close() }
    }

    @Test fun returningShowsTheSameQuestionWithoutRestoringAnAnswerTarget() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val pane = rig.a.pane().copy(status = Status.NEEDS_YOU)
            rig.state("panes", listOf(pane))
            val src = QuestionSource(rig.a.server.id, rig.a.server.label, true, pane, connection = rig.a.connection)
            val prompt = Prompt("Which file?", listOf(Choice("First", "1", false)), claudeAsk = true)
            val feed = vm.questionsFeed
            feed.aggregator.update(listOf(src))
            feed.aggregator.applyRead(src, QuestionRead(prompt, Any()))
            feed.publish()
            feed.hide()
            val start = SystemClock.elapsedRealtime()
            val row = vm.visibleInboxQuestions().single { it.key == src.key }
            assertEquals(0L, SystemClock.elapsedRealtime() - start)
            assertEquals(prompt, row.prompt)
            assertEquals(EntryState.READING, row.state)
            assertNull(row.target)
            rig.state("panes", listOf(pane.copy(terminalId = "replacement")))
            assertTrue(vm.visibleInboxQuestions().none { it.prompt == prompt })
        } finally { rig.close() }
    }

    @Test fun fourApprovalsAppearBeforeRecommendationsOrASlowPeerReturn() {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        fun side(id: String, waitOn: String) = object : AskSide(id) {
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): com.billmongan.herdrdroid.ssh.ExecResult {
                if (waitOn in command) {
                    if (waitOn == " suggestions ") started.complete(Unit)
                    release.await()
                }
                return super.immediate(command, timeoutSeconds, expectedConnection)
            }
        }
        val rig = AskRig(side("fixture-a", " suggestions "), side("fixture-b", " ask-queue "))
        try {
            for (i in 1..4) rig.a.ask("Q-$i")
            kotlinx.coroutines.runBlocking {
                val read = launch { rig.vm.waiting.round() }
                try {
                    kotlinx.coroutines.withTimeout(5000) { started.await() }
                    assertEquals(4, rig.vm.waiting.open().size)
                    val chat = rig.vm.waiting.chat
                    val alerts = chat.javaClass.getDeclaredField("alerted").apply { isAccessible = true }.get(chat) as Map<*, *>
                    assertEquals(4, (alerts[rig.a.server.id] as Set<*>).size)
                    assertFalse(read.isCompleted)
                } finally { release.complete(Unit) }
            }
        } finally { release.complete(Unit); rig.close() }
    }

    @Test fun slowServerFirstFrame() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val side = rig.a
            val pane = side.pane().copy(status = Status.NEEDS_YOU)
            rig.state("panes", listOf(pane))
            val prompt = Prompt("Choose the folder?", listOf(Choice("Here", "1", false)), claudeAsk = true)
            vm.cardCache.put(side.server.id, CachedCard(pane, prompt, "", SystemClock.elapsedRealtime()))
            val src = QuestionSource(side.server.id, side.server.label, true, pane, connection = side.connection)
            val feed = vm.questionsFeed
            val start = SystemClock.elapsedRealtime()
            // The first composition precedes the effect which starts the feed.
            val initial = vm.visibleInboxQuestions().singleOrNull { it.key == src.key }
            val at = SystemClock.elapsedRealtime() - start
            vm.viewModelScope.launch {
                feed.aggregator.update(listOf(src))
                feed.publish()
                delay(2500)
                feed.aggregator.applyRead(src, QuestionRead(prompt, Any()))
                feed.publish()
            }
            rig.idle()
            val loading = vm.visibleInboxQuestions().singleOrNull { it.key == src.key }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
            val fresh = vm.visibleInboxQuestions().single { it.key == src.key }
            assertEquals(EntryState.READY, fresh.state)
            assertEquals(prompt, fresh.prompt)
            assertEquals("initial=$at ms, loading=${loading?.prompt != null}, live=${SystemClock.elapsedRealtime() - start} ms", prompt, initial?.prompt)
            assertEquals(EntryState.READING, initial?.state)
            assertNull(initial?.target)
            assertEquals(prompt, loading?.prompt)
            assertNull(loading?.target)
            assertEquals(0L, at)
        } finally { rig.close() }
    }

    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()

    @Test fun coldStartRestoresAllSealedDialogsWithoutTargetsAndLockForgetsThem() = restoredDialogs(false)

    @Test fun checkedAndDisconnectedPreviewsStayGone() = restoredDialogs(true)

    private fun restoredDialogs(disconnect: Boolean) {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val store = com.billmongan.herdrdroid.transcript.ChatStore(folder.root,
                { bytes: ByteArray -> bytes.reversedArray() }, { bytes: ByteArray -> bytes.reversedArray() })
            val panes = (1..3).map { rig.a.pane().copy(id = "p$it", terminalId = "t$it", status = Status.NEEDS_YOU) }
            val rows = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single/screen.ansi")).readText().lines()
            val now = SystemClock.elapsedRealtime()
            val screens = panes.map { pane -> com.billmongan.herdrdroid.herdr.PaneScreen(
                pane.id, pane.terminalId!!, "", "blocked", "digest", rows, rows, rows, now, "claude") }
            assertTrue(store.saveScreens(rig.a.server.id, KeptScreens.encode(panes, screens, System.currentTimeMillis(), now)))
            vm.chatStoreForTest = store
            rig.state("panes", emptyList<Any>())
            rig.state("current", null)
            vm.waiting.preview.warm()
            val until = System.nanoTime() + 8_000_000_000L
            while (vm.visibleInboxQuestions().isEmpty() && System.nanoTime() < until) { rig.idle(); Thread.sleep(5) }
            val first = vm.visibleInboxQuestions()
            assertEquals(3, first.size)
            assertTrue(first.all { it.state == EntryState.READING && it.prompt != null && it.target == null })
            assertTrue(vm.questionsFeed.entries.isEmpty())
            if (disconnect) {
                vm.rememberCard(rig.a.server.id, panes.first(), null, "")
                assertEquals(2, vm.visibleInboxQuestions().size)
                vm.waiting.preview.dropServer(rig.a.server.id)
                vm.waiting.preview.warm()
                rig.idle()
                assertTrue(vm.visibleInboxQuestions().isEmpty())
                return
            }
            vm.exportMarkdown("p1", "Sample", "agent", emptyList())
            assertNotNull(vm.markdownExport)
            rig.state("current", rig.a.server)
            rig.state("panes", listOf(panes.first().copy(terminalId = "new")))
            val replacement = vm.visibleInboxQuestions().single()
            assertEquals("new", replacement.source.pane.terminalId)
            assertNull(replacement.prompt)
            assertNull(replacement.target)
            vm.refreshAppLock(true)
            assertNull(vm.markdownExport)
            rig.state("current", null)
            rig.state("locked", false)
            assertTrue(vm.visibleInboxQuestions().isEmpty())
        } finally { rig.close() }
    }

    @Test fun serverSwitchShowsEveryKnownPaneButNoOtherOccupantOrAnsweredCard() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val prompt = Prompt("Choose folder", listOf(Choice("Here", "1", false)))
            val panes = (1..10).map { rig.a.pane().copy(id = "p$it", status = Status.NEEDS_YOU) }
            for (p in panes) vm.cardCache.put(rig.a.server.id, CachedCard(p, prompt, "", SystemClock.elapsedRealtime()))
            rig.state("panes", panes)
            val before = vm.visibleInboxQuestions()
            assertEquals(10, before.size)
            assertTrue(before.all { it.prompt == prompt && it.target == null && it.state == EntryState.READING })
            rig.state("serverPanes", mapOf(rig.a.server.id to panes))
            rig.state("current", rig.b.server)
            rig.state("panes", listOf(rig.b.pane().copy(status = Status.NEEDS_YOU)))
            val switched = vm.visibleInboxQuestions()
            assertEquals(11, switched.size)
            val restored = switched.filterNot { it.source.current }
            assertEquals(10, restored.size)
            assertTrue(restored.all { it.source.serverId == rig.a.server.id && it.prompt == prompt && it.target == null })
            assertNull(switched.single { it.source.current }.prompt)
            rig.state("serverPanes", mapOf(rig.a.server.id to listOf(
                panes[0].copy(status = Status.IDLE), panes[1].copy(terminalId = "other"))))
            val unread = vm.visibleInboxQuestions()
            assertEquals(2, unread.size)
            assertTrue(unread.all { it.state == EntryState.READING && it.prompt == null && it.target == null })
            assertEquals(setOf("other", rig.b.pane().terminalId), unread.map { it.source.pane.terminalId }.toSet())
        } finally { rig.close() }
    }

    @Test fun aRequestFromAnEarlierConnectionCannotBeDecided() {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1")
            val row = rig.read().single()
            rig.a.connection = Any()
            assertEquals(row, rig.vm.waiting.listed().single())
            assertTrue(rig.vm.waiting.open().isEmpty())
            rig.a.end("Q-1", "answered", "computer")
            rig.decide(row)
            assertTrue(rig.a.decided.isEmpty())
            assertTrue(rig.read().isEmpty())
            assertTrue(rig.vm.waiting.listed().isEmpty())
        } finally { rig.close() }
    }
}
