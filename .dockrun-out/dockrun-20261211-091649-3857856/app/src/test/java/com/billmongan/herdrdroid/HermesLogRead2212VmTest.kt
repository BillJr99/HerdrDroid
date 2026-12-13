package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.TextItem
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A Hermes log read follows the session the open chat is showing, and it is bound to the pane,
 * occupant, and connection it started on. Herdr catching up to that session keeps the read. A read
 * started on the previous session, or on a pane or connection that was replaced, is dropped.
 */
@RunWith(RobolectricTestRunner::class)
class HermesLogRead2212VmTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun aResumedReadSurvivesHerdrCatchingUp() = fixture {
        setWait("session-b", "session-a")
        during = { setPanes("session-b") }
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        assertTrue(commands.single().contains("session-b"))
    }

    @Test fun aResumedStreamSurvivesHerdrCatchingUp() = fixture {
        setWait("session-b", "session-a")
        lines = listOf("Kept", "Caught")
        during = { setPanes("session-b") }
        assertTrue(vm.followTranscript("p1"))
        assertEquals(listOf("Kept", "Caught"), texts())
        assertTrue(commands.single().contains("session-b"))
    }

    @Test fun aStaleReadAfterResumeIsDropped() = fixture {
        during = { setWait("session-b", "session-a") }
        assertFalse(vm.readTranscript("p1"))
        assertEquals(emptyList<String>(), texts())
        assertTrue(commands.single().contains("session-a"))
    }

    @Test fun aStaleStreamAfterResumeIsDropped() = fixture {
        lines = listOf("Kept", "Stale")
        during = { setWait("session-b", "session-a") }
        assertFalse(vm.followTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        assertTrue(commands.single().contains("session-a"))
    }

    @Test fun aFollowAppliesOnTheInjectedDispatcher() = fixture {
        var checks = 0
        vm.transcriptApplyDispatcher = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext): Boolean {
                checks++
                return false
            }
            override fun dispatch(context: CoroutineContext, block: Runnable) = error("a follow must not hop threads")
        }
        assertTrue(vm.followTranscript("p1"))
        assertTrue(checks > 0)
        assertEquals(listOf("Kept"), texts())
    }

    @Test fun aSameSessionReadAfterTheOccupantIsReplacedIsDropped() = fixture {
        during = { setPanes("session-a", terminalId = "terminal-b") }
        assertFalse(vm.readTranscript("p1"))
        assertEquals("terminal-b", vm.pane("p1")?.terminalId)
        assertEquals(emptyList<String>(), texts())
        assertTrue(commands.single().contains("session-a"))
    }

    @Test fun aSameSessionStreamAfterTheOccupantIsReplacedIsDropped() = fixture {
        lines = listOf("Kept", "Stale")
        during = { setPanes("session-a", terminalId = "terminal-b") }
        assertFalse(vm.followTranscript("p1"))
        assertEquals("terminal-b", vm.pane("p1")?.terminalId)
        assertEquals(listOf("Kept"), texts())
        assertTrue(commands.single().contains("session-a"))
    }

    @Test fun aSameSessionReadAfterReconnectIsDropped() = fixture {
        during = { connection = Any() }
        assertFalse(vm.readTranscript("p1"))
        assertEquals(emptyList<String>(), texts())
        assertTrue(commands.single().contains("session-a"))
    }

    @Test fun aSameSessionStreamAfterReconnectIsDropped() = fixture {
        lines = listOf("Kept", "Stale")
        during = { connection = Any() }
        assertFalse(vm.followTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        assertTrue(commands.single().contains("session-a"))
    }

    @Test fun anExpiredResumeHidesTheChatAndKeysStillReachThePaneAndTextWaitsForTheFallbackRead_Bill20261206() = fixture {
        var now = 10_000L
        vm.hermesResumeClock = { now }
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        assertTrue(vm.hermesUnconfirmed("p1"))
        now = 10_000L + vm.hermesResumeWaitMs
        assertEquals(listOf("Kept"), texts())
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        lines = listOf("Rebound")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val read = async { vm.readTranscript("p1") }
                held.await()
                assertEquals(emptyList<String>(), texts())
                assertNull(vm.hermesPendingSession("p1"))
                assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
                assertTrue(vm.hermesUnconfirmed("p1"))
                assertTrue(commands.last().contains("session-a"))
                assertTrue(commands.any { it.contains("session-b") })
                vm.sendKeys("p1", "enter")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
                release.complete(Unit)
                assertTrue(read.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(listOf("Rebound"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun aNonConfirmingSessionChangeHidesOptimisticChatAndLetsKeysThroughButHoldsTextUntilRebound_Bill20261206() = fixture {
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        setPanes("session-c")
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
        assertEquals(emptyList<String>(), texts())
        assertNull(vm.hermesPendingSession("p1"))
        assertTrue(vm.hermesUnconfirmed("p1"))
        lines = listOf("Third")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val read = async { vm.readTranscript("p1") }
                held.await()
                assertEquals(emptyList<String>(), texts())
                assertNull(vm.hermesPendingSession("p1"))
                assertTrue(vm.hermesUnconfirmed("p1"))
                assertTrue(commands.last().contains("session-c"))
                vm.sendKeys("p1", "enter")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
                release.complete(Unit)
                assertTrue(read.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(listOf("Third"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun anOccupantReplacementWhileOptimisticChatIsVisibleHidesItAndLetsKeysThroughButHoldsTextUntilRebound_Bill20261206() = fixture {
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        setPanes("session-a", terminalId = "terminal-b")
        lines = listOf("Rebound")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val read = async { vm.readTranscript("p1") }
                held.await()
                assertEquals(emptyList<String>(), texts())
                assertTrue(vm.hermesUnconfirmed("p1"))
                assertTrue(commands.last().contains("session-a"))
                vm.sendKeys("p1", "enter")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
                release.complete(Unit)
                assertTrue(read.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(listOf("Rebound"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun aReconnectWhileOptimisticChatIsVisibleHidesItAndLetsKeysThroughButHoldsTextUntilRebound_Bill20261206() = fixture {
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        connection = Any()
        lines = listOf("Rebound")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val read = async { vm.readTranscript("p1") }
                held.await()
                assertEquals(emptyList<String>(), texts())
                assertTrue(vm.hermesUnconfirmed("p1"))
                assertTrue(commands.last().contains("session-a"))
                vm.sendKeys("p1", "enter")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
                release.complete(Unit)
                assertTrue(read.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(listOf("Rebound"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun anIdentityChangeDuringRebindHoldLetsKeysThroughButHoldsTextUntilTheNewIdentityReads_Bill20261206() = fixture {
        var now = 10_000L
        vm.hermesResumeClock = { now }
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        now = 10_000L + vm.hermesResumeWaitMs
        lines = listOf("StaleFirst")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val read = async { vm.readTranscript("p1") }
                held.await()
                setPanes("session-c")
                vm.sendKeys("p1", "enter")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
                release.complete(Unit)
                assertFalse(read.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(emptyList<String>(), texts())
        assertTrue(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })

        lines = listOf("Third")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Third"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun aFolderChangeDuringUnconfirmedResumeHidesChatAndLetsKeysThroughButHoldsTextUntilRebound_Bill20261206() = fixture {
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())
        setPanes("session-a", cwd = "/other")
        lines = listOf("Rebound")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val read = async { vm.readTranscript("p1") }
                held.await()
                assertEquals(emptyList<String>(), texts())
                assertTrue(vm.hermesUnconfirmed("p1"))
                vm.sendKeys("p1", "enter")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
                release.complete(Unit)
                assertTrue(read.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(listOf("Rebound"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun aFollowThatNeverEndsIsCutOff() = fixture {
        blockFollow = true
        vm.transcriptFollowBoundMs = 1_000L
        assertFalse(vm.followTranscript("p1"))
        assertEquals(emptyList<String>(), texts())
    }

    @Test fun aStaleGuessReadCompletingAfterHoldArmsDoesNotReleaseTheHold() = fixture {
        var now = 10_000L
        vm.hermesResumeClock = { now }
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())

        lines = listOf("StaleGuess")
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val staleRead = async { vm.readTranscript("p1") }
                held.await()
                now = 10_000L + vm.hermesResumeWaitMs
                vm.noteHermesResumeReported("p1")
                assertEquals(emptyList<String>(), texts())
                assertTrue(vm.hermesUnconfirmed("p1"))
                release.complete(Unit)
                assertFalse(staleRead.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertEquals(emptyList<String>(), texts())
        assertTrue(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })

        lines = listOf("Fallback")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Fallback"), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun anUnreadableFallbackLogFallsBackToScreenViewAndReleasesTheHold() = fixture {
        var now = 10_000L
        vm.hermesResumeClock = { now }
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        assertEquals(listOf("Kept"), texts())

        now = 10_000L + vm.hermesResumeWaitMs
        assertTrue(vm.hermesUnconfirmed("p1"))
        assertEquals(emptyList<String>(), texts())
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })

        readOk = false
        assertFalse(vm.readTranscript("p1"))
        assertEquals(TranscriptMode.OFF, vm.transcriptState)
        assertEquals(emptyList<String>(), texts())
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun aBackgroundCatchUpCannotRestoreOptimisticOrStaleChatAfterIdentityChange() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-catchup").toFile()
        val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        vm.chatStoreForTest = store
        try {
            var now = 10_000L
            vm.hermesResumeClock = { now }
            setWait("session-b", "session-a")
            assertTrue(vm.readTranscript("p1"))
            assertEquals(listOf("Kept"), texts())

            // Leaving the pane during wait or hold never stashes optimistic content into cache or disk,
            // and reopening does not restore it.
            vm.resetTranscript("p2")
            vm.resetTranscript("p1")
            assertEquals(emptyList<String>(), texts())

            // An expired wait leaves a rebind hold active; catchUp during that hold persists nothing to cache or disk.
            val cacheMap = cacheMap()
            val pane = vm.pane("p1")!!
            val cached = CachedChat(listOf(TextItem("k-opt", "Optimistic")), "cur", false, null, -1L, null, "hermes")
            now = 10_000L + vm.hermesResumeWaitMs
            vm.noteHermesResumeReported("p1")
            assertTrue(vm.hermesUnconfirmed("p1"))
            vm.resetTranscript("p2")
            lines = listOf("ShouldSkipDuringHold")
            vm.catchUp("example", pane, cached)
            assertNull(cacheMap["example|p1"])
            Thread.sleep(50)
            assertNull(store.load("example", "p1"))

            // An in-flight background catchUp must discard its reply if identity changes before completion.
            cacheMap["example|p1"] = cached
            // Drop wait and hold so catchUp can start, then swap identity while catchUp is suspended on read.
            clearWait()
            state("hermesRebindHold", emptyMap<String, Any>())
            lines = listOf("ShouldDiscard")
            val held = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            holdRead = held
            releaseRead = release
            try {
                coroutineScope {
                    val job = async { vm.catchUp("example", pane, cached) }
                    held.await()
                    setPanes("session-c")
                    cacheMap.remove("example|p1")
                    release.complete(Unit)
                    job.await()
                }
            } finally {
                if (!release.isCompleted) release.complete(Unit)
                holdRead = null
                releaseRead = null
            }
            assertNull(cacheMap["example|p1"])
            Thread.sleep(50)
            assertNull(store.load("example", "p1"))
            vm.resetTranscript("p1")
            assertEquals(emptyList<String>(), texts())
        } finally {
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    @Test fun aStaleUnreadableGuessReadDoesNotReleaseTheHold() = fixture {
        var now = 10_000L
        vm.hermesResumeClock = { now }
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        failRead = true
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdRead = held
        releaseRead = release
        try {
            coroutineScope {
                val staleFail = async { vm.readTranscript("p1") }
                held.await()
                holdRead = null
                releaseRead = null
                now = 10_000L + vm.hermesResumeWaitMs
                vm.noteHermesResumeReported("p1")
                assertTrue(vm.hermesUnconfirmed("p1"))
                repeat(com.billmongan.herdrdroid.herdr.TRANSCRIPT_READER_FAILURES - 1) {
                    assertFalse(vm.readTranscript("p1"))
                    assertTrue(vm.hermesUnconfirmed("p1"))
                }
                assertFalse(vm.transcriptGaveUp)
                release.complete(Unit)
                assertFalse(staleFail.await())
            }
        } finally {
            if (!release.isCompleted) release.complete(Unit)
            holdRead = null
            releaseRead = null
        }
        assertFalse(vm.transcriptGaveUp)
        assertTrue(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun aRepeatedReaderFailureGiveUpReleasesTheHoldToScreenView() = fixture {
        var now = 10_000L
        vm.hermesResumeClock = { now }
        setWait("session-b", "session-a")
        assertTrue(vm.readTranscript("p1"))
        now = 10_000L + vm.hermesResumeWaitMs
        assertTrue(vm.hermesUnconfirmed("p1"))
        failRead = true
        repeat(com.billmongan.herdrdroid.herdr.TRANSCRIPT_READER_FAILURES) {
            assertFalse(vm.readTranscript("p1"))
        }
        assertTrue(vm.transcriptGaveUp)
        assertEquals(TranscriptMode.OFF, vm.transcriptState)
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun hidingAnExpiredResumeClearsPersistedDiskChat() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-test").toFile()
        val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        val pending = ArrayDeque<Runnable>()
        vm.chatStoreForTest = store
        vm.saveLaneForTest = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        try {
            var now = 10_000L
            vm.hermesResumeClock = { now }
            val optimistic = CachedChat(listOf(TextItem("k-old", "OldDisk")), "cur", false, null, -1L, null, "hermes")
            store.save("example", "p1", optimistic)
            store.saveQuestions("example", "p1", listOf(
                com.billmongan.herdrdroid.transcript.QuestionItem(
                    "q1",
                    listOf(com.billmongan.herdrdroid.transcript.QPart(question = "Which branch?")),
                    com.billmongan.herdrdroid.transcript.QState.ANSWERED,
                    agent = "Hermes",
                ),
            ))
            assertNotNull(store.load("example", "p1"))
            assertNotNull(store.loadQuestions("example", "p1"))

            setWait("session-b", "session-a")
            assertTrue(vm.readTranscript("p1"))
            // Backgrounding during wait must not overwrite disk with the unconfirmed guess chat.
            vm.onBackground()
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertEquals(listOf("OldDisk"), store.load("example", "p1")?.items?.filterIsInstance<TextItem>()?.map { it.text })

            now = 10_000L + vm.hermesResumeWaitMs
            vm.noteHermesResumeReported("p1")
            assertTrue(vm.hermesUnconfirmed("p1"))
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertNull(store.load("example", "p1"))
            assertEquals("Which branch?", store.loadQuestions("example", "p1")?.singleOrNull()?.parts?.singleOrNull()?.question)
            // Backgrounding during hold must not re-persist anything either.
            vm.onBackground()
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertNull(store.load("example", "p1"))

            vm.resetTranscript("p2")
            vm.resetTranscript("p1")
            assertEquals(emptyList<String>(), texts())
        } finally {
            vm.saveLaneForTest = null
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    @Test fun backgroundingDuringHermesResumeWaitOrHoldDoesNotPersistUnconfirmedChat() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-bg").toFile()
        val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        val pending = ArrayDeque<Runnable>()
        vm.chatStoreForTest = store
        vm.saveLaneForTest = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        try {
            var now = 10_000L
            vm.hermesResumeClock = { now }
            setWait("session-b", "session-a")
            assertTrue(vm.readTranscript("p1"))
            assertEquals(listOf("Kept"), texts())

            vm.onBackground()
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertNull(store.load("example", "p1"))

            now = 10_000L + vm.hermesResumeWaitMs
            vm.noteHermesResumeReported("p1")
            assertTrue(vm.hermesUnconfirmed("p1"))
            vm.onBackground()
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertNull(store.load("example", "p1"))
        } finally {
            vm.saveLaneForTest = null
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    @Test fun delayedPrefetchCompletingAfterSameSessionHoldResolvesDoesNotPublishOrPersist() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-prefetch").toFile()
        val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        val pending = ArrayDeque<Runnable>()
        vm.chatStoreForTest = store
        vm.saveLaneForTest = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        try {
            var now = 10_000L
            vm.hermesResumeClock = { now }
            val oldCached = CachedChat(listOf(TextItem("k-old", "OldCached")), "cur", false, null, -1L, null, "hermes",
                times = mapOf("k-old" to 1L))
            cacheMap()["example|p1"] = oldCached
            vm.resetTranscript("p2")

            lines = listOf("Delta")
            val held = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            holdRead = held
            releaseRead = release
            try {
                coroutineScope {
                    vm.prefetchChats()
                    held.await()
                    // Arm wait, expire it to clear cache + bump epoch, then resolve hold on same session-a while p1 stays closed.
                    setWait("session-b", "session-a")
                    now = 10_000L + vm.hermesResumeWaitMs
                    vm.noteHermesResumeReported("p1")
                    state("hermesRebindHold", emptyMap<String, Any>())
                    assertNull(cacheMap()["example|p1"])
                    release.complete(Unit)
                    joinPrefetch()
                }
            } finally {
                if (!release.isCompleted) release.complete(Unit)
                holdRead = null
                releaseRead = null
            }
            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertNull(cacheMap()["example|p1"])
            assertNull(store.load("example", "p1"))
        } finally {
            vm.saveLaneForTest = null
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    @Test fun failedReplacementSaveRetainsEvictionFenceAgainstDiskRestore() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-savefail").toFile()
        val seedStore = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        val appStore = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        val pending = ArrayDeque<Runnable>()
        vm.chatStoreForTest = appStore
        vm.saveLaneForTest = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        try {
            var now = 10_000L
            vm.hermesResumeClock = { now }
            // Write OldDisk via seedStore so appStore has never trusted that file; writes to it return false and preserve it.
            assertTrue(seedStore.save("example", "p1", CachedChat(listOf(TextItem("k-old", "OldDisk")), "cur", false, null, -1L, null, "hermes")))
            assertNotNull(seedStore.load("example", "p1"))

            setWait("session-b", "session-a")
            assertTrue(vm.readTranscript("p1"))
            now = 10_000L + vm.hermesResumeWaitMs
            vm.noteHermesResumeReported("p1")
            // Resolve wait/hold before the queued eviction runs, read a replacement chat, and stash -> persistChat supersedes clearPersistedChat.
            clearWait()
            state("hermesRebindHold", emptyMap<String, Any>())
            lines = listOf("Fresh")
            assertTrue(vm.readTranscript("p1"))
            vm.resetTranscript("p2")
            while (pending.isNotEmpty()) pending.removeFirst().run()

            // Replacement save returned false because the pre-existing file was untrusted; file stays on disk, so fence must stay up.
            assertNotNull(seedStore.load("example", "p1"))
            cacheMap().remove("example|p1")
            vm.resetTranscript("p1")
            assertEquals(emptyList<String>(), texts())
            assertNull(cacheMap()["example|p1"])
        } finally {
            vm.saveLaneForTest = null
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    @Test fun reopeningBeforeQueuedEvictionDoesNotRestoreStaleDiskChat() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-fence").toFile()
        val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        val pending = ArrayDeque<Runnable>()
        vm.chatStoreForTest = store
        vm.saveLaneForTest = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        try {
            var now = 10_000L
            vm.hermesResumeClock = { now }
            val optimistic = CachedChat(listOf(TextItem("k-old", "OldDisk")), "cur", false, null, -1L, null, "hermes")
            store.save("example", "p1", optimistic)
            assertNotNull(store.load("example", "p1"))

            setWait("session-b", "session-a")
            assertTrue(vm.readTranscript("p1"))
            now = 10_000L + vm.hermesResumeWaitMs
            vm.noteHermesResumeReported("p1")
            // Reader give-up releases hold to screen view before queued eviction executes on saveLane.
            failRead = true
            repeat(com.billmongan.herdrdroid.herdr.TRANSCRIPT_READER_FAILURES) {
                assertFalse(vm.readTranscript("p1"))
            }
            assertFalse(vm.hermesUnconfirmed("p1"))
            assertTrue(pending.isNotEmpty())
            assertNotNull(store.load("example", "p1"))

            // Rapid reopen before the queued disk delete executes must not resurrect OldDisk.
            vm.resetTranscript("p2")
            vm.resetTranscript("p1")
            assertEquals(emptyList<String>(), texts())
            assertNull(cacheMap()["example|p1"])

            while (pending.isNotEmpty()) pending.removeFirst().run()
            assertNull(store.load("example", "p1"))
        } finally {
            vm.saveLaneForTest = null
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    @Test fun prefetchDropsDiskCopyAndRereadsFromNewerInMemoryCacheInstalledDuringDiskLoad() = fixture {
        val dir = java.nio.file.Files.createTempDirectory("hd-chatstore-prefetch-interleave").toFile()
        val pauseDiskLoad = java.util.concurrent.atomic.AtomicBoolean(false)
        val diskLoadStarted = java.util.concurrent.CountDownLatch(1)
        val releaseDiskLoad = java.util.concurrent.CountDownLatch(1)
        val store = com.billmongan.herdrdroid.transcript.ChatStore(
            dir,
            { it },
            { bytes ->
                if (pauseDiskLoad.compareAndSet(true, false)) {
                    diskLoadStarted.countDown()
                    releaseDiskLoad.await(5, java.util.concurrent.TimeUnit.SECONDS)
                }
                bytes
            },
        )
        val pending = ArrayDeque<Runnable>()
        vm.chatStoreForTest = store
        vm.saveLaneForTest = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pending += block
            }
        }
        try {
            val oldDisk = CachedChat(
                items = listOf(TextItem("k-old", "OldDisk")),
                cursor = "{\"off\":1}",
                more = false,
                title = null,
                start = -1L,
                file = null,
                agent = "hermes",
                times = mapOf("k-old" to 1_000L),
            )
            assertTrue(store.save("example", "p1", oldDisk))

            vm.resetTranscript("p2")
            cacheMap().remove("example|p1")
            commands.clear()
            lines = listOf("Delta")

            pauseDiskLoad.set(true)
            vm.prefetchChats()
            assertTrue("expected prefetch to enter disk load", diskLoadStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            val newerInMem = CachedChat(
                items = listOf(TextItem("k-new", "NewerMem")),
                cursor = "{\"off\":9}",
                more = false,
                title = null,
                start = -1L,
                file = null,
                agent = "hermes",
                times = mapOf("k-new" to 2_000L),
            )
            cacheMap()["example|p1"] = newerInMem
            releaseDiskLoad.countDown()
            joinPrefetch()
            while (pending.isNotEmpty()) pending.removeFirst().run()

            assertEquals(1, commands.size)
            assertTrue("expected prefetch to reread from newer in-memory cursor: ${commands.single()}", "\"off\":9" in commands.single())
            assertFalse("prefetch must not use older disk cursor: ${commands.single()}", "\"off\":1" in commands.single())
            assertEquals(
                listOf("NewerMem", "Delta"),
                cacheMap()["example|p1"]?.items?.filterIsInstance<TextItem>()?.map { it.text },
            )
        } finally {
            releaseDiskLoad.countDown()
            vm.saveLaneForTest = null
            vm.chatStoreForTest = null
            dir.deleteRecursively()
        }
    }

    private fun fixture(test: suspend Fixture.() -> Unit) {
        val f = Fixture()
        try {
            runBlocking { withTimeout(15_000) { f.test() } }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        override var connection: Any = Any()
        val commands = mutableListOf<String>()
        var lines = listOf("Kept")
        var readOk = true
        var failRead = false
        var during: () -> Unit = {}
        var blockFollow = false
        var holdRead: CompletableDeferred<Unit>? = null
        var releaseRead: CompletableDeferred<Unit>? = null
        private var ranDuring = false

        init {
            val server = Server("example", "Example", "example.invalid", 22, "reader", "herdr")
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            setPanes("session-a")
            vm.screen = Screen.Agent("p1")
            field("transcriptPane").set(vm, "p1")
            vm.transcriptApplyDispatcher = Dispatchers.Unconfined
            vm.transcriptFollowBoundMs = 3_000L
        }

        fun setPanes(sessionId: String, terminalId: String = "terminal-a", cwd: String = "/demo") {
            state("panes", listOf(Pane("p1", "tab", "w1", "hermes", Status.IDLE, "", cwd,
                sessionId = sessionId, scrollOffset = 0, terminalId = terminalId)))
        }

        fun setWait(requested: String, reported: String) {
            val type = AppViewModel::class.java.declaredClasses.first { it.simpleName == "HermesResumeWait" }
            val ctor = type.declaredConstructors.single { it.parameterCount == 5 }
            ctor.isAccessible = true
            val pane = vm.pane("p1")!!
            val occupant = com.billmongan.herdrdroid.herdr.Occupant.of(pane)
            state("hermesResumeWait", mapOf("example|p1" to ctor.newInstance(
                requested, reported, occupant, connection, vm.hermesResumeClock())))
        }

        fun clearWait() {
            state("hermesResumeWait", emptyMap<String, Any>())
        }

        @Suppress("UNCHECKED_CAST")
        fun cacheMap(): MutableMap<String, CachedChat> =
            field("transcriptCache").get(vm) as MutableMap<String, CachedChat>

        suspend fun joinPrefetch() {
            val job = field("prefetchJob").get(vm) as? kotlinx.coroutines.Job ?: return
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!job.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(5)
            }
            job.join()
        }

        fun texts() = vm.transcriptItems.filterIsInstance<TextItem>().map { it.text }

        override suspend fun bulk(command: String) = ExecResult(0, "", "")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            return ExecResult(0, "", "")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            note(command)
            val hold = holdRead
            val release = releaseRead
            if (hold != null && release != null) {
                hold.complete(Unit)
                release.await()
            }
            if (failRead) throw java.io.IOException("reader failed")
            return ExecResult(0, if (readOk) readJson(lines.single()) else """{"ok":false,"why":"no log"}""", "")
        }

        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int {
            note(command)
            if (blockFollow) suspendCancellableCoroutine<Unit> { }
            lines.forEachIndexed { index, text ->
                if (index == 1) during()
                onLine(readJson(text))
            }
            return 0
        }

        private fun note(command: String) {
            commands += command
            if (!ranDuring && !command.contains("__follow__")) {
                ranDuring = true
                during()
            }
        }

        private fun readJson(text: String) =
            """{"ok":true,"cur":{"off":1},"reset":false,"items":[{"k":"$text","t":"text","text":"$text"}]}"""

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }
}
