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
import com.billmongan.herdrdroid.transcript.TextItem
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A Hermes log read follows the session the open chat is showing. Herdr catching up to that
 * session keeps the read. A read started on the previous session is dropped once /resume moves it.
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

    @Test fun aFollowThatNeverEndsIsCutOff() = fixture {
        blockFollow = true
        vm.transcriptFollowBoundMs = 1_000L
        assertFalse(vm.followTranscript("p1"))
        assertEquals(emptyList<String>(), texts())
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
        override val connection = Any()
        val commands = mutableListOf<String>()
        var lines = listOf("Kept")
        var during: () -> Unit = {}
        var blockFollow = false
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

        fun setPanes(sessionId: String) {
            state("panes", listOf(Pane("p1", "tab", "w1", "hermes", Status.IDLE, "", "/demo",
                sessionId = sessionId, scrollOffset = 0, terminalId = "terminal-a")))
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

        fun texts() = vm.transcriptItems.filterIsInstance<TextItem>().map { it.text }

        override suspend fun bulk(command: String) = error("Unexpected pane command")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) =
            error("Unexpected pane command")

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            note(command)
            return ExecResult(0, readJson(lines.single()), "")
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
        private fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }
}
