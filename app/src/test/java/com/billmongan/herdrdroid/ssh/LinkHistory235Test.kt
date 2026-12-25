package com.billmongan.herdrdroid.ssh

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import net.schmizz.sshj.common.DisconnectReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LinkHistory235Test {
    @Test fun distinguishesServerFromNetworkAndIntentionalClose() {
        val history = LinkHistory()
        assertEquals(LinkHistory.End.SERVER, history.cause(DisconnectReason.BY_APPLICATION, null))
        assertEquals(LinkHistory.End.NETWORK, history.cause(DisconnectReason.CONNECTION_LOST, null))
        assertEquals(LinkHistory.End.UNKNOWN, history.cause(DisconnectReason.UNKNOWN, "other"))
        history.requested = LinkHistory.End.APP
        assertEquals(LinkHistory.End.APP, history.cause(DisconnectReason.BY_APPLICATION, null))
        assertEquals(LinkHistory.End.GARBLED, history.cause(DisconnectReason.PROTOCOL_ERROR, "Bad packet length 123"))
        assertEquals(LinkHistory.End.GARBLED, history.cause(DisconnectReason.MAC_ERROR, null))
    }

    @Test fun onlyTheLastTwentyOperationsAndNoPayload() {
        val history = LinkHistory()
        val writer = history.writer(ByteArrayOutputStream())
        repeat(21) { writer.write(ByteArray(it + 1)) }
        writer.write("fixture".toByteArray())
        assertEquals((3..21).map(Int::toString) + "7", history.operations().split(','))
        assertFalse(history.operations().contains("fixture"))
    }

    @Test fun noOverlappingWritesOrFlushesAtTheSocket() {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val out = LinkHistory().writer(object : OutputStream() {
            override fun write(b: Int) {
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                Thread.sleep(2)
                active.decrementAndGet()
            }
            override fun flush() = write(0)
            override fun close() = write(0)
        })
        List(8) { thread { out.write(1); out.flush() } }.forEach { it.join() }
        out.close()
        assertEquals(1, peak.get())
    }

    @Test fun aNormalCloseIsNotADropAndDaysAndServersAreSeparate() {
        var day = LocalDate.of(2026, 1, 1)
        val counts = ConnectionCounts { day }
        assertEquals(1, counts.ended("first", true))
        assertEquals(0, counts.ended("other", false))
        assertEquals(1, counts.ended("first", false))
        day = day.plusDays(1)
        assertEquals(0, counts.ended("first", false))
    }
}
