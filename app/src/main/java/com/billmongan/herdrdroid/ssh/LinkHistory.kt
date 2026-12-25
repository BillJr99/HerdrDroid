package com.billmongan.herdrdroid.ssh

import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.LinkDiag
import net.schmizz.sshj.common.DisconnectReason
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/** Per socket. Only fixed operation names and encrypted packet sizes ever enter the log. */
internal class LinkHistory {
    val channels = AtomicInteger()
    @Volatile var requested: End? = null
    private val recent = ArrayDeque<String>()
    enum class End { SERVER, NETWORK, APP, GARBLED, UNKNOWN }
    enum class Operation { REKEY, OPEN, FORWARD, CANCEL, CLOSE }

    @Synchronized private fun record(event: String) {
        if (recent.size == 20) recent.removeFirst()
        recent.addLast(event)
    }

    fun mark(op: Operation) = record(op.name)
    @Synchronized fun operations() = recent.joinToString(",")

    // SSHJ already holds its transport write lock around encode, write and flush. Keep the
    // socket boundary ordered too, without ever holding a lock while waiting for a rekey.
    fun writer(out: OutputStream) = object : OutputStream() {
        @Synchronized override fun write(b: Int) { record("1"); out.write(b) }
        @Synchronized override fun write(bytes: ByteArray, off: Int, len: Int) {
            record(if (Thread.currentThread().isInterrupted) "interrupted-$len" else len.toString())
            out.write(bytes, off, len)
        }
        @Synchronized override fun flush() = out.flush()
        @Synchronized override fun close() = out.close()
    }

    fun cause(reason: DisconnectReason?, detail: String?): End {
        val text = detail.orEmpty()
        return when {
            reason == DisconnectReason.MAC_ERROR || text.contains("bad packet length", true) ||
                text.contains("connection corrupted", true) || text.contains("invalid packet length", true) -> End.GARBLED
            requested != null -> checkNotNull(requested)
            reason == DisconnectReason.CONNECTION_LOST || text.contains("timed out", true) ||
                text.contains("network is unreachable", true) -> End.NETWORK
            reason == DisconnectReason.BY_APPLICATION || reason == DisconnectReason.PROTOCOL_ERROR ||
                text.contains("encountered EOF", true) -> End.SERVER
            else -> End.UNKNOWN
        }
    }

    fun report(server: String?, reason: DisconnectReason?, detail: String?) {
        val end = cause(reason, detail)
        val drops = SshCounts.ended(server, end != End.APP)
        DiagLog.log("link", "server=${LinkDiag.serverTag(server)} end=$end reason=$reason " +
            "links=${SshCounts.openNow(server)} channels=${channels.get()} drops_today=$drops outgoing=${operations()}", server)
    }
}
