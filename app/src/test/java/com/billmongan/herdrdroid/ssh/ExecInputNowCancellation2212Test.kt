package com.billmongan.herdrdroid.ssh

import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.keyprovider.KeyPairProvider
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

class ExecInputNowCancellation2212Test {
    @Test
    fun cancellationClosesAnInFlightWaitAndKeepsTheSiblingConnection() = runBlocking {
        val waitOpened = CompletableDeferred<Any>()
        val waitClosed = CompletableDeferred<Unit>()
        val siblingConnection = CompletableDeferred<Any>()
        val hostKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = KeyPairProvider.wrap(hostKey)
            passwordAuthenticator = PasswordAuthenticator { user, _, _ -> user == "fixture" }
            commandFactory = CommandFactory { _, name ->
                object : Command {
                    private lateinit var input: InputStream
                    private lateinit var output: OutputStream
                    private lateinit var exit: ExitCallback

                    override fun setInputStream(input: InputStream) { this.input = input }
                    override fun setErrorStream(error: OutputStream) = Unit
                    override fun setOutputStream(out: OutputStream) { output = out }
                    override fun setExitCallback(callback: ExitCallback) { exit = callback }

                    override fun start(channel: ChannelSession, env: Environment) {
                        when (name) {
                            "wait-fixture" -> {
                                thread(isDaemon = true, name = "fixture-wait-input") {
                                    // Wait for the stdin payload so cancellation occurs after the
                                    // exec request was acknowledged and the command is running.
                                    val payload = input.readNBytes(2).toString(Charsets.UTF_8)
                                    if (payload == "{}") waitOpened.complete(channel.session)
                                    else waitOpened.completeExceptionally(AssertionError("Missing wait input"))
                                }
                            }
                            "sibling-fixture" -> {
                                siblingConnection.complete(channel.session)
                                output.write("ready\n".toByteArray())
                                output.flush()
                                exit.onExit(0)
                            }
                            else -> exit.onExit(127)
                        }
                    }

                    override fun destroy(channel: ChannelSession) {
                        if (name == "wait-fixture") waitClosed.complete(Unit)
                    }
                }
            }
        }
        server.use {
            server.start()
            val ssh = HerdrSsh(
                host = "127.0.0.1", port = server.port, user = "fixture",
                credentials = Credentials(null, "fixture"),
                pinnedFingerprint = sha256Fingerprint(hostKey.public), keystoreKey = { null },
                vpnAuto = { false }, networkType = { "test" },
                cellularAuto = { false }, overCellular = { false }, wifiAuto = { false },
            )
            try {
                assertEquals(ExecResult(0, "ready\n", ""), ssh.exec("sibling-fixture", timeoutSeconds = 5))
                val identity = checkNotNull(ssh.connectionIdentity)
                val waiting = launch { ssh.execInputNow("wait-fixture", "{}".toByteArray(), 32, identity) }
                val serverConnection = withTimeout(5_000) { waitOpened.await() }
                waiting.cancel()
                withTimeout(3_000) {
                    waitClosed.await()
                    waiting.join()
                }
                assertTrue(waiting.isCancelled)
                assertSame(identity, ssh.connectionIdentity)
                assertEquals(ExecResult(0, "ready\n", ""), ssh.exec("sibling-fixture", timeoutSeconds = 5))
                assertSame(identity, ssh.connectionIdentity)
                assertSame(serverConnection, siblingConnection.await())
            } finally {
                ssh.close()
            }
        }
    }
}
