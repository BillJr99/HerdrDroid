package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.store.Server
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.time.Duration
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.userauth.method.AuthMethod
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.5 (found by the tour): the connection breaks again while the reconnect reads the list of panes. The app said
 * "Reconnecting…" from then on and tried no more, so a message that waited for the connection waited for good.
 */
@RunWith(AndroidJUnit4::class)
class BrokenAgain235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "again", name = "Harbor", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")

    private fun <T> proxy(type: Class<T>, handle: (String) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ -> handle(method.name) })

    /** A computer that signs in at once and where every command ends well. */
    private fun session(): Session {
        val command = proxy(Session.Command::class.java) { when (it) {
            "getInputStream", "getErrorStream" -> ByteArrayInputStream(byteArrayOf())
            "getOutputStream" -> ByteArrayOutputStream()
            "getExitStatus" -> 0
            "isOpen" -> false
            else -> null
        } }
        return proxy(Session::class.java) { if (it == "exec") command else null }
    }
    private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, "made up"), null, { null }, null, null, server.id).apply {
        newClient = { cfg ->
            object : SSHClient(cfg) {
                private var up = true
                override fun connect(hostname: String?, port: Int) {}
                override fun auth(username: String?, methods: Iterable<AuthMethod>?) {}
                override fun isConnected() = up
                override fun isAuthenticated() = up
                override fun startSession(): Session = session()
                override fun disconnect() { up = false }
            }
        }
    }
    private var lists = 0
    private var breaks = 0
    private var duringList: () -> Unit = {}
    private val commands = object : Herdr.Commands {
        override val connection: Any? get() = ssh.connectionIdentity
        override suspend fun bulk(command: String): ExecResult {
            lists++
            duringList()
            if (breaks-- > 0) throw LinkDown(java.io.IOException("made up: broken again"))
            return ExecResult(0, "{\"result\":{\"panes\":[]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}\n", "")
        }
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(1, "", "made up")
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun connected() {
        state("current", server)
        state("foreground", true)
        field("ssh").set(vm, ssh)
        field("herdr").set(vm, Herdr(ssh, "herdr", Backend.TUI, null, commands))
        state("link", Link.CONNECTED)
    }

    /** Connected again, after the list of panes broke the connection [times] times in a row. [start]: what looks for the connection. */
    private fun comesBack(times: Int, start: () -> Unit = { vm.linkLostForPaneRead(LinkDown(java.io.IOException("made up: broken"))) }) = try {
        connected()
        breaks = times
        start()
        assertEquals(Link.RECONNECTING, vm.link)
        val end = System.nanoTime() + 10_000_000_000L
        while ((lists <= times || vm.link != Link.CONNECTED) && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(1)
        }
        assertEquals("$lists lists read, reconnect job ${vm.reconnectJob}", Link.CONNECTED to times + 1, vm.link to lists.coerceAtMost(times + 1))
    } finally {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aConnectionThatHoldsIsReadOnce() = comesBack(0)
    @Test fun oneThatBreaksDuringTheFirstListIsMadeAgain() = comesBack(1)
    @Test fun andAgain() = comesBack(2)
    @Test fun andOnceMore() = comesBack(3)
    /** The look at a link that was kept in the background reads the list in the same way. */
    @Test fun aKeptLinkThatBreaksDuringTheListIsMadeAgain() = comesBack(1) {
        kotlinx.coroutines.runBlocking { ssh.openOnly() }
        vm.checkKeptLink()
    }

    @Test fun youDisconnectInThatMomentAndItStaysSo() = try {
        connected()
        breaks = 1
        duringList = { vm.disconnect() }
        vm.linkLostForPaneRead(LinkDown(java.io.IOException("made up: broken")))
        repeat(300) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(1) }
        assertEquals("lists read, server, still trying", Triple(1, null, false), Triple(lists, vm.current, vm.reconnectJob?.isActive == true))
    } finally {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
