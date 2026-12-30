package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.detectBackend
import com.billmongan.herdrdroid.herdr.paneSnapshot
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.HostKeyChanged
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Connect2318Test {
    private fun SlowHerdr.transport(pin: String? = server.fingerprint) =
        HerdrSsh(server.host, server.port, server.user, Credentials(null, "fixture"), pin, { null },
            networkType = { "test" }, overCellular = { false })

    @Test fun signInAndReconnectOnTwoServersWhileTheWatcherIsReading() = runBlocking {
        SlowHerdr(0).use { a ->
            SlowHerdr(0).use { b ->
                for (host in listOf(a, b)) {
                    val ssh = host.transport()
                    val h = Herdr(ssh, host.server.herdrPath)
                    try {
                        repeat(2) { attempt ->
                            val started = CompletableDeferred<Unit>()
                            val release = CountDownLatch(1)
                            host.extraAnswer = { command ->
                                if (command != "background") null else {
                                    started.complete(Unit)
                                    check(release.await(20, TimeUnit.SECONDS))
                                    0 to "done"
                                }
                            }
                            val background = async { ssh.exec("background") }
                            try {
                                withTimeout(10_000) { started.await() }
                                withTimeout(5_000) {
                                    if (attempt == 0) assertTrue(detectBackend(ssh, host.server.herdrPath).tuiRunning)
                                    h.check()
                                    assertEquals(host.panes.size, h.paneSnapshot(opening = true).panes.size)
                                }
                                assertTrue(background.isActive)
                            } finally {
                                release.countDown()
                            }
                            assertEquals(0, background.await().exit)
                            if (attempt == 0) {
                                val previous = checkNotNull(ssh.connectionIdentity)
                                host.drop()
                                ssh.reset()
                                h.check()
                                assertNotSame(previous, ssh.connectionIdentity)
                            }
                        }
                    } finally {
                        ssh.close()
                    }
                }
                val wrong = b.transport(a.server.fingerprint)
                try {
                    Herdr(wrong, b.server.herdrPath).check()
                    fail("Accepted another server's host key")
                } catch (_: HostKeyChanged) {
                    // Expected before any command runs.
                } finally {
                    wrong.close()
                }
            }
        }
    }
}
