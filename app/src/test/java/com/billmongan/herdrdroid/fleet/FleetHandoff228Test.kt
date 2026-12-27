package com.billmongan.herdrdroid.fleet

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The watcher must release ownership of a connection it hands to the foreground. */
class FleetHandoff228Test {
    private class FakeEndpoint(id: String) : Herdr.Commands {
        val server = Server(id = id, name = id, host = "fixture.invalid", port = 22,
            user = "fixture", herdrPath = "herdr", fingerprint = "fixture", backend = "core",
            wsUrl = "wss://fixture.invalid/ssh")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null),
            server.fingerprint, { null }, server.wsUrl)
        val herdr = Herdr(ssh, server.herdrPath, Backend.CORE, null, this)
        override val connection = Any()
        var reads = 0
        val entered = CompletableDeferred<Unit>()
        var pause: CompletableDeferred<Unit>? = null

        override suspend fun bulk(command: String): ExecResult {
            reads++
            entered.complete(Unit)
            pause?.await()
            return ExecResult(0, """{"terminals":[]}""", "")
        }

        var write: (suspend (String) -> Unit)? = null
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            check(connection === expectedConnection)
            checkNotNull(write)(command)
            return ExecResult(0, "", "")
        }
    }

    @Test fun tenSwitchesShareReadsAndOnePendingSend() = runBlocking {
        val endpoints = listOf(FakeEndpoint("east"), FakeEndpoint("west"))
        val fleet = Fleet(this, { error("Watcher started a second sign-in") }, { null }, {})
        fleet.links = ServerLinks(this, clock = { System.nanoTime() / 1_000_000 })
        val links = fleet.links
        var signIns = 0
        fun open(e: FakeEndpoint) = links.acquire(e.server) { signIns++; e.ssh }.also { it.client = e.herdr }
        var current = open(endpoints[0])
        val other = open(endpoints[1])
        fleet.watch(listOf(endpoints[1].server))
        other.release()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val delivered = mutableListOf<String>()
        val sending = current.ssh
        val source = endpoints.first()
        source.write = { command ->
            started.complete(Unit)
            resume.await()
            check(!sending.isClosed)
            delivered += command
        }
        val send = launch {
            sending.beginSend()
            try { source.herdr.sendText("test-pane", "message", source.connection) }
            finally { sending.endSend() }
        }
        try {
            started.await()
            repeat(10) { n ->
                val next = endpoints[(n + 1) % 2]
                val previous = endpoints[n % 2]
                val opening = links.acquire(next.server) { error("Duplicate open") }
                assertSame(next.herdr, fleet.take(next.server.id)?.second)
                links.reload(endpoints.map { it.server.copy(name = "Renamed") })
                current.release()
                val check = links.acquire(previous.server) { error("Duplicate health check") }
                check.client!!.panes()
                check.release()
                fleet.watch(listOf(previous.server))
                assertSame(previous.herdr, fleet.herdr(previous.server.id))
                assertSame(next.ssh, opening.ssh)
                current = opening
                yield()
            }
            resume.complete(Unit)
            send.join()
            assertEquals(true, "test-pane" in delivered.single())
            assertEquals(2, signIns)
            assertEquals(true, endpoints.all { it.reads >= 5 && !it.ssh.isClosed })
        } finally {
            resume.complete(Unit)
            fleet.stop()
            links.reload(emptyList())
        }
    }

    @Test fun changedLoginRetiresOnlyAfterTheSend() = runBlocking {
        val endpoint = FakeEndpoint("changed")
        val initial = endpoint.server
        for (replacement in listOf(initial.copy(user = "new"), initial.copy(host = "other.invalid"),
            initial.copy(fingerprint = "new"), initial.copy(useKey = true))) {
            val owner = ServerLinks(this, clock = { System.nanoTime() / 1_000_000 })
            val old = owner.acquire(initial) { FakeEndpoint("old").ssh }
            old.ssh.beginSend()
            val next = owner.acquire(replacement) { FakeEndpoint("new").ssh }
            assertEquals(false, old.current)
            assertEquals(false, old.ssh.isClosed)
            old.ssh.endSend()
            assertEquals(true, old.ssh.isClosed)
            assertEquals(true, next.current)
            next.release(park = false)
        }
    }

    @Test fun aSlowWatcherDoesNotBlockAnotherServerEvenOnLaterPolls() = runBlocking {
        val slow = FakeEndpoint("slow")
        val fast = FakeEndpoint("fast")
        slow.pause = CompletableDeferred()
        val fastSeenTwice = CompletableDeferred<Unit>()
        val fleet = Fleet(this, { Credentials(null, null) }, { null }, {
            if (it.server.id == fast.server.id && fast.reads == 2) fastSeenTwice.complete(Unit)
        }).apply { everyMs = 10L }
        val clients = Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }
        clients.set(fleet, linkedMapOf(slow.server.id to (slow.ssh to slow.herdr),
            fast.server.id to (fast.ssh to fast.herdr)))

        try {
            fleet.watch(listOf(slow.server, fast.server))
            withTimeout(2_000) { slow.entered.await(); fastSeenTwice.await() }
            assertEquals("Only one poll may be in flight for a server", 1, slow.reads)
        } finally {
            fleet.stop()
        }
    }

    @Test fun aTakenBrowserBridgeDoesNotPublishAnInFlightWatcherRead() = runBlocking {
        val taken = FakeEndpoint("taken")
        val resume = CompletableDeferred<Unit>()
        val sweepEntered = CompletableDeferred<Unit>()
        val sweepExited = CompletableDeferred<Unit>()
        var published = 0
        val fleet = Fleet(this, { Credentials(null, null) }, { null }, { published++ },
            busyOf = {
                // Model a command that completes after ownership moved to the foreground.
                withContext(NonCancellable) {
                    sweepEntered.complete(Unit)
                    resume.await()
                    sweepExited.complete(Unit)
                    emptyMap()
                }
            })
        val clients = Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }
        clients.set(fleet, linkedMapOf(taken.server.id to (taken.ssh to taken.herdr)))

        try {
            fleet.watch(listOf(taken.server))
            withTimeout(2_000) { sweepEntered.await() }
            assertSame(taken.ssh, fleet.take(taken.server.id)?.first)
            resume.complete(Unit)
            withTimeout(2_000) { sweepExited.await() }
            yield()
            assertEquals("The watcher must leave a handed-off bridge to its new owner", 1, taken.reads)
            assertEquals("A handed-off watcher's late result must not be published", 0, published)
        } finally {
            resume.complete(Unit)
            fleet.stop()
            taken.ssh.close()
        }
    }
}
