package com.billmongan.herdrdroid.ssh

import com.billmongan.herdrdroid.herdr.WritePermit
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.apache.sshd.client.future.DefaultOpenFuture
import org.apache.sshd.client.future.OpenFuture
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.channel.Channel
import org.apache.sshd.common.channel.ChannelFactory
import org.apache.sshd.common.channel.exception.SshChannelOpenException
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.util.buffer.Buffer
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20: a computer takes a limited number of channels at once (sshd's MaxSessions, 10 as shipped) and refuses the next.
 * That is one command that didn't run, not a lost connection: the other channels, a send among them, go on.
 * The server here is a real SSH server on this machine that refuses every channel past the limit.
 */
class ChannelRefused2220Test {
    private class Computer(val limit: Int = 9) {
        val open = AtomicInteger()
        /** As sshd does: a place is free again when its command ends, not when the phone closes the channel. Counted per connection. */
        @Volatile var keepsPlaces = false
        private val taken = java.util.concurrent.ConcurrentHashMap<Session, AtomicInteger>()
        private fun takenOn(session: Session) = taken.computeIfAbsent(session) { AtomicInteger() }
        val refused = AtomicInteger()
        /** Every command that started, in order. */
        val started = CopyOnWriteArrayList<String>()
        private class Running(val name: String, val exit: ExitCallback, val input: InputStream)
        private val running = CopyOnWriteArrayList<Running>()

        /** Commands with [name] that are still running, for an occupancy check. */
        fun runningCount(name: String): Int = running.count { it.name == name }

        /** Places the fixture counts as taken, summed over the server's sessions. */
        fun occupied(): Int = taken.values.sumOf { it.get() }

        /**
         * Ends one running command called [name]. A read ends once its empty input has arrived: ended before, the phone finds
         * the channel closed while it still sends that, and takes the link for lost.
         */
        fun end(name: String) {
            val one = running.first { it.name == name }
            running.remove(one)
            if (name == "read") one.input.readBytes()
            one.exit.onExit(0)
        }

        suspend fun waitFor(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(10) }

        val hostKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val server: SshServer = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = KeyPairProvider.wrap(hostKey)
            passwordAuthenticator = PasswordAuthenticator { user, _, _ -> user == "fixture" }
            channelFactories = listOf(object : ChannelFactory {
                override fun getName() = "session"
                override fun createChannel(session: Session): Channel = object : ChannelSession() {
                    override fun doInit(buffer: Buffer): OpenFuture {
                        if (takenOn(session).get() >= limit) {
                            refused.incrementAndGet()
                            return DefaultOpenFuture(this, this).also {
                                it.setException(SshChannelOpenException(0L, SshConstants.SSH_OPEN_RESOURCE_SHORTAGE, "no more sessions"))
                            }
                        }
                        open.incrementAndGet()
                        if (!keepsPlaces) takenOn(session).incrementAndGet()
                        val counted = !keepsPlaces
                        addCloseFutureListener {
                            open.decrementAndGet()
                            if (counted) takenOn(session).decrementAndGet()
                        }
                        return super.doInit(buffer)
                    }
                }
            })
            commandFactory = CommandFactory { _, name ->
                object : Command {
                    private lateinit var exit: ExitCallback
                    private lateinit var input: InputStream
                    override fun setInputStream(input: InputStream) { this.input = input }
                    override fun setErrorStream(error: OutputStream) = Unit
                    override fun setOutputStream(out: OutputStream) = Unit
                    override fun setExitCallback(callback: ExitCallback) { exit = callback }
                    override fun start(channel: ChannelSession, env: Environment) {
                        started += name
                        if (keepsPlaces && name != "quick" && name != "answer") takenOn(channel.session).incrementAndGet()
                        if (name == "quick" || name == "answer") exit.onExit(0) else running += Running(name, exit, input)
                    }
                    override fun destroy(channel: ChannelSession) = Unit
                }
            }
        }
    }

    private fun with(limit: Int = 9, block: suspend CoroutineScope.(Computer, HerdrSsh, Any) -> Unit) = runBlocking {
        val computer = Computer(limit)
        computer.server.use {
            computer.server.start()
            val ssh = HerdrSsh(
                host = "127.0.0.1", port = computer.server.port, user = "fixture", credentials = Credentials(null, "fixture"),
                pinnedFingerprint = sha256Fingerprint(computer.hostKey.public), keystoreKey = { null }, networkType = { "test" },
            )
            try {
                assertEquals(0, ssh.exec("quick", timeoutSeconds = 5).exit)
                computer.waitFor { computer.open.get() == 0 }
                block(computer, ssh, checkNotNull(ssh.connectionIdentity))
            } finally {
                ssh.close()
            }
        }
    }

    /** One read's captured result: its exit, or the failure that ended it. */
    private data class ReadOutcome(val index: Int, val exit: Int?, val error: Throwable?)

    @Test fun sixReadsLeaveTwoPlacesAndExtraReadsWaitOnTheSameSocket() = with { computer, ssh, identity ->
        val reads = List(6) { async { ssh.execInputNow("read", ByteArray(0), 30, identity) } }
        computer.waitFor { computer.runningCount("read") == 6 }
        val queued = async { ssh.execInputNow("quick", null, 5, identity, optional = true) }
        val send = async { ssh.execNow("send", 30, identity, WritePermit()) }
        val pane = async { withContext(OpenPane) { ssh.exec("pane") } }
        computer.waitFor { computer.occupied() == 8 }
        assertTrue(send.isActive && pane.isActive && queued.isActive)
        assertEquals(0, computer.refused.get())
        computer.end("read")
        assertEquals(0, queued.await().exit)
        computer.end("send")
        computer.end("pane")
        assertEquals(0, send.await().exit)
        assertEquals(0, pane.await().exit)
        repeat(5) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
        assertSame(identity, ssh.socketIdentity)
    }

    @Test fun aReadNoLongerWantedWhileQueuedDoesNotRunOrDropTheLink() = with { computer, ssh, identity ->
        val reads = List(6) { async { ssh.execInputNow("read", ByteArray(0), 30, identity) } }
        computer.waitFor { computer.runningCount("read") == 6 }
        val checked = kotlinx.coroutines.CompletableDeferred<Unit>()
        val wanted = java.util.concurrent.atomic.AtomicBoolean(true)
        val queued = async {
            runCatching {
                withContext(StillWanted { checked.complete(Unit); wanted.get() }) {
                    ssh.execInput("obsolete", byteArrayOf(), 5, identity)
                }
            }.exceptionOrNull()
        }
        withTimeout(5000) { checked.await() }
        wanted.set(false)
        computer.end("read")
        assertTrue(queued.await() is StillWanted.No)
        assertFalse("obsolete" in computer.started)
        assertSame(identity, ssh.socketIdentity)
        repeat(5) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun anAnswerWaitsForAChannelAndGoesOutOnce() = with(limit = 3) { computer, ssh, identity ->
        val reads = List(3) { i ->
            async {
                try {
                    ReadOutcome(i, ssh.execInputNow("read", ByteArray(0), 30, identity).exit, null)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    ReadOutcome(i, null, e)
                }
            }
        }
        // The first refusal tells the app how many channels this server takes.
        computer.waitFor { computer.runningCount("read") == 3 && computer.occupied() == 3 }
        val permit = WritePermit()
        val trace = SendTrace()
        val answer = async { withContext(trace) { ssh.execNow("answer", 30, identity, permit) } }
        computer.waitFor { computer.refused.get() > 0 }
        assertFalse("nothing was sent yet", permit.submitted || trace.started || "answer" in computer.started)
        computer.end("read")
        assertEquals(0, answer.await().exit)
        assertTrue(permit.submitted)
        assertEquals("the answer ran once", 1, computer.started.count { it == "answer" })
        assertSame(identity, ssh.connectionIdentity)
        repeat(2) { computer.end("read") }
        assertEquals(1, computer.refused.get())
        assertEquals(3, ssh.mostChannels)
        assertSame(identity, ssh.socketIdentity)
        // Each read captured its own result, so a failure names its index; cancellation still propagates.
        val outcomes = reads.map { it.await() }
        val summary = outcomes.joinToString("; ") { r ->
            "read ${r.index} " + (r.error?.let { "failed ${it.javaClass.simpleName}: ${it.message}" } ?: "exit ${r.exit}")
        }
        assertTrue("read outcomes: $summary", outcomes.all { it.error == null && it.exit == 0 })
    }

    /** 2.3.4 (the user: "refused to send an answer because it said the computer has as many tasks as it can take, never refuse"). */
    @Test fun anAnswerWithSixReadsGoesOutOnceOnTheSameConnection() = with { computer, ssh, identity ->
        val reads = List(6) { async { ssh.execInputNow("read", ByteArray(0), 30, identity) } }
        computer.waitFor { computer.started.size == 7 }
        val permit = WritePermit()
        val answer = ssh.execNow("answer", 30, identity, permit)
        assertEquals(0, answer.exit)
        assertTrue(permit.submitted)
        assertEquals("once", 1, computer.started.count { it == "answer" })
        assertSame("the same link for the app's checks", identity, ssh.connectionIdentity)
        assertTrue("the reads in flight go on", reads.all { it.isActive })
        assertEquals("the next answer of the same link", 0, ssh.execNow("answer", 5, identity, WritePermit()).exit)
        repeat(6) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun anAnswerTakenBackWhileItWaitsForAChannelIsNotSent() = with(limit = 3) { computer, ssh, identity ->
        val reads = List(3) { async { ssh.execInputNow("read", ByteArray(0), 30, identity) } }
        computer.waitFor { computer.started.size == 4 }
        val permit = WritePermit()
        val answer = async { runCatching { ssh.execNow("answer", 30, identity, permit) }.exceptionOrNull() }
        computer.waitFor { computer.refused.get() > 0 }
        assertTrue("the app was locked", permit.revoke())
        computer.end("read")
        assertTrue(answer.await() is com.billmongan.herdrdroid.herdr.WriteRevoked)
        assertFalse("answer" in computer.started)
        repeat(2) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun placesThatNeverComeFreeGetANewConnection() = with { computer, ssh, identity ->
        computer.keepsPlaces = true
        List(9) { async { ssh.execInputNow("left", ByteArray(0), 1, identity) } }.forEach { assertEquals(-2, it.await().exit) }
        assertEquals("a read, the first time", 0, ssh.exec("quick", timeoutSeconds = 5).exit)
        repeat(5) { assertEquals(0, ssh.exec("quick", timeoutSeconds = 5).exit) }
        assertEquals("a send", 0, ssh.execNow("answer", 5, ssh.connectionIdentity).exit)
        computer.waitFor { computer.server.activeSessions.size == 1 }
    }

    @Test fun aSendInFlightIsFinishedBeforeItsConnectionCloses() = with { computer, ssh, identity ->
        computer.keepsPlaces = true
        List(8) { async { ssh.execInputNow("left", ByteArray(0), 1, identity) } }.forEach { assertEquals(-2, it.await().exit) }
        val send = async { ssh.execNow("send", 60, identity, WritePermit()) }
        computer.waitFor { "send" in computer.started }
        val read = async { ssh.exec("quick", timeoutSeconds = 5) }
        computer.waitFor { computer.refused.get() > 0 }
        assertTrue("the send is still running", send.isActive)
        computer.end("send")
        assertEquals(0, send.await().exit)
        assertEquals(0, read.await().exit)
        assertEquals("the send ran once", 1, computer.started.count { it == "send" })
        computer.waitFor { computer.server.activeSessions.size == 1 }
    }

    // ---- 2.3.4: places are kept free for what the user does ----

    private fun CoroutineScope.follow(ssh: HerdrSsh, identity: Any) = async { ssh.execStream("follow", ByteArray(0), identity) {} }

    @Test fun slowFollowClosesShareTwoWorkersAcrossServers() {
        val workers = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val done = CountDownLatch(8)
        try {
            repeat(8) {
                followClosers.execute {
                    workers.add(Thread.currentThread())
                    started.countDown()
                    try { release.await(10, TimeUnit.SECONDS) } finally { done.countDown() }
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
        } finally { release.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(2, workers.size)
    }

    @Test fun aFollowGivesItsPlaceToAnAnswer() = with(limit = 10) { computer, ssh, identity ->
        val follow = follow(ssh, identity)
        computer.waitFor { "follow" in computer.started }
        val reads = List(7) { async { withContext(OpenPane) { ssh.execInputNow("read", ByteArray(0), 60, identity) } } }
        computer.waitFor { computer.runningCount("read") == 7 }
        assertEquals(0, ssh.execNow("answer", 30, identity, WritePermit()).exit)
        assertEquals("it ended without an error", -3, follow.await())
        assertEquals("the app knew that there was no place", 0, computer.refused.get())
        assertTrue(reads.all { it.isActive })
        assertEquals("no new connection was needed", 1, computer.server.activeSessions.size)
        repeat(7) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun aLongWaitGivesItsPlaceTooAndSaysThatItHasNoAnswer() = with(limit = 10) { computer, ssh, identity ->
        val wait = async { ssh.execInputNow("wait", ByteArray(0), 60, identity, gives = true) }
        computer.waitFor { "wait" in computer.started }
        val reads = List(7) { async { withContext(OpenPane) { ssh.execInputNow("read", ByteArray(0), 60, identity) } } }
        computer.waitFor { computer.runningCount("read") == 7 }
        assertEquals(0, ssh.execNow("answer", 30, identity, WritePermit()).exit)
        assertEquals(-3, wait.await().exit)
        assertSame(identity, ssh.connectionIdentity)
        repeat(7) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun followsLeaveTwoPlacesFree() = with(limit = 10) { computer, ssh, identity ->
        val follows = List(6) { follow(ssh, identity) }
        computer.waitFor { computer.runningCount("follow") == 6 }
        assertEquals(listOf(-3, -3), List(2) { ssh.execStream("follow", ByteArray(0), identity) {} })
        assertEquals(0, computer.refused.get())
        assertEquals(0, ssh.execNow("answer", 5, identity, WritePermit()).exit)
        assertTrue("nothing had to give way", follows.all { it.isActive })
        follows.forEach { it.cancel() }
    }

    /** A message is held and its pane is read again, so it is refused at once. The place is free for its next try. */
    @Test fun aMessageThatFindsNoPlaceMakesRoomForItsNextTry() = with(limit = 10) { computer, ssh, identity ->
        val follow = follow(ssh, identity)
        computer.waitFor { "follow" in computer.started }
        val reads = List(7) { async { withContext(OpenPane) { ssh.execInputNow("read", ByteArray(0), 60, identity) } } }
        computer.waitFor { computer.runningCount("read") == 7 }
        val first = WritePermit()
        assertEquals(-3, withContext(ChannelNow.MARK) { ssh.execNow("answer", 30, identity, first) }.exit)
        assertFalse(first.submitted)
        assertEquals(-3, follow.await())
        assertEquals(0, withContext(ChannelNow.MARK) { ssh.execNow("answer", 30, identity, WritePermit()) }.exit)
        assertEquals(1, computer.started.count { it == "answer" })
        repeat(7) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun aProgramThatThePersonStartsAtATerminalGetsAPlaceToo() = with { computer, ssh, identity ->
        val reads = List(7) { async { withContext(OpenPane) { ssh.execInputNow("read", ByteArray(0), 60, identity) } } }
        computer.waitFor { computer.runningCount("read") == 7 }
        val typed = kotlinx.coroutines.channels.Channel<String>()
        assertEquals(0, ssh.execTerminal("answer", identity, typed, pty = false) {})
        assertEquals(1, computer.started.count { it == "answer" })
        repeat(7) { computer.end("read") }
        reads.forEach { assertEquals(0, it.await().exit) }
    }

    @Test fun aComputerThatTakesTwoAtOnceIsLearned() = with(limit = 2) { computer, ssh, identity ->
        val follow = follow(ssh, identity)
        computer.waitFor { "follow" in computer.started }
        val read = async { ssh.execInputNow("read", ByteArray(0), 60, identity) }
        computer.waitFor { computer.runningCount("read") == 1 }
        assertEquals(0, ssh.execNow("answer", 30, identity, WritePermit()).exit)
        assertEquals(-3, follow.await())
        assertEquals(2, ssh.mostChannels)
        val before = computer.refused.get()
        assertEquals("the second place is kept for an answer", -3, ssh.execStream("follow", ByteArray(0), identity) {})
        assertEquals(0, ssh.execNow("answer", 30, identity, WritePermit()).exit)
        assertEquals("no refusal any more", before, computer.refused.get())
        assertTrue(read.isActive)
        computer.end("read")
        assertEquals(0, read.await().exit)
    }

    @Test fun aWaitingAnswerTakesTheNextChannelBeforeBackgroundPolls() = with(limit = 1) { computer, ssh, identity ->
        val reading = async { ssh.execInputNow("read", ByteArray(0), 30, identity) }
        computer.waitFor { computer.runningCount("read") == 1 }
        val answer = async { ssh.execNow("answer", 30, identity, WritePermit()) }
        computer.waitFor { computer.refused.get() > 0 && ssh.mostChannels == 1 }
        val poll = async { ssh.execInputNow("quick", null, 5, identity, optional = true) }
        computer.end("read")
        assertEquals(0, reading.await().exit)
        assertEquals(0, answer.await().exit)
        assertEquals(0, poll.await().exit)
        assertEquals(listOf("quick", "read", "answer", "quick"), computer.started)
        assertSame(identity, ssh.socketIdentity)
    }

    @Test fun cancellingAnAnswerReleasesItsPlaceForAPoll() = with(limit = 1) { computer, ssh, identity ->
        val reading = async { ssh.execInputNow("read", ByteArray(0), 30, identity) }
        computer.waitFor { computer.runningCount("read") == 1 }
        val permit = WritePermit()
        val answer = async { ssh.execNow("answer", 30, identity, permit) }
        computer.waitFor { computer.refused.get() > 0 && ssh.mostChannels == 1 }
        answer.cancel()
        answer.join()
        computer.end("read")
        assertEquals(0, reading.await().exit)
        val poll = withTimeout(5_000) { ssh.execInputNow("quick", null, 5, identity, optional = true) }
        assertEquals(0, poll.exit)
        assertFalse(permit.submitted)
        assertFalse("answer" in computer.started)
    }

    @Test fun aComputerThatTakesOneAtATimeStillGetsEachAnswerOnce() = with(limit = 1) { computer, ssh, identity ->
        val read = async { ssh.execInputNow("read", ByteArray(0), 60, identity) }
        computer.waitFor { computer.runningCount("read") == 1 }
        val answers = List(2) { async { ssh.execNow("answer", 30, identity, WritePermit()) } }
        computer.waitFor { computer.refused.get() > 0 }
        assertTrue("the read goes on", read.isActive)
        computer.end("read")
        answers.forEach { assertEquals(0, it.await().exit) }
        assertEquals(2, computer.started.count { it == "answer" })
        assertSame(identity, ssh.socketIdentity)
        assertEquals(0, read.await().exit)
    }

    /** Only a replacement by the app itself is the same link. One that was reset is another, and an answer bound to the old one stays unsent. */
    @Test fun aConnectionThatEndedIsNoLongerTheSameLink() = with { computer, ssh, identity ->
        ssh.reset()
        assertNull(ssh.connectionIdentity)
        assertEquals(0, ssh.exec("quick", timeoutSeconds = 5).exit)
        val permit = WritePermit()
        assertTrue(runCatching { ssh.execNow("answer", 5, identity, permit) }.exceptionOrNull() is ConnectionChanged)
        assertFalse(permit.submitted)
        assertFalse("answer" in computer.started)
    }
}
