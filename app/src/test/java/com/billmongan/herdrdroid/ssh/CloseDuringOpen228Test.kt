package com.billmongan.herdrdroid.ssh

import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.userauth.method.AuthMethod
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 2.2.8 (Codex's review 1): the app's clear closes a connection while its TCP connect or sign-in
 * is still running. The client being opened is registered before its connect, so the close
 * disconnects it; when the connect or sign-in finishes anyway, the late connection is dropped,
 * never kept or counted, and the count of open connections goes back to zero.
 */
class CloseDuringOpen228Test {
    /** A client with no network: its connect and sign-in run the given steps and succeed. */
    private class Stand(cfg: DefaultConfig, val connectStep: () -> Unit, val authStep: () -> Unit) : SSHClient(cfg) {
        @Volatile var disconnects = 0
        @Volatile var signedIn = false
        override fun connect(hostname: String?, port: Int) { connectStep() }
        override fun auth(username: String?, methods: Iterable<AuthMethod>?) { authStep(); signedIn = true }
        override fun isConnected(): Boolean = disconnects == 0
        override fun isAuthenticated(): Boolean = signedIn && disconnects == 0
        override fun disconnect() { disconnects++; runCatching { super.disconnect() } }
    }

    private fun ssh(server: String) = HerdrSsh("127.0.0.1", 1, "u", Credentials(null, "pw"), null, { null }, null, null, server)

    private fun lost(ssh: HerdrSsh) = runCatching { runBlocking { ssh.exec("true", 5) } }.exceptionOrNull()

    @Test fun aCloseDuringTheSignInDropsTheLateConnection() {
        SshCounts.clear()
        val ssh = ssh("close-auth")
        val made = mutableListOf<Stand>()
        ssh.newClient = { cfg -> Stand(cfg, {}, { ssh.close() }).also { made += it } }
        assertTrue("the command fails as a lost link", lost(ssh) is LinkDown)
        assertEquals("one client, and no second open after the close", 1, made.size)
        assertTrue("the late socket was disconnected", made.single().disconnects >= 1)
        assertEquals("nothing kept open", 0, SshCounts.openNow("close-auth"))
        assertEquals("never counted", 0, SshCounts.openedEver("close-auth"))
        assertTrue(ssh.isClosed)
    }

    @Test fun aCloseDuringTheConnectDropsItToo() {
        SshCounts.clear()
        val ssh = ssh("close-connect")
        val made = mutableListOf<Stand>()
        ssh.newClient = { cfg -> Stand(cfg, { ssh.close() }, { fail("no sign-in after the close") }).also { made += it } }
        assertTrue(lost(ssh) is LinkDown)
        assertEquals(1, made.size)
        assertTrue(made.single().disconnects >= 1)
        assertEquals(0, SshCounts.openNow("close-connect"))
        assertEquals(0, SshCounts.openedEver("close-connect"))
    }

    /** The race itself: the close comes from another thread while the sign-in waits on the network. */
    @Test fun aCloseFromAnotherThreadReachesTheOpenInFlight() {
        SshCounts.clear()
        val ssh = ssh("close-race")
        val inAuth = CountDownLatch(1)
        val release = CountDownLatch(1)
        val made = mutableListOf<Stand>()
        ssh.newClient = { cfg -> Stand(cfg, {}, { inAuth.countDown(); release.await(5, TimeUnit.SECONDS) }).also { made += it } }
        var failure: Throwable? = null
        val t = Thread { failure = lost(ssh) }.apply { start() }
        assertTrue(inAuth.await(5, TimeUnit.SECONDS))
        ssh.close()
        assertTrue("the close disconnected the socket still signing in", made.single().disconnects >= 1)
        release.countDown()
        t.join(5_000)
        assertTrue(failure is LinkDown)
        assertEquals(1, made.size)
        assertEquals(0, SshCounts.openNow("close-race"))
        assertEquals(0, SshCounts.openedEver("close-race"))
    }

    @Test fun aRecoverableResetDropsAnOpeningConnectionAndLetsTheNextOpenSucceed() {
        for (duringAuth in listOf(false, true)) {
            val server = "reset-opening-$duringAuth"
            val ssh = ssh(server)
            val made = mutableListOf<Stand>()
            ssh.newClient = { cfg ->
                val first = made.isEmpty()
                Stand(cfg,
                    { if (first && !duringAuth) ssh.reset() },
                    { if (first && duringAuth) ssh.reset() },
                ).also { made += it }
            }
            try {
                val first = runCatching { runBlocking { ssh.openOnly() } }
                assertTrue("the invalidated open is refused", first.exceptionOrNull() is ConnectionChanged)
                assertTrue("the old socket is dropped", made.single().disconnects >= 1)
                assertEquals(0, SshCounts.openNow(server))
                assertEquals(0, SshCounts.openedEver(server))
                assertFalse("reset is not permanent", ssh.isClosed)
                val replacement = runBlocking { ssh.openOnly() }
                assertSame(made[1], replacement)
                assertEquals(2, made.size)
                assertEquals(1, SshCounts.openNow(server))
                assertSame(replacement, runBlocking { ssh.openOnly() })
            } finally {
                ssh.close()
            }
            assertEquals(0, SshCounts.openNow(server))
        }
    }

    /** 2.3.5: a reset in the middle of the key exchange. The next connection waits for the first one to end, which took 30 s. */
    @Test fun aResetDuringTheKeyExchangeEndsItAtOnce() {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val exchanging = CountDownLatch(1)
            val gone = CountDownLatch(1)
            Thread {
                runCatching {
                    val s = server.accept()
                    s.getOutputStream().apply { write("SSH-2.0-Quiet\r\n".toByteArray()); flush() }
                    val input = s.getInputStream()
                    // Its name, then its list of algorithms, which gets no reply.
                    while (input.read() != '\n'.code) Unit
                    input.read()
                    exchanging.countDown()
                    runCatching { while (input.read() >= 0) Unit }
                    gone.countDown()
                }
            }.apply { isDaemon = true }.start()
            val ssh = HerdrSsh("127.0.0.1", server.localPort, "u", Credentials(null, "pw"), null, { null }, null, null, "reset-kex")
            var failure: Throwable? = null
            val opening = Thread { failure = runCatching { runBlocking { ssh.openOnly() } }.exceptionOrNull() }.apply { isDaemon = true; start() }
            assertTrue(exchanging.await(10, TimeUnit.SECONDS))
            ssh.reset()
            opening.join(5_000)
            assertFalse("it still waits for the key exchange", opening.isAlive)
            assertTrue("$failure", failure is ConnectionChanged)
            assertTrue("nothing stays open on the server", gone.await(5, TimeUnit.SECONDS))
            ssh.close()
        }
    }

    /** A connection opened before the close is counted, and the close takes the count back to zero. */
    @Test fun aCloseAfterTheOpenClosesWhatItHolds() {
        SshCounts.clear()
        val ssh = ssh("close-after")
        val made = mutableListOf<Stand>()
        ssh.newClient = { cfg -> Stand(cfg, {}, {}).also { made += it } }
        runBlocking { ssh.openOnly() }
        assertEquals(1, SshCounts.openNow("close-after"))
        ssh.close()
        assertEquals(0, SshCounts.openNow("close-after"))
        assertTrue(made.single().disconnects >= 1)
        val before = made.size
        assertTrue("closed for good: no new connection", runCatching { runBlocking { ssh.openOnly() } }.exceptionOrNull() is LinkDown)
        assertEquals(before, made.size)
    }

    @Test fun countsDistinctClientsAcrossHandoffsAndMidnight() {
        var day = java.time.LocalDate.of(2026, 1, 1)
        val counts = ConnectionCounts { day }
        data class Client(val id: Int)
        val first = Client(1)
        val second = Client(1)
        counts.opened("one", first)
        repeat(10) { counts.reused("one"); counts.opened("one", first) }
        assertEquals(1, counts.openedEver("one"))
        assertEquals(1, counts.peakToday("one"))
        counts.opened("one", second)
        counts.opened("other", first)
        assertEquals(2, counts.openNow("one"))
        counts.closed("one", first)
        counts.closed("one", first)
        assertEquals(1, counts.openNow("one"))
        assertEquals(2, counts.peakToday("one"))
        assertEquals(1, counts.peakToday("other"))
        assertTrue(counts.summary().contains("=1 (peak today 2)"))
        day = day.plusDays(1)
        counts.closed("one", second)
        assertEquals(0, counts.openNow("one"))
        assertEquals(1, counts.peakToday("one"))
        day = day.plusDays(1)
        assertEquals(0, counts.peakToday("one"))
        assertEquals(1, counts.peakToday("other"))
    }
}
