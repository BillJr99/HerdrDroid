package com.billmongan.herdrdroid.ssh

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LoopbackForward228Test {
    @Test fun startupFailureClosesTheBoundSocketWithoutReturningAPort() = runBlocking {
        val failure = IOException("fixture listener failed to start")
        lateinit var bound: ServerSocket
        val result = runCatching {
            startLoopbackForward { socket ->
                bound = socket
                assertEquals("127.0.0.1", socket.inetAddress.hostAddress)
                throw failure
            }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(failure.message, result.exceptionOrNull()?.message)
        assertTrue(bound.isClosed)
    }

    @Test fun aForwardUsesOnePlacePerAcceptedSocketUntilItCloses() = runBlocking {
        val held = AtomicInteger()
        val stopped = CountDownLatch(1)
        val forward = startLoopbackForward(reserve = {
            held.incrementAndGet()
            return@startLoopbackForward { held.decrementAndGet() }
        }) { server ->
            try {
                server.accept().use { first ->
                    first.getOutputStream().write(held.get())
                    server.accept().use { second ->
                        second.getOutputStream().write(held.get())
                        second.close()
                    }
                    first.getOutputStream().write(held.get())
                }
            } finally {
                stopped.countDown()
            }
        }
        try {
            assertEquals(0, held.get())
            Socket("127.0.0.1", forward.localPort).use { first ->
                first.soTimeout = 3000
                assertEquals(1, first.getInputStream().read())
                Socket("127.0.0.1", forward.localPort).use { second ->
                    second.soTimeout = 3000
                    assertEquals(2, second.getInputStream().read())
                }
                assertEquals(1, first.getInputStream().read())
            }
            assertTrue(stopped.await(3, TimeUnit.SECONDS))
            assertEquals(0, held.get())
        } finally { forward.close() }
    }

    @Test fun closingTheForwardStopsTheListenerAndReleasesTheLoopbackPort() = runBlocking {
        val stopped = CountDownLatch(1)
        val forward = startLoopbackForward { socket ->
            try {
                while (!Thread.currentThread().isInterrupted) {
                    socket.accept().use { it.getOutputStream().write(37) }
                }
            } finally {
                stopped.countDown()
            }
        }
        try {
            Socket().use {
                it.connect(InetSocketAddress("127.0.0.1", forward.localPort), 1_000)
                it.soTimeout = 1_000
                assertEquals(37, it.getInputStream().read())
            }
        } finally {
            forward.close()
        }
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        Socket().use {
            assertTrue(runCatching { it.connect(InetSocketAddress("127.0.0.1", forward.localPort), 500) }.isFailure)
        }
    }
}
