package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.TmpTabKey
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.TmpOpenedRecord
import com.billmongan.herdrdroid.store.TmpOpenedStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Focused VM entry tests for [AppViewModel.sendToNewTmpPane]: exercises the real [TmpSendFlow],
 * [com.billmongan.herdrdroid.herdr.TmpOpener], [Herdr.panesOn], [AppViewModel.sendBoundOnce],
 * origin draft compare-clear, and restore-before-first-write [TmpOpenedStore] persistence over
 * a fake [Herdr.Commands] wire.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class TmpSendVm2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "srv-s5", name = "S5", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")
    private var vm: AppViewModel? = null

    @Before fun resetPrefs() {
        app.getSharedPreferences("app", Context.MODE_PRIVATE).edit().clear().commit()
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun tearDown() {
        vm?.clearForTest()
        vm = null
    }

    private class FakeWire(
        var openReply: suspend (String) -> ExecResult = {
            ExecResult(0, """{"ok":true,"state":"ready","label":"pi-tmp2","tab":"w2:t102","pane":"w2:p102"}""", "")
        },
        var statusReply: suspend (Int) -> ExecResult = {
            ExecResult(0, """{"ok":true,"tmp":[]}""", "")
        },
        var onPaneList: (() -> Unit)? = null,
        var panesJson: String = """{"result":{"panes":[{"pane_id":"w2:p102","tab_id":"w2:t102","workspace_id":"w2","agent":"pi","agent_status":"idle","cwd":"/fixture","terminal_id":"t102"}]}}""",
    ) : Herdr.Commands {
        override var connection: Any? = Any()
        var openCount = 0
        var statusCount = 0
        var paneListCount = 0
        var writeCount = 0
        val writes = mutableListOf<String>()

        override suspend fun bulk(command: String): ExecResult = ExecResult(0, panesJson, "")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if ("'pane' 'list'" in command) {
                paneListCount += 1
                onPaneList?.invoke()
                return ExecResult(0, panesJson, "")
            }
            if (command.endsWith("'pane' 'get' 'w2:p102'")) {
                val pane = org.json.JSONObject(panesJson).getJSONObject("result").getJSONArray("panes").getJSONObject(0)
                return ExecResult(0, """{"result":{"pane":$pane}}""", "")
            }
            if ("'pane' 'read'" in command || "capture-pane" in command || "recent" in command) {
                return ExecResult(0, "pi idle ready\n", "")
            }
            if (com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK in command) {
                writeCount += 1
                writes += command
                return ExecResult(0, "herdr-occupant-ok\n", "")
            }
            return ExecResult(0, "", "")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = when {
            "checkpoint.py" in command -> ExecResult(1, "", "") // 2.3.1: no checkpoint here
            " - probe" in command -> ExecResult(
                0,
                """{"ok":true,"launcher":true,"workspace":"w2","agents":[{"name":"pi","model_flag":true,"default_model":"m1"}],"tmp":[]}""",
                "",
            )
            " - status" in command -> {
                statusCount += 1
                statusReply(statusCount)
            }
            " - open" in command -> {
                openCount += 1
                openReply(command)
            }
            else -> {
                writeCount += 1
                writes += command + "|" + String(input)
                ExecResult(0, "herdr-occupant-ok\n", "")
            }
        }
    }

    private fun field(v: AppViewModel, name: String) =
        AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value
    }

    private fun vmWith(wire: FakeWire): AppViewModel = AppViewModel(app).also { v ->
        field(v, "herdr").set(
            v,
            Herdr(HerdrSsh("[IP_ADDRESS]", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, wire),
        )
        state(v, "current", server)
        state(v, "link", Link.CONNECTED)
        v.holdReconnectForTest()
        state(v, "panes", listOf(Pane("p1", "w2:t1", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1")))
        v.openPane("p1")
        v.setComposerDraft("p1", "please run the audit")
        vm = v
    }

    @Test fun sendToNewTmpPaneOpensOnceReadsFreshPanesSendsOnceClearsDraftAndPreservesPersistedOffers() = runBlocking {
        // Seed a pre-existing persisted record before VM construction: first write must restore first, not overwrite it.
        val store = TmpOpenedStore(app)
        store.save(
            listOf(
                TmpOpenedRecord(
                    serverId = "srv-prev", tabId = "w1:t1", label = "prev-tmp1",
                    paneId = "w1:p1", originPaneId = "p0", sentAtWallMs = 1_000L,
                ),
            ),
        )
        val wire = FakeWire()
        val v = vmWith(wire)
        val req = TmpSendRequest(
            serverId = server.id, originPaneId = "p1", text = "please run the audit",
            agent = "pi", owner = "bill", card = "hd2217",
        )

        val outcome = v.sendToNewTmpPane(req)
        assertTrue("expected Sent, got $outcome", outcome is TmpSendOutcome.Sent)
        val sent = outcome as TmpSendOutcome.Sent
        assertEquals("w2:p102", sent.target.id)
        assertTrue(sent.originDraftCleared)
        assertNotNull(sent.card)
        assertEquals("", v.composerDraft("p1"))
        assertEquals(1, wire.openCount)
        assertEquals(1, wire.paneListCount)
        assertEquals(1, wire.writeCount)

        val written = wire.writes.single()
        val herdr = field(v, "herdr").get(v) as Herdr
        val expectedDigest = com.billmongan.herdrdroid.herdr.cardOccupantDigest(
            org.json.JSONObject(wire.panesJson).getJSONObject("result").getJSONArray("panes").getJSONObject(0),
        )
        val expectedGuardPrefix = herdr.occupantCheckCommand("w2:p102", expectedDigest) +
            " && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && "
        assertTrue("write must embed exact prompt text: $written", written.contains("please run the audit"))
        assertTrue("write must begin with live occupant guard + marker: $written", written.startsWith(expectedGuardPrefix))

        val persisted = store.load()
        assertEquals(
            setOf("srv-prev" to "w1:t1", server.id to "w2:t102"),
            persisted.map { it.serverId to it.tabId }.toSet(),
        )
        assertNotNull(v.tmpOfferRegistry.cardFor(TmpTabKey(server.id, "w2:t102")))
        assertNotNull(v.tmpOfferRegistry.cardFor(TmpTabKey("srv-prev", "w1:t1")))
    }

    @Test fun sendToNewTmpPaneConflictingCachedOccupantRefusesWithZeroWrites() = runBlocking {
        val wire = FakeWire()
        val v = vmWith(wire)
        // Seed a conflicting cached occupant for w2:p102 (different terminalId): boundMoved must still refuse.
        state(
            v,
            "panes",
            listOf(
                Pane("p1", "w2:t1", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"),
                Pane("w2:p102", "w2:t102", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp2", terminalId = "t-OTHER"),
            ),
        )
        val req = TmpSendRequest(
            serverId = server.id, originPaneId = "p1", text = "please run the audit",
            agent = "pi", owner = "bill", card = "hd2217",
        )

        val outcome = v.sendToNewTmpPane(req)
        assertTrue("expected StaleTarget, got $outcome", outcome is TmpSendOutcome.StaleTarget)
        assertEquals(1, wire.openCount)
        assertEquals(1, wire.paneListCount)
        assertEquals(0, wire.writeCount)
        assertEquals("please run the audit", v.composerDraft("p1"))
        assertNull(v.tmpOfferRegistry.cardFor(TmpTabKey(server.id, "w2:t102")))
    }

    @Test fun sendToNewTmpPaneFoundRefusesWithoutReadWriteDraftClearOrRegistration() = runBlocking {
        val wire = FakeWire(
            openReply = { ExecResult(1, "", "connection reset") },
            statusReply = { call ->
                if (call == 1) ExecResult(0, """{"ok":true,"tmp":[]}""", "")
                else ExecResult(0, """{"ok":true,"tmp":[{"label":"pi-tmp2","tab":"w2:t102","owner":"bill","card":"hd2217","live":true}]}""", "")
            },
        )
        val v = vmWith(wire)
        val req = TmpSendRequest(
            serverId = server.id, originPaneId = "p1", text = "please run the audit",
            agent = "pi", owner = "bill", card = "hd2217",
        )

        val outcome = v.sendToNewTmpPane(req)
        assertTrue("expected NotReady(Found), got $outcome", outcome is TmpSendOutcome.NotReady && outcome.state is TmpOpenState.Found)
        assertEquals(1, wire.openCount)
        assertEquals(0, wire.paneListCount)
        assertEquals(0, wire.writeCount)
        assertEquals("please run the audit", v.composerDraft("p1"))
        assertNull(v.tmpOfferRegistry.cardFor(TmpTabKey(server.id, "w2:t102")))
    }

    @Test fun sendToNewTmpPaneStaleConnectionAfterOpenRefusesWithoutWriteAndPreservesDraft() = runBlocking {
        lateinit var wire: FakeWire
        wire = FakeWire(onPaneList = { wire.connection = Any() })
        val v = vmWith(wire)
        val req = TmpSendRequest(
            serverId = server.id, originPaneId = "p1", text = "please run the audit",
            agent = "pi", owner = "bill", card = "hd2217",
        )

        val outcome = v.sendToNewTmpPane(req)
        assertTrue("expected StaleOrigin, got $outcome", outcome is TmpSendOutcome.StaleOrigin)
        assertEquals(1, wire.openCount)
        assertEquals(1, wire.paneListCount)
        assertEquals(0, wire.writeCount)
        assertEquals("please run the audit", v.composerDraft("p1"))
        assertNull(v.tmpOfferRegistry.cardFor(TmpTabKey(server.id, "w2:t102")))
    }

    @Test fun sendToNewTmpPaneConcurrentCallReturnsBusyWithSingleOpen() = runBlocking {
        val openStarted = CompletableDeferred<Unit>()
        val releaseOpen = CompletableDeferred<Unit>()
        val wire = FakeWire(
            openReply = {
                openStarted.complete(Unit)
                releaseOpen.await()
                ExecResult(0, """{"ok":true,"state":"ready","label":"pi-tmp2","tab":"w2:t102","pane":"w2:p102"}""", "")
            },
        )
        val v = vmWith(wire)
        val req = TmpSendRequest(
            serverId = server.id, originPaneId = "p1", text = "please run the audit",
            agent = "pi", owner = "bill", card = "hd2217",
        )

        val first = async { v.sendToNewTmpPane(req) }
        openStarted.await()
        val second = v.sendToNewTmpPane(req)
        assertEquals(TmpSendOutcome.Busy, second)

        releaseOpen.complete(Unit)
        val firstOutcome = first.await()
        assertTrue("expected Sent, got $firstOutcome", firstOutcome is TmpSendOutcome.Sent)
        assertEquals(1, wire.openCount)
        assertEquals(1, wire.writeCount)
    }

    @Test fun sendToNewTmpPaneReplacedOriginDraftStillSendsButPreservesNewerDraft() = runBlocking {
        lateinit var v: AppViewModel
        val wire = FakeWire(onPaneList = { v.setComposerDraft("p1", "newer user draft") })
        v = vmWith(wire)
        val req = TmpSendRequest(
            serverId = server.id, originPaneId = "p1", text = "please run the audit",
            agent = "pi", owner = "bill", card = "hd2217",
        )

        val outcome = v.sendToNewTmpPane(req)
        assertTrue("expected Sent, got $outcome", outcome is TmpSendOutcome.Sent)
        val sent = outcome as TmpSendOutcome.Sent
        assertFalse(sent.originDraftCleared)
        assertNotNull(sent.card)
        assertEquals("newer user draft", v.composerDraft("p1"))
        assertEquals(1, wire.writeCount)
        assertNotNull(v.tmpOfferRegistry.cardFor(TmpTabKey(server.id, "w2:t102")))
    }
}
