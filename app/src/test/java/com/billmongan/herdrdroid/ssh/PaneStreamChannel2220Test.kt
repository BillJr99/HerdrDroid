package com.billmongan.herdrdroid.ssh

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.20: the pane stream holds a channel of its own. A computer with none free refuses it, and the link and its other commands go on. */
class PaneStreamChannel2220Test {
    @Test fun aRefusedStreamLeavesTheLinkAloneAndRunsOnceAChannelIsFree() = runBlocking {
        val open = AtomicInteger()
        val reads = CopyOnWriteArrayList<ExitCallback>()
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = KeyPairProvider.wrap(key)
            passwordAuthenticator = PasswordAuthenticator { user, _, _ -> user == "fixture" }
            channelFactories = listOf(object : ChannelFactory {
                override fun getName() = "session"
                override fun createChannel(session: Session): Channel = object : ChannelSession() {
                    override fun doInit(buffer: Buffer): OpenFuture {
                        if (open.get() >= 2) return DefaultOpenFuture(this, this).also {
                            it.setException(SshChannelOpenException(0L, SshConstants.SSH_OPEN_RESOURCE_SHORTAGE, "no more sessions"))
                        }
                        open.incrementAndGet()
                        addCloseFutureListener { open.decrementAndGet() }
                        return super.doInit(buffer)
                    }
                }
            })
            commandFactory = CommandFactory { _, name ->
                object : Command {
                    private lateinit var exit: ExitCallback
                    private lateinit var out: OutputStream
                    override fun setInputStream(input: InputStream) = Unit
                    override fun setErrorStream(error: OutputStream) = Unit
                    override fun setOutputStream(out: OutputStream) { this.out = out }
                    override fun setExitCallback(callback: ExitCallback) { exit = callback }
                    override fun start(channel: ChannelSession, env: Environment) {
                        if ("__panes__" !in name) { reads += exit; return }
                        out.write("{\"ready\":0}\n".toByteArray())
                        out.flush()
                        exit.onExit(0)
                    }
                    override fun destroy(channel: ChannelSession) = Unit
                }
            }
        }
        suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(10) }
        server.use {
            server.start()
            val ssh = HerdrSsh(host = "127.0.0.1", port = server.port, user = "fixture", credentials = Credentials(null, "fixture"),
                pinnedFingerprint = sha256Fingerprint(key.public), keystoreKey = { null }, networkType = { "test" })
            try {
                val first = async { ssh.exec("read") }
                until { reads.size == 1 }
                val link = checkNotNull(ssh.connectionIdentity)
                val second = async { ssh.execInputNow("read", ByteArray(0), 30, link) }
                until { reads.size == 2 }
                val lines = CopyOnWriteArrayList<String>()
                suspend fun stream() = Herdr(ssh, "herdr").streamPanes(1, 1, emptyMap(), "x", ByteArray(0)) { lines += it }
                assertEquals(NO_CHANNEL, stream())
                assertSame(link, ssh.connectionIdentity)
                assertTrue(first.isActive && second.isActive)
                reads[0].onExit(0)
                assertEquals(0, first.await().exit)
                until { open.get() == 1 }
                // 2.3.4: the last place is kept for what the user sends.
                assertEquals(NO_CHANNEL, stream())
                reads[1].onExit(0)
                assertEquals(0, second.await().exit)
                until { open.get() == 0 }
                assertEquals(0, stream())
                assertEquals(listOf("{\"ready\":0}"), lines)
                assertSame(link, ssh.connectionIdentity)
                val client = link as net.schmizz.sshj.SSHClient
                val replace = HerdrSsh::class.java.getDeclaredMethod("replace", net.schmizz.sshj.SSHClient::class.java, Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                var delivered = false
                ssh.execStream("__panes__", ByteArray(0), link) {
                    delivered = true
                    replace.invoke(ssh, client, false)
                    assertTrue("active stream was disconnected", client.isConnected)
                }
                assertTrue(delivered)
                until { !client.isConnected }
            } finally {
                ssh.close()
            }
        }
    }
}
