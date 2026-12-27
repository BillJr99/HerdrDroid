package com.billmongan.herdrdroid.herdr

import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * hd238 B: what fills an agent's memory now, read on tap from the agent's own log.
 *
 * [total] is the last request's tokens (input + cache read + cache write) from the log, or null when
 * this agent's log does not say. [parts] are character counts walked from the last compaction to the
 * end of the live log; a picture row carries [ContextPart.count] instead of characters. Nothing here
 * is a session sum and nothing is invented: unknown stays null or absent.
 */
data class ContextPart(val label: String, val chars: Long, val count: Long? = null)

data class ContextParts(
    val agent: String,
    val total: Long?,
    val parts: List<ContextPart>,
    val cut: Boolean = false,
    val why: String? = null,
) {
    /** Characters the walk holds; the shares are of this, never of the token total. */
    val held: Long get() = parts.sumOf { it.chars }

    /** The estimated token total of the parts, characters / 4, always marked estimated by the UI. */
    val estimated: Long get() = parts.sumOf { it.chars } / 4

    companion object {
        /** The sentence for an agent whose log has no numbers at all. */
        const val NO_NUMBERS = "This agent's log doesn't say how full its memory is."
    }
}

/** Reads the context-breakdown reply, or null when the script could not answer. */
internal fun parseContextParts(reply: String): ContextParts? = runCatching {
    val o = JSONObject(reply.trim())
    if (!o.optBoolean("ok")) return@runCatching null
    val parts = o.getJSONArray("parts").let { a ->
        (0 until a.length()).map { i ->
            val p = a.getJSONObject(i)
            ContextPart(
                p.getString("label"),
                p.optLong("chars", 0L),
                if (p.has("count") && !p.isNull("count")) p.optLong("count") else null,
            )
        }
    }
    ContextParts(
        agent = o.optString("agent"),
        total = if (o.isNull("total")) null else o.optLong("total"),
        parts = parts,
        cut = o.optBoolean("cut", false),
        why = if (o.isNull("why")) null else o.optString("why"),
    )
}.getOrNull()

/**
 * One tap's read of the breakdown, from the same scripts the Usage screen uses. Never polled: the app
 * calls this only when the user opens the sheet.
 */
internal suspend fun Herdr.readContextParts(program: ByteArray, agent: String, cwd: String, seconds: Long = 3L, session: String? = null): ContextParts? {
    val request = JSONObject().put("action", "parts").put("agent", agent).put("cwd", cwd)
        .put("seconds", seconds.toDouble()).put("session", session ?: "")
    val r = pollInput("$PY -I - ${shq(request.toString())}", program, timeoutSeconds = seconds + 30)
    return r.out.takeIf { r.exit == 0 }?.let(::parseContextParts)
}

/** hd238 B: the per-pane breakdown state, owned by the view model so it lives and clears with it. */
internal class ContextPartsStore {
    var parts by mutableStateOf<Map<String, ContextParts>>(emptyMap())
        private set
    var failed by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set
    var loading by mutableStateOf(false)
        private set

    fun clear() {
        parts = emptyMap()
        failed = emptyMap()
    }
}
