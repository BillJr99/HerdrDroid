package com.billmongan.herdrdroid

import android.app.Application
import android.app.Service
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.notify.WatchService
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.sha256Fingerprint
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/** 2.2.32: "Keep connected in the background", against a real SSH server on this machine. */
@RunWith(AndroidJUnit4::class)
class KeepConnected2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val commands = CopyOnWriteArrayList<String>()
    /** While set, "true" gets no answer, as on a link that died without a word. */
    @Volatile private var silent = false
    private val hostKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val sshd: SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"; port = 0
        keyPairProvider = KeyPairProvider.wrap(hostKey)
        passwordAuthenticator = PasswordAuthenticator { user, _, _ -> user == "fixture" }
        commandFactory = CommandFactory { _, name ->
            object : Command {
                private lateinit var exit: ExitCallback
                private lateinit var input: InputStream
                override fun setInputStream(input: InputStream) { this.input = input }
                override fun setErrorStream(error: OutputStream) = Unit
                override fun setOutputStream(out: OutputStream) = Unit
                override fun setExitCallback(callback: ExitCallback) { exit = callback }
                override fun start(channel: ChannelSession, env: Environment) {
                    commands += name
                    // Python reads its script to the end first; a channel closed before that ends the SSH connection.
                    if ("sys.stdin" in name) thread(isDaemon = true) { runCatching { input.readBytes() }; exit.onExit(0) }
                    else if (!(silent && name == "true")) exit.onExit(0)
                }
                override fun destroy(channel: ChannelSession) = Unit
            }
        }
    }
    private lateinit var server: Server
    private lateinit var ssh: HerdrSsh
    private var service: ServiceController<WatchService>? = null

    @Before fun open() {
        sshd.start()
        val print = sha256Fingerprint(hostKey.public)
        server = Server(id = "fixture-keep", name = "Fixture", host = "127.0.0.1", port = sshd.port, user = "fixture",
            herdrPath = "herdr", fingerprint = print)
        ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, "fixture"), print, { null }, networkType = { "test" })
        runBlocking { ssh.openOnly() }
        state("locked", false)
        state("current", server)
        field("ssh").set(vm, ssh)
        field("herdr").set(vm, Herdr(ssh, "herdr", Backend.TUI))
        state("link", Link.CONNECTED)
        commands.clear()
    }

    @After fun close() {
        vm.clearForTest()
        ssh.close()
        service?.destroy()
        WatchService.running = false
        WatchService.timedOut = false
        shadowOf(Looper.getMainLooper()).idle()
        sshd.stop(true)
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun startService(): ServiceController<WatchService> =
        Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1).also { service = it }

    /** The switch on, with its service in the foreground state. */
    private fun keep() { vm.changeKeepConnected(true); startService(); assertTrue(WatchService.running) }

    private fun away(ms: Long) = field("backgroundAt").setLong(vm, System.currentTimeMillis() - ms)
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun until(what: String, step: Long = 50, done: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000L
        while (!done()) { assertTrue("timed out: $what", System.nanoTime() < end); idle(step); Thread.sleep(10) }
    }
    /** 2.2.33: the panes' screens are streamed behind too; that is a read, and nothing else may be sent. */
    private fun sent() = commands.filter { "__panes__" !in it }
    /** The app locks once the read of the screens that began before it has reached the computer; after that, nothing may. */
    private fun lockAway() {
        until("the read that began unlocked") { commands.any { "__panes__" in it } }
        state("locked", true)
        commands.clear()
    }
    private fun checks() = commands.count { it == "true" }
    private fun reconnects() = commands.count { "--version" in it }

    @Test fun theSwitchFollowsWatchingUntilItIsChosen() {
        val prefs = AppPrefs(app)
        assertFalse(prefs.keepConnected)
        prefs.watching = true
        assertTrue(prefs.keepConnected)
        prefs.keepConnected = false
        assertFalse(prefs.keepConnected)
        prefs.keepConnected = true
        prefs.watching = false
        assertTrue(prefs.keepConnected)
    }

    @Test fun offTheLinkIsReplacedOnReturnAsBefore() {
        val before = ssh.connectionIdentity
        assertFalse(vm.keepConnected)
        vm.onBackground(); away(60_000); vm.onForeground()
        assertEquals(Link.RECONNECTING, vm.link)
        until("the reconnect") { vm.link == Link.CONNECTED }
        assertNotSame(before, ssh.connectionIdentity)
        assertEquals(0, checks())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun onTheLiveLinkIsUsedOnReturn() {
        keep()
        val before = ssh.connectionIdentity
        vm.onBackground(); away(60 * 60_000L); vm.onForeground()
        until("the check") { vm.link == Link.CONNECTED }
        assertSame(before, ssh.connectionIdentity)
        assertEquals(1, checks())
        assertEquals(0, reconnects())
    }

    @Test fun onOnlyTheScreensAreReadWhileAway() {
        keep()
        vm.onBackground()
        assertFalse(vm.canPoll)
        repeat(20) { idle(60_000); Thread.sleep(5) }
        assertEquals(emptyList<String>(), sent())
        assertEquals(Link.CONNECTED, vm.link)
    }

    @Test fun aLinkThatDiedIsReplacedAtOnceOnReturn() {
        keep()
        val before = ssh.connectionIdentity
        vm.onBackground()
        sshd.activeSessions.forEach { it.close(true) }
        until("the phone sees the end") { !ssh.looksUp }
        away(60_000); vm.onForeground()
        until("the reconnect") { vm.link == Link.CONNECTED && ssh.looksUp }
        assertNotSame(before, ssh.connectionIdentity)
        assertEquals(1, reconnects())
    }

    @Test fun aSilentLinkIsReplacedAfterTheShortLimit() {
        keep()
        val before = ssh.connectionIdentity
        silent = true
        vm.onBackground(); away(60_000); vm.onForeground()
        assertEquals("a message waits meanwhile", Link.RECONNECTING, vm.link)
        until("the reconnect") { vm.link == Link.CONNECTED && reconnects() == 1 }
        assertNotSame(before, ssh.connectionIdentity)
    }

    @Test fun aLinkThatEndsWhileAwayComesBackWithoutSendingAnything() {
        keep()
        vm.onBackground()
        sshd.activeSessions.forEach { it.close(true) }
        until("the look finds it and signs in again", step = 1_000) { reconnects() == 1 && vm.link == Link.CONNECTED }
        assertTrue(ssh.looksUp)
        assertEquals("only the reconnect itself", 1, sent().size)
    }

    @Test fun aNetworkChangeWhileAwayReplacesTheLinkAtOnce() {
        keep()
        vm.onBackground()
        vm.onNetworkChanged("none"); idle(10_000)
        assertEquals(0, checks())
        val before = ssh.connectionIdentity
        vm.onNetworkChanged("cellular")
        assertNotSame(before, ssh.connectionIdentity)
        until("the reconnect", step = 500) { reconnects() == 1 && vm.link == Link.CONNECTED }
        assertEquals(0, checks())
    }

    /** The first route silently drops replies. A new route reaches the same test server. */
    private fun withSilentRoute(test: () -> Unit) {
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        val silentRoute = java.util.concurrent.atomic.AtomicBoolean(false)
        val ports = CopyOnWriteArrayList<Int>()
        java.net.ServerSocket(0, 2, loopback).use { proxy ->
            thread(isDaemon = true) {
                repeat(2) { index ->
                    val phone = runCatching { proxy.accept() }.getOrNull() ?: return@thread
                    val peer = java.net.Socket(loopback, sshd.port)
                    ports += peer.localPort
                    fun pump(from: java.net.Socket, to: java.net.Socket, replies: Boolean) = thread(isDaemon = true) {
                        try {
                            val bytes = ByteArray(8192)
                            val input = from.getInputStream()
                            val output = to.getOutputStream()
                            while (true) {
                                val count = input.read(bytes)
                                if (count < 0) break
                                if (!(replies && index == 0 && silentRoute.get())) output.write(bytes, 0, count)
                            }
                        } catch (_: java.io.IOException) {
                            // Closing either end stops both pumps.
                        } finally {
                            phone.close()
                            peer.close()
                        }
                    }
                    pump(phone, peer, false)
                    pump(peer, phone, true)
                }
            }
            ssh.close()
            server = server.copy(port = proxy.localPort)
            ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, "fixture"),
                sha256Fingerprint(hostKey.public), { null }, networkType = { "test" })
            runBlocking { ssh.openOnly() }
            field("ssh").set(vm, ssh)
            field("herdr").set(vm, Herdr(ssh, "herdr", Backend.TUI))
            state("current", server)
            silentRoute.set(true)
            test()
            assertEquals(2, ports.distinct().size)
        }
    }

    @Test fun theForegroundDoesNotWaitForTheServerListAfterAnAddressChange() = withSilentRoute {
        state("foreground", true)
        val before = ssh.connectionIdentity
        vm.onNetworkChanged("wifi")
        assertNotSame(before, ssh.connectionIdentity)
        until("the reconnect") { reconnects() == 1 && vm.link == Link.CONNECTED }
    }

    @Test fun aShortSleepAlsoChecksForASilentPeer() = withSilentRoute {
        keep()
        val before = ssh.connectionIdentity
        vm.onBackground(); away(1_000); vm.onForeground()
        until("the reconnect") { reconnects() == 1 && vm.link == Link.CONNECTED }
        assertNotSame(before, ssh.connectionIdentity)
    }

    @Test fun lockedNothingIsSentUntilUnlocked() {
        keep()
        val before = ssh.connectionIdentity
        vm.onBackground()
        lockAway()
        vm.onNetworkChanged("cellular"); idle(10_000)
        away(60_000); vm.onForeground(); idle(1_000); Thread.sleep(50); idle()
        assertEquals(emptyList<String>(), commands.toList())
        // Away and back again, still locked: the kept link still waits for the unlock.
        vm.onBackground(); away(60_000); vm.onForeground(); idle(1_000); Thread.sleep(50); idle()
        assertEquals(emptyList<String>(), commands.toList())
        assertEquals(Link.RECONNECTING, vm.link)
        vm.unlocked()
        until("the check after the unlock") { checks() == 1 && vm.link == Link.CONNECTED }
        assertSame(before, ssh.connectionIdentity)
    }

    @Test fun lockedADeadLinkIsNotReplacedWhileAway() {
        keep()
        vm.onBackground()
        lockAway()
        sshd.activeSessions.forEach { it.close(true) }
        repeat(10) { idle(60_000); Thread.sleep(5) }
        assertEquals(emptyList<String>(), commands.toList())
    }

    @Test fun androidsTimeLimitStopsTheServiceAndTheRetries() {
        keep()
        // Android 15 finds the method by this exact signature; the app compiles against Android 14.
        val timeout = WatchService::class.java.getMethod("onTimeout", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        vm.onBackground()
        timeout.invoke(service!!.get(), 1, 1)
        assertTrue(shadowOf(service!!.get()).isStoppedBySelf)
        assertFalse(WatchService.running)
        assertFalse(vm.keptMayReconnect())
        sshd.activeSessions.forEach { it.close(true) }
        repeat(10) { idle(60_000); Thread.sleep(5) }
        assertEquals("no retries behind", emptyList<String>(), sent())
        while (shadowOf(app).nextStartedService != null) Unit
        away(60_000); vm.onForeground()
        until("the usual reconnect") { vm.link == Link.CONNECTED && reconnects() == 1 }
        assertEquals("the service starts again in front", WatchService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
    }

    @Test fun afterAProcessDeathNothingClaimsToBeConnected() {
        vm.changeKeepConnected(true)
        assertEquals(Service.START_NOT_STICKY, startService().get().onStartCommand(null, 0, 2))
        service!!.destroy(); service = null
        assertFalse(WatchService.running)
        val again = AppViewModel(app)
        try {
            assertTrue("the choice is kept", again.keepConnected)
            assertFalse(again.keepsCurrent)
        } finally { again.clearForTest() }
        assertEquals("On. No server is open.", KeepConnected.line(true, null, false, Link.CONNECTED, false, false))
    }

    @Test fun aWebSocketServerIsNeverKept() {
        keep()
        state("current", server.copy(wsUrl = "ws://127.0.0.1:1/ssh"))
        assertFalse(vm.keepsCurrent)
    }

    @Test fun turningItOffStopsTheServiceUnlessWatchingNeedsIt() {
        vm.changeWatching(true)
        assertTrue("follows Watching", vm.keepConnected)
        startService() // as Android does: a stop before that waits for it (2.3.2)
        vm.changeKeepConnected(false)
        assertNull("Watching still needs it", shadowOf(app).nextStoppedService)
        vm.changeKeepConnected(true)
        vm.changeWatching(false)
        assertNull("the kept link still needs it", shadowOf(app).nextStoppedService)
        vm.changeKeepConnected(false)
        assertNotNull(shadowOf(app).nextStoppedService)
    }

    @Test fun failedReconnectsBehindSpreadOut() {
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L),
            (0..6).map { KeepConnected.waitMs(it, screenOn = true, watching = false) })
        assertEquals(300_000L, KeepConnected.waitMs(1_000, screenOn = false, watching = false))
        // Watching's own gap is unchanged.
        assertEquals(15_000L, KeepConnected.waitMs(9, screenOn = true, watching = true))
        assertEquals(60_000L, KeepConnected.waitMs(9, screenOn = false, watching = true))
    }

    @Test fun otherServersAreLetGoAndTheirLastStateStays() {
        val scope = CoroutineScope(Job())
        val fleet = Fleet(scope, { Credentials(null, "fixture") }, { null }, onSeen = {})
        try {
            fleet.seedForTest(server, ssh, Herdr(ssh, "herdr", Backend.TUI), FleetState(server, emptyList(), null, 1L))
            fleet.pause()
            assertNull(ssh.connectionIdentity)
            assertEquals(setOf(server.id), fleet.states.keys)
        } finally { fleet.stop() }
    }

    @Test fun theStateLineSaysWhatIsTrue() {
        fun line(on: Boolean = true, ws: Boolean = false, link: Link = Link.CONNECTED, running: Boolean = true, timedOut: Boolean = false) =
            KeepConnected.line(on, "Fixture", ws, link, running, timedOut)
        assertEquals("Connected to Fixture, and kept when you leave the app.", line())
        assertTrue(line(on = false).startsWith("Off."))
        assertTrue(line(ws = true).startsWith("Not kept for Fixture"))
        assertTrue(line(link = Link.OFFLINE).startsWith("Not connected"))
        assertTrue(line(running = false).contains("not letting"))
        assertTrue(line(timedOut = true).contains("time limit"))
    }
}
