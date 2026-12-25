package com.billmongan.herdrdroid.ssh

import com.billmongan.herdrdroid.herdr.WritePermit
import java.net.Socket
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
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
            var forward: Forward? = null
            try {
                withTimeout(720_000) {
                    val link = ssh.openOnly()
                    val jitter = Random(235)
                    val tunnel = ssh.forward("127.0.0.1", 9080).also { forward = it }
                    val payload = ByteArray(32768) { 65 }
                    val start = System.nanoTime()
                    suspend fun batch(size: Int) = coroutineScope {
                        val ready = CompletableDeferred<Unit>()
                        val stream = launch {
                            ssh.execStream("cat >/dev/null; echo ready; exec sleep 5", payload, link) { ready.complete(Unit) }
                        }
                        withTimeout(10_000) { ready.await() }
                        // Each socket opens a direct-tcpip channel during the upload and cancellation.
                        val fetch = async(Dispatchers.IO) {
                            Socket("127.0.0.1", tunnel.localPort).use { socket ->
                                socket.soTimeout = 15_000
                                socket.getOutputStream().write("GET / HTTP/1.0\r\n\r\n".toByteArray())
                                val reply = socket.getInputStream().bufferedReader().readText()
                                assertTrue(reply.startsWith("HTTP/1.0 200 "))
                            }
                        }
                        val upload = launch {
                            ssh.execInputNow("cat >/dev/null; exec sleep 1", ByteArray(512 * 1024), 5, link)
                        }
                        val reads = List(size) { i ->
                            async {
                                val r = if (i % 4 == 0) ssh.execNow("sleep 0.1; echo $i", 10, link, WritePermit())
                                else ssh.execInputNow("cat >/dev/null; sleep 0.1; echo $i", payload, 10, link)
                                assertEquals(ExecResult(0, "$i\n", ""), r)
                            }
                        }
                        delay(jitter.nextLong(1, 80))
                        upload.cancelAndJoin()
                        delay(jitter.nextLong(1, 80))
                        stream.cancelAndJoin()
                        fetch.await()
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
            } finally { forward?.close(); ssh.close() }
        }
    }
}
