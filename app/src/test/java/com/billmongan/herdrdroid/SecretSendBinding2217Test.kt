package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SecretDrop
import com.billmongan.herdrdroid.herdr.SecretOutcome
import com.billmongan.herdrdroid.herdr.SecretTarget
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.secretNotice
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.17 (Grok review H1 + M1):
 * - H1: a secret path send must carry occupant binding all the way to the remote check and held retry,
 *   and must drop the path (never write to the replacement occupant and never restore into a draft).
 * - M1: Saved.sent / notices must not report a secret path as sent when held or refused.
 */
@RunWith(AndroidJUnit4::class)
class SecretSendBinding2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val fakeSecret = "fixture-not-a-secret-001".toByteArray()
    private val emptyScreen = "──\n❯ \n──"
    private val busyScreen = "──\n❯ typed draft\n──"

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun paneJson(
        id: String,
        agent: String,
        terminalId: String,
        sessionId: String = "sess-$terminalId",
        status: String = "idle",
    ): String = """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab-$id","agent":"$agent","agent_status":"$status","cwd":"/fixture","terminal_id":"$terminalId","agent_session":{"kind":"id","agent":"$agent","value":"$sessionId"},"scroll":{"offset_from_bottom":0}}"""

    private class FakeComputer(
        val paneId: String,
        var remotePane: String,
        var checkPane: String? = null,
        var screenText: String,
        var coreListJson: String = "",
    ) : Herdr.Commands {
        override val connection: Any = Any()
        val promptWrites = mutableListOf<String>()
        val hcWrites = mutableListOf<String>()
        var occupantChecks = 0
        var occupantRefused = 0
        var failWrites = false
        var failCheckExit = 0
        var duringRead: (() -> Unit)? = null

        private fun paneJsonForCheck(): String = checkPane ?: remotePane

        override suspend fun bulk(command: String): ExecResult = ExecResult(
            0,
            """{"result":{"panes":[$remotePane]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}
            """.trimMargin(),
            "",
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val checkMatch = Regex("""(?s)'([^']+)' '([0-9a-f]{64})' '-'.*\) && (.*)$""").find(command)
                ?.takeIf { "herdrdroid-check" in command }
            if (checkMatch != null) {
                occupantChecks++
                if (failCheckExit != 0) return ExecResult(failCheckExit, "", "check refused")
                val want = checkMatch.groupValues[2]
                val now = cardOccupantDigest(JSONObject(paneJsonForCheck()))
                if (now != want) {
                    occupantRefused++
                    return ExecResult(OCCUPANT_CHANGED_EXIT, "$OCCUPANT_REFUSED_MARK\n", "")
                }
                var out = ""
                var last = ExecResult(0, "", "")
                for (part in checkMatch.groupValues[3].split(" && ")) {
                    if (part.startsWith("echo ")) {
                        out += part.removePrefix("echo ") + "\n"
                        continue
                    }
                    last = direct(part)
                    if (last.exit != 0) break
                }
                return last.copy(out = out + last.out)
            }
            return direct(command)
        }

        private fun direct(command: String): ExecResult = when {
            command.endsWith("'pane' 'get' '$paneId'") -> ExecResult(0, """{"result":{"pane":$remotePane}}""", "")
            command.contains("'/fixture/hc' 'ls' '--json'") -> ExecResult(0, coreListJson, "")
            command.contains("'/fixture/hc' 'read' '$paneId'") -> {
                duringRead?.also { duringRead = null }?.invoke()
                ExecResult(0, screenText, "")
            }
            command.contains("'/fixture/hc' 'send'") -> {
                if (failWrites) ExecResult(1, "", "fixture refused hc write")
                else {
                    hcWrites += command
                    ExecResult(0, "", "")
                }
            }
            command.contains("'pane' 'read' '$paneId'") -> {
                duringRead?.also { duringRead = null }?.invoke()
                ExecResult(0, screenText, "")
            }
            command.contains("'agent' 'prompt' '$paneId' ") ||
                command.contains("'pane' 'run' '$paneId' ") ||
                command.contains("'pane' 'send-text' '$paneId' ") -> {
                if (failWrites) ExecResult(1, "", "fixture refused write")
                else {
                    promptWrites += command
                    ExecResult(0, "", "")
                }
            }
            else -> ExecResult(0, "", "")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if (".herdrdroid/secrets" !in command) return ExecResult(0, "", "")
            val name = Regex("chmod 600 [^ ]*secrets'/'([^']+)'").find(command)!!.groupValues[1]
            return ExecResult(
                0,
                "${SecretDrop.MARKER}\n/home/fixture/.herdrdroid/secrets/$name\n${input.size}\n${sha256Hex(input)}\n600\n700\n",
                "",
            )
        }
    }

    private fun setUp(
        pc: FakeComputer,
        listedPane: Pane,
        backend: Backend = Backend.TUI,
        hcPath: String? = null,
    ): AppViewModel {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "fixture-srv", name = "Fixture", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name: String) = field("$name\$delegate").get(vm) as MutableState<T>
        field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", backend, hcPath, pc))
        state<Server?>("current").value = server
        state<Link>("link").value = Link.CONNECTED
        state<List<Pane>>("panes").value = listOf(listedPane)
        field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
        field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
        field("readers").set(vm, emptySet<String>())
        vm.holdReconnectForTest()
        vm.openPane(listedPane.id)
        shadowOf(Looper.getMainLooper()).idle()
        return vm
    }

    @Suppress("UNCHECKED_CAST")
    private fun setPanes(vm: AppViewModel, list: List<Pane>) {
        (AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Pane>>).value = list
    }

    private fun relink(vm: AppViewModel) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>).value = Link.CONNECTED
    }

    private fun drainUntil(timeoutMs: Long = 5_000L, done: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (done()) return
            Thread.sleep(2)
        } while (System.nanoTime() < deadline)
        fail("condition not met within ${timeoutMs}ms")
    }

    private fun launchSecretSend(vm: AppViewModel, target: SecretTarget): () -> SecretOutcome? {
        var outcome: SecretOutcome? = null
        relink(vm)
        vm.viewModelScope.launch {
            outcome = vm.secretSender.send(target, "fixture", true, fakeSecret.copyOf())
        }
        return { outcome }
    }

    private fun triggerHermesRebindHold(vm: AppViewModel, pane: Pane) {
        val m = AppViewModel::class.java.getDeclaredMethod("rearmHermesRebindHold", String::class.java, String::class.java, Pane::class.java)
            .apply { isAccessible = true }
        m.invoke(vm, "fixture-srv|${pane.id}", pane.id, pane)
    }

    @After fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun h1_occupantChangeDuringScreenReadDropsSecretPathWithNoWriteAndNoDraft() {
        val initial = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val replacement = Pane("p1", "tab-p1", "w1", "codex", Status.IDLE, "", "/fixture", tabLabel = "codex", terminalId = "t-B", sessionId = "sess-B")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = emptyScreen)
        val vm = setUp(pc, initial)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", initial, pc.connection)
            pc.duringRead = {
                setPanes(vm, listOf(replacement))
                pc.remotePane = paneJson("p1", "codex", "t-B", "sess-B")
            }
            val result = launchSecretSend(vm, target)
            drainUntil { result() != null }
            val saved = result() as SecretOutcome.Saved
            assertFalse("must not report sent after occupant change", saved.sent)
            assertTrue("nothing written to replacement occupant: ${pc.promptWrites}", pc.promptWrites.isEmpty())
            assertEquals("secret path must never enter draft", "", vm.composerDraft("p1"))
            assertTrue("no pending send left behind", vm.pendingSends.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun h1_computerRefusesBoundSecretWriteWhenOccupantChangesAtWriteTime() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer(
            paneId = "p1",
            remotePane = paneJson("p1", "claude", "t-A", "sess-A"),
            checkPane = paneJson("p1", "codex", "t-B", "sess-B"),
            screenText = emptyScreen,
        )
        val vm = setUp(pc, claude)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection)
            val result = launchSecretSend(vm, target)
            drainUntil { result() != null }
            val saved = result() as SecretOutcome.Saved
            assertTrue("occupant check ran on the computer", pc.occupantChecks >= 1)
            assertTrue("occupant check refused the write", pc.occupantRefused >= 1)
            assertTrue("no prompt written after refusal: ${pc.promptWrites}", pc.promptWrites.isEmpty())
            assertFalse("must not report sent when refused", saved.sent)
            assertEquals("secret path must never enter draft", "", vm.composerDraft("p1"))
            assertTrue(vm.pendingSends.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    /**
     * 2.2.20: the app typed the path into a working Claude Code at once, but Claude Code keeps a queued message that
     * begins with "/" until its turn ends, as it does a command. The message must begin with words, so it is read in mid turn.
     */
    @Test fun aWorkingClaudeGetsThePathAtOnceInAMessageThatIsNotACommand() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.WORKING, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = emptyScreen)
        val vm = setUp(pc, claude)
        try {
            val result = launchSecretSend(vm, SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection))
            drainUntil { result() != null }
            val saved = result() as SecretOutcome.Saved
            assertTrue(secretNotice(saved), saved.sent)
            assertTrue("not in the app's queue", vm.queued.isEmpty())
            val write = pc.promptWrites.single()
            assertTrue(write, "'agent' 'prompt' 'p1' 'Secret file: ${saved.path}'" in write)
            assertEquals("", vm.composerDraft("p1"))
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun h1_heldRetryForNonHermesPaneDropsSecretPathOnOccupantChangeWithNoDraft() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val codex = Pane("p1", "tab-p1", "w1", "codex", Status.IDLE, "", "/fixture", tabLabel = "codex", terminalId = "t-B", sessionId = "sess-B")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = busyScreen)
        val vm = setUp(pc, claude)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection)
            relink(vm)
            assertTrue(vm.sendSecret(target, "fixture", fakeSecret.copyOf()))
            drainUntil { !vm.secretBusy }
            assertTrue(pc.promptWrites.isEmpty())
            assertFalse("held send must not report already sent: ${vm.notice}", vm.notice.orEmpty().contains("and sent to"))
            assertEquals(1, vm.pendingSends.size)

            setPanes(vm, listOf(codex))
            pc.remotePane = paneJson("p1", "codex", "t-B", "sess-B")
            pc.screenText = emptyScreen
            drainUntil(timeoutMs = 5_000L) { vm.pendingSends.isEmpty() }

            assertTrue("held retry must not type into replacement occupant: ${pc.promptWrites}", pc.promptWrites.isEmpty())
            assertEquals("secret path must never enter draft", "", vm.composerDraft("p1"))
            assertFalse(vm.notice.orEmpty().contains("and sent to"))
            assertFalse(vm.notice == QUEUED_OCCUPANT_CHANGED)
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun m1_syntheticHermesUnconfirmedRefusalDuringSendReportsNotSentWithNoDraft() {
        val hermes = Pane("w2:p9", "tab-w2:p9", "w1", "hermes", Status.IDLE, "", "/fixture", tabLabel = "hermes", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer("w2:p9", paneJson("w2:p9", "hermes", "t-A", "sess-A"), screenText = emptyScreen)
        val vm = setUp(pc, hermes)
        try {
            val target = SecretTarget("fixture-srv", "w2:p9", "Fixture", "Hermes", hermes, pc.connection)
            pc.duringRead = { triggerHermesRebindHold(vm, hermes) }
            val result = launchSecretSend(vm, target)
            drainUntil { result() != null }
            val saved = result() as SecretOutcome.Saved
            val text = secretNotice(saved)
            assertFalse("refused send must have sent=false", saved.sent)
            assertFalse("notice must not report sent: $text", text.contains("and sent to"))
            assertTrue("nothing written when refused: ${pc.promptWrites}", pc.promptWrites.isEmpty())
            assertEquals("", vm.composerDraft("w2:p9"))
            assertTrue(vm.pendingSends.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun m1_syntheticWriteRefusalReportsNotSentWithNoGhostPending() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = emptyScreen).apply {
            failCheckExit = 4
        }
        val vm = setUp(pc, claude)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection)
            val result = launchSecretSend(vm, target)
            drainUntil { result() != null }
            val saved = result() as SecretOutcome.Saved
            val text = secretNotice(saved)
            assertFalse("refused write must report sent=false", saved.sent)
            assertFalse("pre-write refusal must not claim uncertain", saved.uncertain)
            assertFalse("notice must not claim sent: $text", text.contains("and sent to"))
            assertTrue("expected refusal detail: $text", text.contains("the send was refused"))
            assertTrue(pc.promptWrites.isEmpty())
            assertEquals("", vm.composerDraft("p1"))
            assertTrue("no ghost pending send row left behind", vm.pendingSends.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun m1_postCheckWriteFailureReportsDeliveryUncertainNotSent() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = emptyScreen).apply {
            failWrites = true
        }
        val vm = setUp(pc, claude)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection)
            val result = launchSecretSend(vm, target)
            drainUntil { result() != null && vm.pendingSends.singleOrNull()?.undelivered == true }
            val saved = result() as SecretOutcome.Saved
            val text = secretNotice(saved)
            assertFalse("uncertain write must report sent=false", saved.sent)
            assertTrue("uncertain write must set uncertain=true", saved.uncertain)
            assertFalse("notice must not claim sent: $text", text.contains("and sent to"))
            assertFalse("uncertain write must not claim nothing was sent: $text", text.contains("Nothing went into any message"))
            assertFalse("uncertain write must not say was not sent: $text", text.contains("was not sent"))
            assertTrue("expected may have reached notice: $text", text.contains("may have reached"))
            assertTrue("expected uncertainty wording: $text", text.contains("could not be confirmed"))
            assertTrue(pc.promptWrites.isEmpty())
            assertEquals("", vm.composerDraft("p1"))
            assertTrue(vm.pendingSends.single().undelivered)
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun m1_heldRetryDeliveryUncertainUpdatesNoticeWithoutClaimingNotSent() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = busyScreen)
        val vm = setUp(pc, claude)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection)
            relink(vm)
            assertTrue(vm.sendSecret(target, "fixture", fakeSecret.copyOf()))
            drainUntil { !vm.secretBusy }
            assertTrue(vm.paneReceipts(claude).single().message.contains("Waiting to send"))

            pc.failWrites = true
            pc.screenText = emptyScreen
            drainUntil(timeoutMs = 5_000L) { vm.pendingSends.singleOrNull()?.undelivered == true }
            val text = vm.paneReceipts(claude).single().message
            assertFalse("uncertain held retry must not say sent: $text", text.contains("and sent to"))
            assertFalse("uncertain held retry must not claim nothing sent: $text", text.contains("Nothing went into any message"))
            assertFalse("uncertain held retry must not say was not sent: $text", text.contains("was not sent"))
            assertTrue("expected may have reached notice: $text", text.contains("may have reached"))
            assertTrue("expected uncertainty wording: $text", text.contains("could not be confirmed"))
            assertEquals("", vm.composerDraft("p1"))
        } finally {
            vm.clearForTest()
        }
    }

    private fun coreListJson(paneId: String, agent: String) =
        """{"terminals":[{"address":"$paneId","agent":"$agent","status":"idle","cwd":"/fixture","name":"$agent","title":""}]}"""

    @Test fun h1_coreSecretSendFailsClosedWhenOccupantCanChange() {
        val coreClaude = Pane("p1", "p1", "core", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude")
        val pc = FakeComputer("p1", "", screenText = emptyScreen, coreListJson = coreListJson("p1", "claude"))
        val vm = setUp(pc, coreClaude, backend = Backend.CORE, hcPath = "/fixture/hc")
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", coreClaude, pc.connection)
            pc.duringRead = {
                pc.coreListJson = coreListJson("p1", "codex")
            }
            val result = launchSecretSend(vm, target)
            drainUntil { result() != null }
            val saved = result() as SecretOutcome.Saved
            val text = secretNotice(saved)
            assertFalse("CORE secret send must fail closed with sent=false", saved.sent)
            assertFalse("CORE fail-closed refusal must not claim uncertain", saved.uncertain)
            assertTrue("CORE refusal should not execute hc send: ${pc.hcWrites}", pc.hcWrites.isEmpty())
            assertFalse("notice must not claim sent: $text", text.contains("and sent to"))
            assertEquals("", vm.composerDraft("p1"))
            assertTrue("no ghost pending send row left behind", vm.pendingSends.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun ordinaryCoreSendRemainsUnchanged() {
        val coreClaude = Pane("p1", "p1", "core", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude")
        val pc = FakeComputer("p1", "", screenText = emptyScreen, coreListJson = coreListJson("p1", "claude"))
        val vm = setUp(pc, coreClaude, backend = Backend.CORE, hcPath = "/fixture/hc")
        try {
            relink(vm)
            vm.sendMessage(coreClaude, "ordinary core fixture message")
            drainUntil { pc.hcWrites.size == 1 }
            assertTrue(pc.hcWrites[0], pc.hcWrites[0].contains("'/fixture/hc' 'send' 'p1' 'ordinary core fixture message'"))
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun m1_heldSecretSendUpdatesNoticeOnlyAfterGuardedRetryDelivers() {
        val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-A", sessionId = "sess-A")
        val pc = FakeComputer("p1", paneJson("p1", "claude", "t-A", "sess-A"), screenText = busyScreen)
        val vm = setUp(pc, claude)
        try {
            val target = SecretTarget("fixture-srv", "p1", "Fixture", "Claude", claude, pc.connection)
            relink(vm)
            assertTrue(vm.sendSecret(target, "fixture", fakeSecret.copyOf()))
            drainUntil { !vm.secretBusy }
            assertTrue(pc.promptWrites.isEmpty())
            val waiting = vm.paneReceipts(claude).single().message
            assertTrue(waiting, waiting.startsWith("Saved on Fixture as /home/fixture/.herdrdroid/secrets/"))
            assertFalse("waiting notice must not claim already sent: $waiting", waiting.contains("and sent to"))

            pc.screenText = emptyScreen
            drainUntil(timeoutMs = 5_000L) { pc.promptWrites.size == 1 && vm.paneReceipts(claude).single().message.contains(" and sent to ") }
            assertTrue("bound occupant check ran on retry", pc.occupantChecks >= 1)
            assertEquals(1, pc.promptWrites.size)
            assertEquals("", vm.composerDraft("p1"))
            val delivered = vm.paneReceipts(claude).single().message
            assertTrue(delivered, delivered.contains(" and sent to ") && delivered.endsWith("Only the path went in the message."))
        } finally {
            vm.clearForTest()
        }
    }
}
