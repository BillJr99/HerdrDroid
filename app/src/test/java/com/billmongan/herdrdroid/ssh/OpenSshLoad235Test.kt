package com.billmongan.herdrdroid.ssh

import com.billmongan.herdrdroid.herdr.WritePermit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Only the tour container on a loopback port. The SSH load workflow runs both server limits. */
class OpenSshLoad235Test {
    @Test fun mixedCommandsKeepOneSocket() {
        val limit = System.getenv("TOUR_SSH_LIMIT")?.toIntOrNull()
        assumeTrue(limit == 10 || limit == 3)
        runBlocking {
            fun client(pin: String?) = HerdrSsh(
                "127.0.0.1", 2222, "harbor", Credentials(null, "made-up"), pin, { null }, networkType = { "test" },
            )
            val probe = client(null)
            val pin = try {
                (runCatching { probe.openOnly() }.exceptionOrNull() as UnconfirmedHostKey).fingerprint
            } finally { probe.close() }
            val ssh = client(pin)
            try {
                withTimeout(720_000) {
                    val link = ssh.openOnly()
                    val payload = ByteArray(32768) { 65 }
                    val start = System.nanoTime()
                    suspend fun batch(size: Int) = coroutineScope {
                        val ready = CompletableDeferred<Unit>()
                        val stream = launch {
                            ssh.execStream("cat >/dev/null; echo ready; exec sleep 5", payload, link) { ready.complete(Unit) }
                        }
                        withTimeout(10_000) { ready.await() }
                        val reads = List(size) { i ->
                            async {
                                val r = if (i % 4 == 0) ssh.execNow("sleep 0.1; echo $i", 10, link, WritePermit())
                                else ssh.execInputNow("cat >/dev/null; sleep 0.1; echo $i", payload, 10, link)
                                assertEquals(ExecResult(0, "$i\n", ""), r)
                            }
                        }
                        delay(50)
                        stream.cancelAndJoin()
                        reads.awaitAll()
                        assertSame(link, ssh.socketIdentity)
                        assertTrue("limit was ${ssh.mostChannels}", ssh.mostChannels <= minOf(8, checkNotNull(limit)))
                    }
                    repeat(10) { batch(20) }
                    while (TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 600) {
                        assertEquals(0, ssh.exec("printf list").exit)
                        batch(4)
                        delay(1500)
                    }
                    assertSame(link, ssh.socketIdentity)
                }
            } finally { ssh.close() }
        }
    }
}
