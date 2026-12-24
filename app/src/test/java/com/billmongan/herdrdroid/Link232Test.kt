package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PendingPane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2, slice "link": switching servers, typed answers and Stop through drops and restarts, muse's returned message. */
@RunWith(AndroidJUnit4::class)
class Link232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val seal = DraftSeal.seal
    private val open = DraftSeal.open
    private val vm by lazy { AppViewModel(app) }
    private val here = Server(id = "here232", name = "Here", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val locked = Server(id = "locked232", name = "Locked", host = "127.0.0.1", port = 2, user = "fix", herdrPath = "/fixture/herdr")
    private val claude = Pane("p1", "t", "w1", "claude", Status.WORKING, "Claude", "/fixture", terminalId = "t1")

    @Before fun plainSeal() { DraftSeal.seal = { it.reversedArray() }; DraftSeal.open = { it.reversedArray() } }
    @After fun close() {
        vm.clearForTest(); idle()
        DraftSeal.seal = seal; DraftSeal.open = open
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!done()) { assertTrue("timed out: $what, screen ${vm.screen}, error ${vm.error}", System.nanoTime() < end); idle(10); Thread.sleep(5) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    @Test fun theMachineMenuKeepsTheOpenServerWhileTheOtherSignsIn() {
        vm.saveServer(locked)
        state("current", here); state("panes", listOf(claude))
        vm.screen = Screen.Tabs
        vm.switchServer(locked)
        assertEquals("the server in use stays", here.id, vm.current?.id)
        assertEquals(Screen.Servers, vm.screen)
        assertEquals("its sign-in is open", locked.id, vm.needPasswordFor?.id)
        vm.leaveServers()
        assertNotEquals("Back returns to the open server", Screen.Servers, vm.screen)
    }

    @Test fun aPendingPaneBelongsToItsServerOnly() {
        val wanted = PendingPane("a", "w1:p1")
        assertNull("the same pane id on another server is another pane", PendingPane.on("b", wanted, null))
        assertEquals("w1:p1", PendingPane.on("a", null, wanted))
        assertEquals("w1:p2", PendingPane.on("b", wanted, PendingPane("b", "w1:p2")))
    }

    @Test fun aPaneTappedBeforeSignInOpensOnlyOnItsOwnServer() = SlowHerdr(1).use { far ->
        SlowHerdr(1).use { other ->
            val second = other.server.copy(id = "other232")
            vm.saveServer(far.server); vm.saveServer(second)
            vm.openFromNotification(far.server.id, "w1:p5")
            assertEquals(Screen.Servers, vm.screen)
            vm.connect(second, "fixture", remember = false)
            until("the other server") { vm.current?.id == second.id && vm.panes.size == 10 }
            assertEquals("not on another server", Screen.Tabs, vm.screen)
            vm.connect(far.server, "fixture", remember = false)
            until("the tapped pane") { (vm.screen as? Screen.Agent)?.paneId == "w1:p5" }
        }
    }

    @Test fun aServerThatDoesNotAnswerLeavesYouOnWaitingOnYou() = SlowHerdr(1).use { far ->
        // Nothing listens there, so the sign-in fails. SIMULATION: the saved passwords open without a Keystore.
        val dead = locked.copy(id = "dead232", port = 1, passwordCipher = "x")
        val back = far.server.copy(passwordCipher = "x")
        vm.openPassword = { "fixture" }
        vm.saveServer(back); vm.saveServer(dead)
        vm.connect(back, "fixture", remember = false)
        until("open") { vm.current != null && vm.panes.size == 10 }
        vm.screen = Screen.Questions
        vm.switchTo(dead.id, "w9:p9")
        until("back") { vm.current?.id == far.server.id && !vm.connecting && vm.error?.startsWith("Locked didn't answer") == true }
        assertEquals(far.server.id, vm.current?.id)
        assertEquals("not another agent's chat", Screen.Questions, vm.screen)
    }

    @Test fun theStopNoteStaysUntilTheLinkIsBack() {
        state("current", here); state("panes", listOf(claude))
        vm.screen = Screen.Agent(claude.id)
        vm.linkTo(Link.RECONNECTING, "test")
        vm.stopPane(claude)
        idle(60_000)
        assertEquals("Not stopped: Claude isn't connected just now.", vm.sendNoticeFor(claude.id))
        vm.linkTo(Link.CONNECTED, "test")
        assertNull(vm.sendNoticeFor(claude.id))
    }
}
