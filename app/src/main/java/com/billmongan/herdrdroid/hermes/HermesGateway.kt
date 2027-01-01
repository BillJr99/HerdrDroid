package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.ssh.Forward
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HermesError(
    message: String,
    val code: Int? = null,
    val errorKind: String? = null,
) : Exception(message)

internal fun hermesErrorFromJson(error: JSONObject, method: String): HermesError {
    val rawCode = error.opt("code")
    val numericCode = (rawCode as? Number)?.toInt()
    val data = error.optJSONObject("data")
    val kind = listOfNotNull(
        (rawCode as? String)?.trim()?.takeIf { it.isNotEmpty() },
        data?.optString("code")?.trim()?.takeIf { it.isNotEmpty() },
        data?.optString("error")?.trim()?.takeIf { it.isNotEmpty() },
        data?.optString("reason")?.trim()?.takeIf { it.isNotEmpty() },
    ).firstOrNull()?.lowercase()
    return HermesError(
        message = error.optString("message").ifBlank { "Hermes refused $method." },
        code = numericCode,
        errorKind = kind,
    )
}

/** The source is local transport metadata, never a field supplied in the gateway JSON. */
internal class HermesSocketFrame(val connection: Any, wire: String = "{}") : JSONObject(wire)

/** Testable gateway seam for [HermesChat]. */
internal interface HermesGatewayPort {
    val open: Boolean
    val connectionIdentity: Any? get() = if (open) this else null
    val frames: SharedFlow<JSONObject>
    fun acceptsFrame(frame: JSONObject): Boolean =
        frame !is HermesSocketFrame || frame.connection === connectionIdentity
    suspend fun connect()
    suspend fun request(method: String, params: JSONObject = JSONObject(), timeoutMs: Long = 30_000): JSONObject
    suspend fun requestOnConnection(
        connection: Any, method: String, params: JSONObject, timeoutMs: Long = 30_000,
    ): JSONObject {
        if (connectionIdentity !== connection) throw HermesError("The connection to Hermes closed.")
        return request(method, params, timeoutMs)
    }
    fun respond(id: Any, result: JSONObject)
    fun decline(id: Any, method: String)
    fun close()
}

/**
 * A client for Hermes's own gateway, the JSON-RPC socket its terminal UI and desktop app use.
 *
 * `hermes gateway attach --json`, run over SSH, gives the gateway's loopback address and a
 * one-use ticket (valid 30 seconds). The phone reaches that address through an SSH port forward,
 * so the connection arrives from 127.0.0.1 exactly as a local client's would; nothing on the
 * computer is changed or exposed. The ticket is kept only in memory for the one connection.
 */
class HermesGateway private constructor(
    private val ssh: HerdrSsh,
    receiveServerRequests: Boolean,
) : HermesGatewayPort {
    private val viewerRequests = HermesViewerRequests(receiveServerRequests)

    constructor(ssh: HerdrSsh) : this(ssh, receiveServerRequests = true)

    internal companion object {
        fun observer(link: HerdrSsh): HermesGateway = HermesGateway(link, receiveServerRequests = false)
    }

    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    @Volatile private var ws: WebSocket? = null
    private var fwd: Forward? = null
    private val ids = AtomicInteger(1)
    private data class PendingRequest(val socket: WebSocket, val reply: CompletableDeferred<JSONObject>)
    private val socketState = Any()
    private val waiting = mutableMapOf<String, PendingRequest>()

    /** Events (`method: "event"`) and questions from Hermes (approval, clarify, …). */
    private val _frames = MutableSharedFlow<JSONObject>(extraBufferCapacity = 512)
    override val frames: SharedFlow<JSONObject> = _frames

    override fun acceptsFrame(frame: JSONObject): Boolean =
        frame is HermesSocketFrame && frame.connection === ws

    @Volatile override var open = false
        private set
    override val connectionIdentity: Any? get() = ws.takeIf { open }
    /** Set when the socket closes on its own; the screen reconnects. */
    @Volatile var closedReason: String? = null
        private set

    override suspend fun connect() {
        close()
        closedReason = null
        val r = gatewayStep("attach") { ssh.exec(
            "H=\$(command -v hermes 2>/dev/null || echo \"\$HOME/.local/bin/hermes\"); \"\$H\" gateway attach --json",
            timeoutSeconds = 45,
        ) }
        val attach = runCatching { JSONObject(r.out.trim()) }.getOrElse {
            throw HermesError("Couldn't reach Hermes on this computer (${r.err.trim().lines().lastOrNull() ?: "no answer"}).")
        }
        if (attach.optString("state") != "ready") {
            throw HermesError("Hermes's gateway isn't ready: " + (attach.optString("detail").ifBlank { attach.optString("state") }))
        }
        val url = attach.getString("url")
        val (host, port, path) = parseGatewayUrl(url)
        val protos: JSONArray = attach.getJSONArray("protocols")
        gatewayStep("socket") { openForward(host, port, path, protos) }
    }

    private suspend fun openForward(host: String, port: Int, path: String, protos: JSONArray) {
        val f = ssh.forward(host, port)
        val req = try {
            Request.Builder()
                .url("ws://127.0.0.1:${f.localPort}$path")
                .header("Host", (if (host.contains(':')) "[$host]" else host) + ":$port")
                .header("Sec-WebSocket-Protocol", (0 until protos.length()).joinToString(", ") { protos.getString(it) })
                .build()
        } catch (e: Exception) {
            f.close()
            throw e
        }
        connectSocket(req, f)
    }

    /** Opens the socket after its route is prepared, then sends capabilities for interactive clients. */
    internal suspend fun connectSocket(req: Request, forward: Forward) {
        val ready = CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(socketState) { if (ws === webSocket) open = true }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (ws !== webSocket) return
                val o = runCatching { HermesSocketFrame(webSocket, text) }.getOrNull() ?: return
                if (ws !== webSocket) return
                val method = o.optString("method")
                if (method == "event" && o.optJSONObject("params")?.optString("type") == "gateway.ready") {
                    ready.complete(Unit)
                }
                if (o.has("id") && method.isEmpty() && (o.has("result") || o.has("error"))) {
                    val pending = synchronized(socketState) {
                        val id = o.get("id").toString()
                        if (waiting[id]?.socket === webSocket) waiting.remove(id) else null
                    }
                    pending?.reply?.complete(o)
                } else if (viewerRequests.allowsFrame(o, method)) {
                    _frames.tryEmit(o)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                shut(webSocket, "closed ($code)")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready.completeExceptionally(t)
                shut(webSocket, t.message ?: t.javaClass.simpleName)
            }
        }
        synchronized(socketState) {
            fwd = forward
            ws = http.newWebSocket(req, listener)
        }
        try {
            withTimeout(20_000) { ready.await() }
        } catch (e: Exception) {
            close()
            throw HermesError("Hermes's gateway didn't answer: ${e.message}")
        }
        viewerRequests.capabilities()?.let { request("client.capabilities", it) }
    }

    private fun shut(socket: WebSocket, why: String) {
        val pending = synchronized(socketState) {
            if (ws !== socket || (!open && closedReason != null)) return
            open = false
            closedReason = why
            removeWaiting(socket)
        }
        failWaiting(pending)
        _frames.tryEmit(HermesSocketFrame(socket).put("method", "_closed").put("reason", why))
    }

    // Caller holds socketState. Remove only requests owned by the socket that closed.
    private fun removeWaiting(socket: WebSocket): List<PendingRequest> {
        val pending = waiting.filterValues { it.socket === socket }
        for (id in pending.keys) waiting.remove(id)
        return pending.values.toList()
    }

    private fun failWaiting(pending: List<PendingRequest>) {
        pending.forEach { it.reply.completeExceptionally(HermesError("The connection to Hermes closed.")) }
    }

    /** Sends one JSON-RPC request and returns its result, or throws with Hermes's own message. */
    override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
        val socket = ws ?: throw HermesError("Not connected to Hermes.")
        return requestOnSocket(socket, method, params, timeoutMs)
    }

    override suspend fun requestOnConnection(
        connection: Any, method: String, params: JSONObject, timeoutMs: Long,
    ): JSONObject {
        val socket = ws?.takeIf { open && it === connection }
            ?: throw HermesError("The connection to Hermes closed.")
        return requestOnSocket(socket, method, params, timeoutMs)
    }

    private suspend fun requestOnSocket(
        socket: WebSocket, method: String, params: JSONObject, timeoutMs: Long,
    ): JSONObject {
        val id = ids.getAndIncrement()
        val pending = PendingRequest(socket, CompletableDeferred())
        val wire = JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("method", method).put("params", params).toString()
        val reply = try {
            synchronized(socketState) {
                if (ws !== socket || !open) throw HermesError("The connection to Hermes closed.")
                waiting[id.toString()] = pending
                if (!socket.send(wire)) throw HermesError("The connection to Hermes closed.")
            }
            withTimeout(timeoutMs) { pending.reply.await() }
        } finally {
            synchronized(socketState) { if (waiting[id.toString()] === pending) waiting.remove(id.toString()) }
        }
        reply.optJSONObject("error")?.let { e ->
            throw hermesErrorFromJson(e, method)
        }
        return reply.optJSONObject("result") ?: JSONObject()
    }

    /** Answers a question Hermes asked (approval, clarify). */
    override fun respond(id: Any, result: JSONObject) {
        if (!viewerRequests.enabled) return
        ws?.send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString())
    }

    /** Declines a question this app doesn't answer, so the agent doesn't wait out a timeout. */
    override fun decline(id: Any, method: String) {
        if (!viewerRequests.enabled) return
        ws?.send(
            JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", JSONObject().put("code", -32601).put("message", "HerdrDroid does not answer $method"))
                .toString(),
        )
    }

    override fun close() {
        val (socket, pending, forward) = synchronized(socketState) {
            val socket = ws
            open = false
            ws = null
            val forward = fwd
            fwd = null
            Triple(socket, socket?.let(::removeWaiting).orEmpty(), forward)
        }
        failWaiting(pending)
        runCatching { socket?.close(1000, "bye") }
        forward?.close()
    }
}

/**
 * The host, port and path (with any query) of the address `hermes gateway attach` gives (1.4.0,
 * from a code review: only exactly ws://host:port/path was accepted). An IPv6 host may be in
 * brackets; with no path, "/" is used. A wss:// gateway is refused with a clear message: the app
 * reaches the gateway through its SSH tunnel at 127.0.0.1, where the gateway's TLS certificate
 * wouldn't match.
 */
fun parseGatewayUrl(url: String): Triple<String, Int, String> {
    val u = url.trim()
    if (u.startsWith("wss://", ignoreCase = true)) throw HermesError("Hermes's gateway uses wss://, which the app can't reach through its SSH tunnel.")
    val m = Regex("""^ws://(\[[0-9A-Fa-f:.]+]|[^:/?#\[\]]+)(?::(\d+))?([/?#].*)?$""", RegexOption.IGNORE_CASE).matchEntire(u)
        ?: throw HermesError("Unexpected gateway address.")
    val host = m.groupValues[1].removePrefix("[").removeSuffix("]")
    val port = m.groupValues[2].toIntOrNull() ?: 80
    val rest = m.groupValues[3]
    val path = when {
        rest.isEmpty() -> "/"
        rest.startsWith("/") -> rest
        else -> "/$rest"
    }
    return Triple(host, port, path)
}
