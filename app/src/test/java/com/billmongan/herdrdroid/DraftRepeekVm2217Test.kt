package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17 (hd2217-codex-false-draft, L1): refreshPanes re-peeks every pane that lost its Draft flag
 * on a status transition regardless of its new status, keeping real drafts and clearing empty boxes.
 */
@RunWith(AndroidJUnit4::class)
class DraftRepeekVm2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-c", name = "FixtureC", host = "127.0.0.1", port = 1, user = "fixc", herdrPath = "/fixture/herdr")

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun refreshPanesRepeeksDroppedDraftEvenWhenPaneBecomesWorkingAndClearsEmptyBox() {
        val fake = Fake()
        field("herdr").set(vm, fake.client)
        state("current", server)
        field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
        field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)

        // Initial poll: p1 is IDLE with a recorded Draft flag.
        fake.paneStatus = "idle"
        vm.viewModelScope.launch { runCatching { vm.refreshPanes() } }
        shadowOf(Looper.getMainLooper()).idle()
        vm.paneDrafts = setOf("p1")
        vm.serverPaneDrafts = mapOf(server.id to setOf("p1"))
        val previewsBefore = fake.previewCalls

        // Status transitions IDLE -> WORKING: p1 drops its Draft flag and is immediately re-peeked
        // even though its new status is WORKING. When the styled preview still shows typed text, the flag returns.
        val e = "\u001B"
        fake.paneStatus = "working"
        fake.previewScreen = "• Working\n\n$e[0m› follow-up draft$e[0m\n\n  GPT-6.2-Sol default · ~/work\n  ← for agents · ? for shortcuts\n"
        vm.viewModelScope.launch { runCatching { vm.refreshPanes() } }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("dropped draft pane must be re-peeked even when WORKING", fake.previewCalls > previewsBefore)
        assertTrue("genuine draft from re-peek must be preserved", "p1" in vm.paneDrafts)
        assertEquals(setOf("p1"), vm.serverPaneDrafts[server.id])

        // Next transition WORKING -> IDLE with a faint placeholder box: dropped and re-peeked,
        // and the empty box stays cleared (no stale Draft).
        val previewsBeforeIdle = fake.previewCalls
        fake.paneStatus = "idle"
        fake.previewScreen = "• Done\n\n$e[0m› $e[2mAsk Codex to do anything$e[0m\n\n  GPT-6.2-Sol default · ~/work\n  ← for agents · ? for shortcuts\n"
        vm.viewModelScope.launch { runCatching { vm.refreshPanes() } }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("transition back to IDLE must re-peek dropped flag", fake.previewCalls > previewsBeforeIdle)
        assertEquals(listOf("p1"), vm.panes.map { it.id })
        assertFalse("empty box after re-peek must stay cleared", "p1" in vm.paneDrafts)
        assertEquals(emptySet<String>(), vm.serverPaneDrafts[server.id])
    }

    @Test fun watchedServerColdStartKeepsSavedDraftUntilFirstPreviewResolves() {
        val peerServer = Server(
            id = "peer",
            name = "PeerBox",
            host = "127.0.0.2",
            port = 22,
            user = "peer",
            herdrPath = "/peer/herdr",
            fingerprint = "SHA256:peer",
            useKey = true,
            keyKind = "keystore",
        )
        val e = "\u001B"
        val peerFake = Fake().apply {
            paneStatus = "idle"
            previewScreen = "• Done\n\n$e[0m› $e[2mAsk Codex to do anything$e[0m\n\n  GPT-6.2-Sol default · ~/work\n  ← for agents · ? for shortcuts\n"
            // Call 1 is watched.panes()'s screenAskable peek; call 2 is checkServer()'s
            // post-guard watched.previews() after if (oldStatus.isNotEmpty()).
            gateOnPreviewCall = 2
            previewStarted = CompletableDeferred()
            previewGate = CompletableDeferred()
        }
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        val clientsField = fleet.javaClass.getDeclaredField("clients").apply { isAccessible = true }
        clientsField.set(fleet, mutableMapOf(peerServer.id to (peerFake.ssh to peerFake.client)))

        state("servers", listOf(peerServer))
        state("current", null)
        field("fleet").set(vm, fleet)
        // Cold start: no prior serverPanes entry for peerServer, only a saved Draft flag.
        assertTrue(vm.serverPanes[peerServer.id].isNullOrEmpty())
        vm.serverPaneDrafts = mapOf(peerServer.id to setOf("p1"))

        val job = vm.viewModelScope.launch { vm.checkServers() }
        try {
            drainUntil { peerFake.previewStarted!!.isCompleted || job.isCompleted }

            assertTrue("post-guard preview must be in flight", peerFake.previewStarted!!.isCompleted)
            assertEquals(2, peerFake.previewCalls)
            assertFalse("checkServers must stay suspended on preview", job.isCompleted)
            assertEquals(
                "cold-start watched server must keep saved draft until preview resolves",
                setOf("p1"),
                vm.serverPaneDrafts[peerServer.id],
            )

            peerFake.previewGate!!.complete(Unit)
            drainUntil { vm.serverPaneDrafts[peerServer.id] == emptySet<String>() }

            assertEquals(
                "empty composer from resolved preview must clear the saved draft",
                emptySet<String>(),
                vm.serverPaneDrafts[peerServer.id],
            )
        } finally {
            peerFake.previewGate?.complete(Unit)
            job.cancel()
        }
    }

    private fun drainUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!done()) Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private class Fake : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        var paneStatus = "idle"
        var previewScreen = "• Done\n\n› Ask Codex to do anything\n\n  ← for agents\n"
        var previewCalls = 0
        var gateOnPreviewCall = 0
        var previewStarted: CompletableDeferred<Unit>? = null
        var previewGate: CompletableDeferred<Unit>? = null

        override suspend fun bulk(command: String): ExecResult = when {
            "'pane' 'list'" in command -> ExecResult(
                0,
                """{"result":{"panes":[{"pane_id":"p1","workspace_id":"w1","tab_id":"t1","agent":"codex","agent_status":"$paneStatus","cwd":"/fixture","terminal_id":"term1","scroll":{"offset_from_bottom":0}}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"t1","label":"codex"}]}}""",
                "",
            )
            "@@herdrdroid@@" in command -> {
                previewCalls++
                if (previewCalls == gateOnPreviewCall) {
                    previewStarted?.complete(Unit)
                    previewGate?.await()
                }
                ExecResult(0, "@@herdrdroid@@p1\n$previewScreen", "")
            }
            else -> ExecResult(1, "", "not in the fake")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            ExecResult(1, "", "not in the fake")
    }
}
