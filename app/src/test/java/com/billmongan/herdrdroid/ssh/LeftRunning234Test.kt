package com.billmongan.herdrdroid.ssh

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.plugins.NeedsPlan
import com.billmongan.herdrdroid.plugins.NeedsResult
import com.billmongan.herdrdroid.plugins.PackageManager
import com.billmongan.herdrdroid.plugins.PluginNeed
import com.billmongan.herdrdroid.plugins.installNeeds
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.userauth.method.AuthMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 2.3.4: when the wait for a package manager is over, only the channel closes. A signal could end it halfway. */
class LeftRunning234Test {
    private val calls = CopyOnWriteArrayList<String>()

    @Test fun aPackageManagerThatTakesTooLongGetsNoSignal() = runBlocking {
        val ssh = ssh()
        try {
            assertEquals("any other command is ended", -2, ssh.execNow("fixture", 1).exit)
            assertEquals(listOf("signal", "close"), calls.distinct())
            calls.clear()
            val connection = checkNotNull(ssh.connectionIdentity)
            val plan = NeedsPlan(PackageManager.APT, listOf(PluginNeed.PYTHON), sudo = false)
            assertEquals(NeedsResult.Unknown, Herdr(ssh, "herdr", Backend.TUI, null, null).installNeeds(plan, "box", connection, seconds = 1))
            assertEquals(listOf("close"), calls.distinct())
            assertNotNull("the connection stays", ssh.connectionIdentity)
        } finally { ssh.close() }
    }

    /** Every command prints nothing and runs until its channel closes. */
    private fun ssh() = HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, "fixture"), null, { null }).apply {
        newClient = { cfg ->
            object : SSHClient(cfg) {
                override fun connect(hostname: String?, port: Int) {}
                override fun auth(username: String?, methods: Iterable<AuthMethod>?) {}
                override fun isConnected() = true
                override fun isAuthenticated() = true
                override fun startSession(): Session = session()
                override fun disconnect() {}
            }
        }
    }

    private fun session(): Session {
        val closed = CountDownLatch(1)
        val out = object : InputStream() { override fun read(): Int { closed.await(); return -1 } }
        val command = proxy(Session.Command::class.java) { method ->
            when (method) {
                "getInputStream" -> out
                "getErrorStream" -> ByteArrayInputStream(byteArrayOf())
                "getOutputStream" -> ByteArrayOutputStream()
                "isEOF" -> false
                "signal" -> { calls += "signal"; null }
                else -> null
            }
        }
        return proxy(Session::class.java) { method ->
            when (method) {
                "exec" -> command
                "close" -> { calls += "close"; closed.countDown(); null }
                else -> error("Unexpected session call $method")
            }
        }
    }

    private fun <T> proxy(type: Class<T>, handle: (String) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ -> handle(method.name) })
}
