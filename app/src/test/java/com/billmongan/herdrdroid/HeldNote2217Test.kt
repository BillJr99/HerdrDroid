package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * hd2217-chat-queued: a message the app is holding (never typed into the pane)
 * reads "Waiting to send: <reason>." in the chat, not the queued-in-agent label.
 */
@RunWith(AndroidJUnit4::class)
class HeldNote2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val a = Server(id = "fixture-a", name = "FixtureA", host = "[IP_ADDRESS]", port = 1, user = "fixa", herdrPath = "/fixture/herdr")
    private val b = Server(id = "fixture-b", name = "FixtureB", host = "[IP_ADDRESS]", port = 2, user = "fixb", herdrPath = "/fixture/herdr")
    private val codex = Pane("w1:p1", "w1:t1", "w1", "codex", Status.IDLE, "Codex · 1", "/fixture", scrollOffset = 0, terminalId = "t1")

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun on(server: Server) {
        state(vm, "current", server)
        state(vm, "panes", listOf(codex))
    }

    @Test fun heldWaitingSendShowsItsReason() {
        val now = System.currentTimeMillis()
        state(vm, "pendingSends", listOf(
            AppViewModel.PendingSend(1, codex.id, "held text", now, 0, held = "a question is open in it; answer it first", waiting = true, serverId = a.id),
        ))
        on(a)
        assertEquals("Waiting to send: a question is open in it; answer it first.", vm.heldNoteFor(codex.id))
    }

    @Test fun typedSendKeepsTheQueuedLabel() {
        val now = System.currentTimeMillis()
        state(vm, "pendingSends", listOf(
            AppViewModel.PendingSend(1, codex.id, "on its way", now, 0, serverId = a.id),
        ))
        on(a)
        assertNull(vm.heldNoteFor(codex.id))
    }

    @Test fun oldestHeldReasonWins() {
        val now = System.currentTimeMillis()
        state(vm, "pendingSends", listOf(
            AppViewModel.PendingSend(1, codex.id, "first held", now - 2_000, 0, held = "held reason one", waiting = true, serverId = a.id),
            AppViewModel.PendingSend(2, codex.id, "second held", now - 1_000, 0, held = "held reason two", waiting = true, serverId = a.id),
        ))
        on(a)
        assertEquals("Waiting to send: held reason one.", vm.heldNoteFor(codex.id))
    }

    @Test fun heldSendForAnotherPaneOrServerIsNotShown() {
        val now = System.currentTimeMillis()
        state(vm, "pendingSends", listOf(
            AppViewModel.PendingSend(1, "w1:p2", "other pane", now, 0, held = "other pane reason", waiting = true, serverId = a.id),
            AppViewModel.PendingSend(2, codex.id, "other server", now, 0, held = "other server reason", waiting = true, serverId = b.id),
        ))
        on(a)
        assertNull(vm.heldNoteFor(codex.id))
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }
}
