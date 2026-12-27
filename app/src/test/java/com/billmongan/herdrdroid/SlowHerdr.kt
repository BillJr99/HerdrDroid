package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.HOLDS_MARK
import com.billmongan.herdrdroid.ssh.sha256Fingerprint
import com.billmongan.herdrdroid.store.Server
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.json.JSONArray
import org.json.JSONObject

/**
 * SIMULATION of a far computer: a real SSH server on this machine behind a proxy that holds every byte back for half of
 * [rttMs] each way, and a made-up herdr with [count] Claude panes. The computer itself answers at once and the link has
 * no bandwidth limit, so a time measured here is round trips and the app's own waits only.
 */
internal class SlowHerdr(private val rttMs: Long, count: Int = 10) : AutoCloseable {
    class Pane(val id: String, val terminal: String, @Volatile var status: String, @Volatile var screen: String, @Volatile var log: List<String>)

    val panes = CopyOnWriteArrayList((1..count).map { n ->
        Pane("w1:p$n", "t$n", if (n % 2 == 0) "working" else "idle", "● Output of pane $n\n\n  Row two of pane $n",
            List(20) { "Pane $n, message $it. " + "Words of the reply. ".repeat(6) })
    })
    @Volatile var onQuota: () -> Unit = {}
    @Volatile var extraAnswer: ((String) -> Pair<Int, String>?)? = null
    val accepts = java.util.concurrent.atomic.AtomicInteger()
    val commands = CopyOnWriteArrayList<String>()
    @Volatile var onCommand: ((Any, String) -> Unit)? = null
    /** Every byte the phone was sent, with SSH's own. */
    val toPhone = AtomicLong()
    val fromPhone = AtomicLong()
    /** How `pane_stream.py` learns of a turned status: at its next half-second tick, or (2.2.33) from herdr's events. */
    @Volatile var events = true
    private val lock = Object()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "slow-herdr").apply { isDaemon = true } }
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val hostKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val sshd = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"; port = 0
        keyPairProvider = KeyPairProvider.wrap(hostKey)
        passwordAuthenticator = PasswordAuthenticator { user, _, _ -> user == "fixture" }
        commandFactory = CommandFactory { _, name -> Run(name) }
        start()
    }
    private val proxy = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true, name = "slow-proxy") {
            while (!proxy.isClosed) {
                val phone = runCatching { proxy.accept() }.getOrNull() ?: break
                accepts.incrementAndGet()
                val far = Socket("127.0.0.1", sshd.port)
                listOf(phone, far).forEach { it.tcpNoDelay = true; sockets += it }
                late(phone, far, fromPhone); late(far, phone, toPhone)
            }
        }
    }

    val server = Server(id = "fixture-slow", name = "Fixture", host = "127.0.0.1", port = proxy.localPort, user = "fixture",
        herdrPath = "/fixture/herdr", fingerprint = sha256Fingerprint(hostKey.public), backend = "tui")

    fun pane(id: String) = panes.first { it.id == id }
    /** Something changed at the computer. */
    fun change(block: () -> Unit) = synchronized(lock) { block(); lock.notifyAll() }
    /** SIMULATION of a dropped link: every open connection ends. */
    fun drop() = sockets.forEach { runCatching { it.close() } }

    /** Passes bytes on in order, each half a round trip late. */
    private fun late(from: Socket, to: Socket, count: AtomicLong) {
        val queue = LinkedBlockingQueue<Pair<Long, ByteArray>>()
        thread(isDaemon = true) {
            val buf = ByteArray(64 * 1024)
            runCatching { while (true) { val n = from.getInputStream().read(buf); if (n < 0) break; count.addAndGet(n.toLong()); queue += System.nanoTime() to buf.copyOf(n) } }
            queue += System.nanoTime() to ByteArray(0)
        }
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val (at, bytes) = queue.take()
                    val wait = at + rttMs * 500_000 - System.nanoTime()
                    if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
                    if (bytes.isEmpty()) break
                    to.getOutputStream().write(bytes)
                }
            }
            runCatching { to.close() }; runCatching { from.close() }
        }
    }

    /** How many of the next pane streams end at once with an error, as one does that never got going. */
    val failStreams = java.util.concurrent.atomic.AtomicInteger()

    private inner class Run(private val command: String) : Command {
        private lateinit var out: OutputStream
        private lateinit var exit: ExitCallback
        @Volatile private var over = false
        private lateinit var input: InputStream
        override fun setInputStream(input: InputStream) { this.input = input }
        override fun setErrorStream(error: OutputStream) = Unit
        override fun setOutputStream(out: OutputStream) { this.out = out }
        override fun setExitCallback(callback: ExitCallback) { exit = callback }
        override fun destroy(channel: ChannelSession) { over = true; synchronized(lock) { lock.notifyAll() } }
        override fun start(channel: ChannelSession, env: Environment) {
            onCommand?.invoke(channel.session, command)
            commands += command
            pool.execute {
                val status = runCatching { answer() }.getOrDefault(1)
                if (!over) runCatching { exit.onExit(status) }
            }
        }

        private fun say(text: String) { out.write(text.toByteArray()); out.flush() }

        private fun answer(): Int {
            // Python reads the whole script before it runs. Closing the channel with it still on its way ends the SSH connection.
            if (" attach " in command && "NamedTemporaryFile" in command) {
                say("ready\n")
                val frames = java.io.DataInputStream(input)
                val hash = java.security.MessageDigest.getInstance("SHA-256")
                var size = 0L
                while (true) {
                    val n = frames.readInt()
                    if (n == 0) break
                    require(n in 1..65536)
                    hash.update(ByteArray(n).also { frames.readFully(it) })
                    size += n
                }
                check(frames.readLong() == size)
                check(hash.digest().contentEquals(ByteArray(32).also { frames.readFully(it) }))
            } else if ("sys.stdin" in command || ".herdrdroid/inbox" in command) input.readBytes()
            extraAnswer?.invoke(command)?.let { (code, text) ->
                if (text.isNotEmpty()) say(text)
                return code
            }
            when {
                "@@detect" in command -> say("@@detect 1 1 0 0 \n")
                "'--version'" in command || command.endsWith("--version") -> say("herdr 0\n")
                "__panes__" in command -> return if (failStreams.getAndDecrement() > 0) 1 else stream()
                "__follow__" in command -> return follow()
                "transcript.py" in command && "\"pane\":\"" in command -> say(log(paneOf(command)) + "\n")
                "'agent' 'wait'" in command || " agent wait " in command -> return waitForStatus()
                "'pane' 'list'" in command -> say(list())
                "@@herdrdroid@@" in command -> Regex("""@@herdrdroid@@([^']+)'""").findAll(command).forEach {
                    say("@@herdrdroid@@${it.groupValues[1]}\n${pane(it.groupValues[1]).screen}\n")
                }
                "'pane' 'read'" in command -> say(pane(Regex("""'read' '([^']+)'""").find(command)!!.groupValues[1]).screen + "\n")
                "'pane' 'get'" in command -> say("""{"result":{"pane":${json(pane(Regex("""'get' '([^']+)'""").find(command)!!.groupValues[1]))}}}""")
                "fixture-pane-quota" in command -> { onQuota(); say("{}") }
                command == "true" -> Unit
                else -> return 1
            }
            return 0
        }

        private fun paneOf(c: String) = pane(Regex(""""pane":"([^"]+)"""").find(c)!!.groupValues[1])

        private fun waitForStatus(): Int = synchronized(lock) {
            val before = panes.associate { it.id to it.status }
            val end = System.nanoTime() + 25_000_000_000L
            while (!over && System.nanoTime() < end) {
                panes.firstOrNull { it.status != before[it.id] }?.let { say("@@chg ${it.id}\n"); return 0 }
                lock.wait(500)
            }
            1
        }

        private fun follow(): Int {
            val p = paneOf(command)
            say(log(p) + "\n")
            var sent = p.log
            while (!over) synchronized(lock) { if (p.log != sent) { sent = p.log; say(log(p) + "\n") } else lock.wait(300) }
            return 0
        }

        private fun stream(): Int {
            val began = System.nanoTime()
            fun ms() = (System.nanoTime() - began) / 1_000_000
            val held = HashMap<String, String>()
            val known = Regex("""'(\{.*?\})'""").find(command)?.groupValues?.get(1)?.let(::JSONObject) ?: JSONObject()
            val slow = Regex("""__panes__ \d+ (\d+)""").find(command)!!.groupValues[1].toLong()
            var ready = false
            var spoke = 0L
            while (!over) {
                for (p in panes) {
                    val rows = p.screen.lines()
                    val digest = Integer.toHexString((p.screen + p.terminal).hashCode())
                    if (held.put(p.id, p.status + digest) == p.status + digest) continue
                    val o = JSONObject().put("n", ms()).put("p", p.id).put("t", p.terminal).put("a", "").put("g", "claude")
                        .put("s", p.status).put("d", digest).put("h", rows.size)
                    if (!ready && known.optString(p.id) == digest) o.put("same", true) else o.put("f", 0).put("k", 0).put("r", JSONArray(rows))
                    say("$o\n"); spoke = ms()
                }
                if (!ready) { ready = true; say("{\"ready\":${panes.size}}\n") }
                else if (ms() - spoke > 5_000 * slow) { say("{\"n\":${ms()}}\n"); spoke = ms() }
                if (events) synchronized(lock) { if (panes.all { held[it.id]?.startsWith(it.status) == true }) lock.wait(500 * slow) }
                else Thread.sleep(500 * slow)
            }
            return 0
        }
    }

    private fun json(p: Pane) = """{"pane_id":"${p.id}","workspace_id":"w1","tab_id":"tab-${p.id}","agent":"claude","agent_status":"${p.status}",""" +
        """"cwd":"/fixture","terminal_id":"${p.terminal}","scroll":{"offset_from_bottom":0}}"""

    /** One more row in the list that the app can't read, so that the list never counts as complete. */
    @Volatile var oddRow = false
    private fun list() = """{"result":{"panes":[${panes.joinToString(",", transform = ::json)}${if (oddRow) ",null" else ""}]}}""" + "\n@@herdrdroid-tabs@@ 0\n" +
        """{"result":{"tabs":[]}}""" + "\n$HOLDS_MARK\n"

    private fun log(p: Pane) = JSONObject().put("ok", true).put("now", System.currentTimeMillis()).put("cur", JSONObject().put("off", p.log.size))
        .put("items", JSONArray(p.log.mapIndexed { i, t -> JSONObject().put("k", "${p.id}-$i").put("t", "text").put("text", t).put("at", 1_000L + i) })).toString()

    override fun close() {
        runCatching { proxy.close() }
        drop()
        synchronized(lock) { lock.notifyAll() }
        runCatching { sshd.stop(true) }
        pool.shutdownNow()
    }
}
