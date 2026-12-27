package net.schmizz.sshj.connection.channel

import net.schmizz.concurrent.Event
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.connection.ConnectionException
import net.schmizz.sshj.connection.channel.direct.SessionChannel
import net.schmizz.sshj.transport.TransportException

/**
 * SSHJ 0.39.0 already serializes transport writes, including rekey. Its data and EOF writers use
 * the channel's close lock too, but sendChannelRequest does not. Use that same package-private
 * guard for exec, PTY and signal. Waiting for the reply must happen outside the lock.
 */
internal class GuardedSession(client: SSHClient) : SessionChannel(client.connection, client.remoteCharset) {
    override fun sendChannelRequest(
        type: String, wantReply: Boolean, payload: Buffer.PlainBuffer?,
    ): Event<ConnectionException>? {
        var response: Event<ConnectionException>? = null
        if (!(this as AbstractChannel).whileOpen {
                response = super.sendChannelRequest(type, wantReply, payload)
            }) throw TransportException("SSH channel closed")
        return response
    }
}
