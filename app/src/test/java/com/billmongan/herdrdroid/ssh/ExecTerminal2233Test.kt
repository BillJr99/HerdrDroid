package com.billmongan.herdrdroid.ssh

import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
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
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.33: a program at a terminal of its own over the app's connection, against a real SSH server on this machine. */
class ExecTerminal2233Test {
    private class Asks(private val closed: CompletableDeferred<Unit>) : Command {
        private lateinit var input: InputStream
        private lateinit var output: OutputStream
        private lateinit var exit: ExitCallback
        override fun setInputStream(input: InputStream) { this.input = input }
        override fun setErrorStream(error: OutputStream) = Unit
        override fun setOutputStream(out: OutputStream) { output = out }
        override fun setExitCallback(callback: ExitCallback) { exit = callback }
        override fun start(channel: ChannelSession, env: Environment) {
            thread(isDaemon = true) {
                // The type of the terminal is there only when one was asked for.
                output.write("on ${env.env[Environment.ENV_TERM]}: ".toByteArray()); output.flush()
                val line = runCatching { input.bufferedReader().readLine() }.getOrNull() ?: return@thread
                output.write("got $line".toByteArray()); output.flush()
                exit.onExit(7)
            }
        }
        override fun destroy(channel: ChannelSession) { closed.complete(Unit) }
    }

    private fun session(test: suspend (HerdrSsh, CompletableDeferred<Unit>) -> Unit) = runBlocking {
        val closed = CompletableDeferred<Unit>()
        val hostKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"; port = 0
            keyPairProvider = KeyPairProvider.wrap(hostKey)
            passwordAuthenticator = PasswordAuthenticator { user, _, _ -> user == "fixture" }
            commandFactory = CommandFactory { _, _ -> Asks(closed) }
        }.use { server ->
            server.start()
            val ssh = HerdrSsh(host = "127.0.0.1", port = server.port, user = "fixture", credentials = Credentials(null, "fixture"),
                pinnedFingerprint = sha256Fingerprint(hostKey.public), keystoreKey = { null }, networkType = { "test" })
            try { withTimeout(20_000) { test(ssh, closed) } } finally { ssh.close() }
        }
    }

    @Test fun itHasATerminalShowsAnUnfinishedLineAndGetsWhatIsTyped() = session { ssh, _ ->
        val connection = ssh.openOnly()
        val typed = Channel<String>(Channel.UNLIMITED)
        val text = StringBuffer()
        val asked = CompletableDeferred<Unit>()
        kotlinx.coroutines.coroutineScope {
            val exit = async { ssh.execTerminal("ask", connection, typed) { text.append(it); if (text.endsWith(": ")) asked.complete(Unit) } }
            asked.await()
            assertEquals("on dumb: ", text.toString())
            typed.send("yes")
            assertEquals(7, exit.await())
        }
        assertEquals("on dumb: got yes", text.toString())
    }

    @Test fun closingItEndsItsChannel() = session { ssh, closed ->
        val connection = ssh.openOnly()
        val asked = CompletableDeferred<Unit>()
        kotlinx.coroutines.coroutineScope {
            val job = async { ssh.execTerminal("ask", connection, Channel()) { asked.complete(Unit) } }
            asked.await()
            job.cancel()
            job.join()
            closed.await()
            assertTrue(job.isCancelled)
        }
    }

    @Test fun itNeverOpensAnotherConnection() = session { ssh, _ ->
        ssh.openOnly()
        assertTrue(runCatching { ssh.execTerminal("ask", Any(), Channel()) {} }.exceptionOrNull() is ConnectionChanged)
    }
}
