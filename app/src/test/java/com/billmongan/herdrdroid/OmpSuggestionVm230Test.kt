package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** 2.3.0: a chat message to an Oh My Pi pane that shows its own suggestion goes; one to a pane with a draft waits. */
@RunWith(AndroidJUnit4::class)
class OmpSuggestionVm230Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun fixture(rig: OmpBoxRig, test: (AppViewModel) -> Unit) = rig.use {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
        val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = rig.path)
        field("herdr").set(vm, rig.client)
        state("servers", listOf(server)); state("current", server); state("link", Link.CONNECTED)
        state("panes", listOf(rig.pane()))
        field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
        field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
        vm.screen = Screen.Agent("w1:p1")
        try { test(vm) } finally {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun until(done: () -> Boolean) {
        val deadline = System.nanoTime() + 30_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(5)
        }
    }

    @Test fun aChatMessageGoesOverTheSuggestion() {
        val rig = OmpBoxRig()
        fixture(rig) { vm ->
            vm.sendMessage(checkNotNull(vm.pane("w1:p1")), "hello there")
            until { rig.submitted.isNotEmpty() }
            assertEquals(listOf("hello there"), rig.submitted)
        }
    }

    @Test fun aMessageHeldForADraftGoesOnceOnlyTheSuggestionIsLeft() {
        val rig = OmpBoxRig(typed = "a real draft", grey = true)
        fixture(rig) { vm ->
            vm.sendMessage(checkNotNull(vm.pane("w1:p1")), "hello there")
            until { vm.pendingSends.any { it.waiting } }
            assertTrue(vm.isPaneDraftHold(vm.pendingSends.single().held))
            assertEquals("a real draft", rig.typed)
            assertTrue(rig.submitted.isEmpty())
            rig.set("typed", "")
            until { rig.submitted.isNotEmpty() }
            assertEquals(listOf("hello there"), rig.submitted)
        }
    }

    @Test fun aHeldMessageSaysThatTheAppsLetterMayStillBeInTheBox() {
        val rig = OmpBoxRig()
        rig.set("stuck", "1")
        fixture(rig) { vm ->
            vm.sendMessage(checkNotNull(vm.pane("w1:p1")), "hello there")
            until { vm.pendingSends.any { it.waiting && vm.isPaneDraftHold(it.held) } }
            val why = vm.pendingSends.single().held.orEmpty()
            assertTrue(why, "may still be in the box" in why)
            assertTrue("the draft card still offers to clear it", vm.isPaneDraftHold(why))
            assertTrue(rig.submitted.isEmpty())
        }
    }
}
