package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UpdatePhase
import com.billmongan.herdrdroid.herdr.UpdateRun
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertOptionsSig
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.notify.AppBus
import com.billmongan.herdrdroid.notify.NotifyAction
import com.billmongan.herdrdroid.questions.GatewayPromptKey
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.questions.HermesPromptOpenTokens
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * hd231-lows-from-230, AppViewModel area: the other-server watcher starts with no server open,
 * a submitted warning clears when currentness lapses, a failed chat eviction lifts its fence,
 * notification answers survive an uncaught failure, startup stops at the user's tap, an update
 * follow re-guards between its two reads, a moved folder keeps the Hermes guess, a failed
 * connect keeps the one-use prompt token, and a superseded lost-Enter watch is joined.
 */
@RunWith(AndroidJUnit4::class)
class AppViewModelLows231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-g", name = "FixtureG", host = "127.0.0.1", port = 1, user = "fixg", herdrPath = "/fixture/herdr")

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** hd230-18: toggling Watch others on with no server open still starts the fleet. */
    @Test fun watchOthersStartsFleetWithNoServerOpen() {
        assertNull(vm.fleet)
        vm.changeWatchOthers(true)
        assertNotNull("the fleet must start even with no server open", vm.fleet)
        vm.changeWatchOthers(false)
        assertNull(vm.fleet)
    }

    /** hd230-20: a warning action that went through clears the card when currentness lapses. */
    @Test fun submittedWarningClearsWhenCurrentnessLapses() {
        val fake = LowsFake2("idle", agent = "grok")
        open(fake)
        val target = AppViewModel.CardTarget(fake.client, checkNotNull(fake.connection), "fixture-g", vm.paneVisit, fake.pane)
        val review = AppViewModel.PaneWarningReview("w1:p1",
            listOf(AppViewModel.PaneWarningDetail("do the thing", canDiagnose = false, canSubmitAction = true)))
        state("warningReview", reviewed(target, review))
        vm.runPaneWarningAction("w1:p1", "do the thing", {}) { _, _ ->
            fake.connection = Any()
            true
        }
        pumpUntil("the warning flow never finished") { warningJob()?.isCompleted == true }
        assertNull("the card must clear once the action went through", warningReviewValue())
    }

    /** hd230-22: a failed persisted-chat eviction still lifts its fence. */
    @Test fun failedChatEvictionLiftsTheFence() {
        val dir = java.nio.file.Files.createTempDirectory("lows-chat").toFile()
        try {
            val store = ChatStore(dir, { it }, { it })
            assertTrue(store.save("srv", "p", CachedChat(emptyList(), "", false, null)))
            assertTrue("the test needs an undeletable file", dir.setWritable(false))
            vm.chatStoreForTest = store
            vm.saveLaneForTest = Dispatchers.Main.immediate
            clearPersistedChat("srv", "p")
            pump(2)
            assertTrue("the fence must lift when the eviction fails", evicting().isEmpty())
        } finally {
            vm.chatStoreForTest = null
            vm.saveLaneForTest = null
            dir.setWritable(true)
            dir.deleteRecursively()
        }
    }

    /** hd230-36: answers keep flowing after one uncaught notification failure. */
    @Test fun answersSurviveAnUncaughtFailure() {
        val screen = "Which file should I edit?"
        val fake = LowsFake2(screen, agent = "claude", poisonVisibleOnce = true)
        open(fake)
        val p = checkNotNull(detectPrompt(screen, true, "claude"))
        fun action() = NotifyAction("fixture-g", "w1:p1", "yes; ls", true, p.question, agent = "claude",
            isReply = true, options = alertOptionsSig(p.choices), identity = alertIdentity(p))
        assertTrue(AppBus.emit(vm.bindFixtureAlert(action(), fake.client)))
        pump(2)
        assertTrue(AppBus.emit(vm.bindFixtureAlert(action(), fake.client)))
        pump(3)
        assertEquals("the second answer must still go out: ${fake.sendTexts}", listOf("'send-text' 'w1:p1' 'yes; ls'"), fake.sendTexts.toList())
    }

    /** hd230-38: Servers' tap stops the startup attempts. */
    @Test fun startupStopsWhenTheUserCancels() {
        fun silent(id: String, port: Int) = Server(id = id, name = id.uppercase(), host = "127.0.0.1", port = port,
            user = "u", herdrPath = "h", fingerprint = "SHA256:$id", passwordCipher = id)
        state("servers", listOf(silent("s1", 1), silent("s2", 2)))
        vm.prefs.lastAgent = "s1|p1"
        vm.autoOpen()
        vm.cancelStarting()
        pump(6)
        assertEquals("the startup loop must stop at the user's tap", 1, field("connectRun").getInt(vm))
    }

    /** hd230-40: an occupant change between guard and viewport fails the follow on the new terminal. */
    @Test fun followUsesReguardedMetadata() {
        val fake = LowsFake2("plain pane text\n", agent = "claude", terminalFlip = true)
        open(fake)
        val now = System.currentTimeMillis()
        val run = UpdateRun("fixture-g", "w1:p1", "t1", "claude", "Claude", "1", "2", UpdatePhase.UPDATING, now, now)
        state("updateRuns", mapOf(("fixture-g" to "w1:p1") to run))
        followUpdate(fake.client, checkNotNull(fake.connection), "fixture-g" to "w1:p1")
        pump(4)
        assertEquals(UpdatePhase.FAILED, vm.updateRuns["fixture-g" to "w1:p1"]?.phase)
    }

    /** hd230-42: a folder move alone keeps the Hermes pending-session guess. */
    @Test fun movedFolderKeepsTheHermesGuess() {
        val fake = LowsFake2("idle", agent = "hermes", cwd = "/after", sessionId = "S")
        open(fake)
        // HermesResumeWait is private; build it the way the resume path does.
        val cls = AppViewModel::class.java.declaredClasses.first { it.simpleName == "HermesResumeWait" }
        val wait = cls.declaredConstructors.single().apply { isAccessible = true }.newInstance("R", "S",
            Occupant("w1:p1", "w1:t1", "w", "hermes", "/before", "t1", "S"),
            checkNotNull(fake.connection), vm.hermesResumeClock())
        state("hermesResumeWait", mapOf("fixture-g|w1:p1" to wait))
        assertEquals("R", vm.hermesPendingSession("w1:p1"))
    }

    /** hd230-44: a connect that never lands keeps the one-use prompt token. */
    @Test fun failedConnectKeepsThePromptToken() {
        val fake = LowsFake2("idle", agent = "claude")
        open(fake)
        state("link", Link.OFFLINE)
        val tokens = field("hermesPromptOpenTokens").get(vm) as HermesPromptOpenTokens
        val key = tokens.issue(HermesPromptCard("fixture-g", GatewayPromptKey("sess", "prm", 1L),
            HermesSession("sess", "t", "p", 0.0, "app", false, null), approval = false, since = 0L))
        vm.openHermesPromptFromNotification(key)
        pump(14)
        assertTrue("the question must be reported unavailable", vm.notice.orEmpty().contains("no longer available"))
        assertTrue("a failed connect must not consume the one-use token", tokens.recognized(key))
    }

    /** hd230-76: a superseded lost-Enter watch is joined: the new one presses instead of abandoning. */
    @Test fun supersededLostEnterWatchIsJoined() {
        val text = "please run the tests"
        val empty = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")).readText()
        val full = empty.lines().joinToString("\n") { if (it == "❯") "❯ $text" else it }
        val fake = LowsFake2(full, agent = "claude", gateSends = true)
        open(fake)
        val at = System.currentTimeMillis()
        state("pendingSends", listOf(
            AppViewModel.PendingSend(11L, "w1:p1", text, at, 0),
            AppViewModel.PendingSend(22L, "w1:p1", text, at, 0)))
        watchLostEnter("fixture-g", fake.pane, 11L, text, fake.client)
        pumpUntil("the first watch never reached its press") { laneHeld() }
        watchLostEnter("fixture-g", fake.pane, 22L, text, fake.client)
        pump(4)
        fake.releaseSends()
        pump(16)
        assertEquals("the superseding watch must press, not abandon", 2, fake.enters)
    }

    // ---- harness -------------------------------------------------------------------------------

    private fun open(fake: LowsFake2) {
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(fake.pane))
        vm.screen = Screen.Agent(fake.pane.id)
    }

    private fun pump(seconds: Int) {
        repeat(seconds * 4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250)); Thread.sleep(15) }
    }

    private fun pumpUntil(message: String, done: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            looper.idleFor(Duration.ofMillis(250))
            Thread.sleep(15)
        }
        assertTrue(message, done())
    }

    private fun field(name: String) = vm.javaClass.getDeclaredField(name).also { it.isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    @Suppress("UNCHECKED_CAST")
    private fun warningReviewValue(): Any? = (field("warningReview\$delegate").get(vm) as MutableState<Any?>).value

    private fun warningJob(): Job? = field("warningPanelRead").get(vm) as Job?

    private fun reviewed(target: AppViewModel.CardTarget, review: AppViewModel.PaneWarningReview): Any {
        val cls = AppViewModel::class.java.declaredClasses.first { it.simpleName == "ReviewedWarnings" }
        return cls.declaredConstructors.single().apply { isAccessible = true }.newInstance(target, review)
    }

    private fun clearPersistedChat(serverId: String, paneId: String) {
        val m = AppViewModel::class.java.getDeclaredMethod("clearPersistedChat",
            String::class.java, String::class.java, java.lang.Boolean.TYPE).also { it.isAccessible = true }
        m.invoke(vm, serverId, paneId, true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun evicting(): Map<*, *> = field("chatDiskEvicting").get(vm) as Map<*, *>

    private fun followUpdate(h: Herdr, connection: Any, key: Pair<String, String>) {
        val m = AppViewModel::class.java.getDeclaredMethod("followUpdate",
            Herdr::class.java, Any::class.java, Pair::class.java).also { it.isAccessible = true }
        m.invoke(vm, h, connection, key)
    }

    private fun watchLostEnter(server: String, pane: Pane, pendingId: Long, text: String, h: Herdr) {
        val m = AppViewModel::class.java.getDeclaredMethod("watchLostEnter", String::class.java,
            Pane::class.java, java.lang.Long.TYPE, String::class.java, Herdr::class.java).also { it.isAccessible = true }
        m.invoke(vm, server, pane, pendingId, text, h)
    }

    private fun laneHeld(): Boolean {
        @Suppress("UNCHECKED_CAST")
        val lanes = (field("draftActions\$delegate").get(vm) as MutableState<Map<Pair<String, String>, String>>).value
        return lanes.containsKey("fixture-g" to "w1:p1")
    }

    private class LowsFake2(
        @Volatile var screen: String,
        val agent: String = "grok",
        val cwd: String = "/fixture",
        val sessionId: String? = null,
        val terminalId: String = "t1",
        val throwOnRecent: Boolean = false,
        val poisonVisibleOnce: Boolean = false,
        val gateSends: Boolean = false,
        val terminalFlip: Boolean = false,
    ) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        val pane = Pane("w1:p1", "w1:t1", "w1", agent, Status.IDLE, "", cwd, scrollOffset = 0, terminalId = terminalId, sessionId = sessionId)
        @Volatile var enters = 0
        @Volatile var paneGets = 0
        private var poisonLeft = if (poisonVisibleOnce) 1 else 0
        private val sendGate = Mutex(locked = true)
        val sendTexts = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun releaseSends() = sendGate.unlock()

        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)

        private fun paneJson(): String {
            val terminal = if (terminalFlip && paneGets % 2 == 0) "t2" else terminalId
            return "{\"pane_id\":\"w1:p1\",\"workspace_id\":\"w1\",\"tab_id\":\"w1:t1\",\"agent\":\"$agent\"," +
                "\"agent_status\":\"idle\",\"cwd\":\"$cwd\",\"terminal_id\":\"$terminal\",\"scroll\":{\"offset_from_bottom\":0}}"
        }

        private suspend fun answer(command: String): ExecResult {
            if ("boot_id" in command) return ok("")
            if ("'pane' 'list'" in command) {
                val p = paneJson()
                return ok("{\"result\":{\"panes\":[$p]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[{\"tab_id\":\"w1:t1\",\"label\":\"x\"}]}}")
            }
            if ("'pane' 'get' 'w1:p1'" in command) {
                paneGets++
                return ok("{\"result\":{\"pane\":${paneJson()}}}")
            }
            if ("'--source' 'recent'" in command) {
                if (throwOnRecent) throw CancellationException("lows-test cancelled read")
                val n = Regex("'--lines' '(\\d+)'").find(command)?.groupValues?.get(1)?.toInt() ?: 200
                return ok(screen.lines().takeLast(n).joinToString("\n"))
            }
            if ("'--source' 'visible'" in command) {
                if (poisonLeft > 0) {
                    poisonLeft--
                    throw CancellationException("lows-test poisoned viewport read")
                }
                return ok(screen)
            }
            if ("hashlib" in command && "'w1:p1'" in command)
                return if (Regex("[0-9a-f]{64}").containsMatchIn(command)) {
                    ok("sent")
                } else ok(JSONObject().put("occupant", "occ").put("visible", screen).toString())
            if ("'send-keys'" in command) {
                if (gateSends) withContext(NonCancellable) { sendGate.lock(); sendGate.unlock() }
                if ("'enter'" in command) enters++
                return ok("$OCCUPANT_PASSED_MARK\n")
            }
            runAlertFixtureGuard(command, "w1:p1", paneJson(), screen, ::sendPart)?.let { return it }
            if ("'send-text'" in command) return sendPart(command)
            if ("'agent' 'prompt'" in command) return ok("")
            return ExecResult(1, "", "not in the fake: $command")
        }

        private fun sendPart(command: String): ExecResult {
            if ("'send-text'" in command) sendTexts += command.substringAfter("'pane' ")
            return ok("")
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }
}
