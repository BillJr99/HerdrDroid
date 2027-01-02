package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject

/**
 * 2.1.5 (the user: "we will get rid of the listen for agent proposal menu and just replace it with
 * when I ask you to do a cross server send then you reply with a code that I will reply with right
 * there in the chat and that's how we'll confirm"). The agent picks a short code itself and
 * renders this frame in its chat:
 *
 *     HDMSG2 K7P3QX
 *     HDTO Hermes on labbox2
 *     HD> <standard padded Base64 of the message, chunks of at most 40 characters>
 *     HDEND K7P3QX
 *
 * The frame is inert: it only puts a card on the phone. 2.2.0: the phone asks Yes or No, and the
 * message goes nowhere until the phone user taps Yes (or Approve on the card); the app then hands
 * this frame's code to its confirm path itself. Nobody types the code.
 */
internal data class CrossServerFrame(val code: String, val destination: String, val text: String)

internal object CrossServerCode {
    /** No 0/O, 1/I/L: a code can be read off a phone screen without doubt. */
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val LENGTH = 6
    /** A card lives this long after its frame was first seen. */
    const val LIFETIME_MS = 10L * 60_000

    /** A frame's code: exactly six characters from [ALPHABET], as the agent wrote it. */
    fun valid(code: String): Boolean = code.length == LENGTH && code.all { it in ALPHABET }

}

/**
 * Every well-formed frame in recent pane output, at most one per code. A frame with a malformed
 * code, a bad line, bad Base64 or a bad message is skipped without hiding the frames around it
 * (2.1.4's parser gave up on the whole screen at the first bad line, so the copied instructions'
 * own template, echoed above the agent's reply, hid every real frame). A code that appears in two
 * frames with different contents is ambiguous and yields nothing.
 */
internal fun crossServerFrames(output: String): List<CrossServerFrame> {
    val lines = output.takeLast(65_536).lineSequence().map(::frameLine).toList()
    val found = mutableListOf<CrossServerFrame>()
    val conflicted = mutableSetOf<String>()
    var i = 0
    while (i < lines.size) {
        val code = lines[i].removePrefix("HDMSG2 ").takeIf { lines[i].startsWith("HDMSG2 ") }
        if (code == null) { i++; continue }
        val parsed = parseFrame(lines, i, code)
        if (parsed == null) { i++; continue }
        val (frame, next) = parsed
        val same = found.firstOrNull { it.code == frame.code }
        if (same == null) found += frame else if (same != frame) conflicted += frame.code
        i = next
    }
    return found.filter { it.code !in conflicted }
}

/** Frames require evidence from an agent reply. Screen decorations alone do not prove authorship. */
internal fun crossServerProposalFrames(output: String, agent: String?, items: List<Item>): List<CrossServerFrame> {
    val rows = output.takeLast(65_536).lines().map(String::trimEnd)
    // 2.2.20: the agent's own reply is evidence too, wherever it sits in the
    // transcript. A frame the screen no longer shows, or one a later user
    // message follows, still proposes within its lifetime; the transcript
    // filter below keeps non-reply items (tool output, thinking, notes,
    // images) and user text out, and a code with two different contents
    // anywhere stays ambiguous. A frame quoted inside a reply still parses
    // (pre-existing); the conflict guard and the standalone check hold it
    // for a Deliver tap instead of auto-sending.
    val replyFrames = items.filterIsInstance<TextItem>().flatMap { reply ->
        val lines = reply.text.lines().map { it.trim(' ') }
        lines.mapIndexedNotNull { i, row ->
            row.takeIf { it.startsWith("HDMSG2 ") }
                ?.let { parseFrame(lines, i, it.removePrefix("HDMSG2 "))?.first }
        }
    }
    val conflicted = (crossServerFrames(output) + replyFrames).groupBy { it.code }
        .filterValues { frames -> frames.distinct().size > 1 }.keys
    val candidates = (crossServerFrames(output) + replyFrames).distinct()
        .filter { it.code !in conflicted }
    if (candidates.isEmpty()) return emptyList()
    val replies = replyFrames
    val marker = when (agent?.lowercase()) {
        "claude" -> "⏺●"
        "codex" -> "•"
        else -> ""
    }
    val tool = Regex("""^(?:[A-Za-z][\w.-]*\(|(?:Ran|Explored|Edited|Read|Searched|Called|Updated|Added|Deleted|Waited|Running)\b)""")
    val toolRow = Regex("""^\s*[⎿└│┃╭╰>❯]""")
    val marked = mutableSetOf<CrossServerFrame>()
    var inReply = false
    for ((i, row) in rows.withIndex()) {
        val head = row.length > 2 && row[0] in marker && row[1] == ' '
        if (head) {
            inReply = !tool.containsMatchIn(row.substring(2))
        } else if (toolRow.containsMatchIn(row) || (row.isNotBlank() && !row.startsWith(' '))) {
            inReply = false
        }
        if (!inReply) continue
        val first = if (head) row.substring(2) else row.trimStart(' ')
        if (!first.startsWith("HDMSG2 ")) continue
        val indent = if (head) 2 else row.length - first.length
        if (indent !in 1..4) continue
        val body = listOf(first) + rows.asSequence().drop(i + 1).take(37).map { r ->
            if (r.startsWith(" ".repeat(indent)) && r.getOrNull(indent) != ' ') r.drop(indent) else ""
        }.toList()
        parseFrame(body, 0, first.removePrefix("HDMSG2 "))?.let { marked += it.first }
    }
    return candidates.filter { frame ->
        val sameCode = replies.filter { it.code == frame.code }
        if (items.isNotEmpty()) sameCode.isNotEmpty() && sameCode.all { it == frame } else frame in marked
    }
}

/**
 * 2.2.19: whether [frame] is the whole of one message the agent wrote in its latest turn, bare or in
 * one code fence, as the notice asks for it. A frame quoted among other text, or seen only on the
 * screen, may be somebody else's (a file, a test, an old reply), so it is never sent by itself.
 */
internal fun standaloneFrame(frame: CrossServerFrame, items: List<Item>): Boolean =
    items.drop(items.indexOfLast { it is UserItem } + 1).filterIsInstance<TextItem>().any { reply ->
        var lines = reply.text.trim().lines().map { it.trim() }
        if (lines.size > 2 && lines.first().startsWith("```") && lines.last() == "```")
            lines = lines.subList(1, lines.size - 1).dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
        val head = lines.firstOrNull()?.takeIf { it.startsWith("HDMSG2 ") } ?: return@any false
        parseFrame(lines, 0, head.removePrefix("HDMSG2 "))?.let { (found, next) -> found == frame && next == lines.size } == true
    }

/** Display only. Leave the original transcript untouched for attribution and delivery checks. */
internal data class RelayDisplay(val text: String, val frames: List<CrossServerFrame>)

internal fun relayDisplay(text: String): RelayDisplay {
    if ("HDMSG2 " !in text) return RelayDisplay(text, emptyList())
    val raw = text.lines()
    val lines = raw.map { frameLine(it).removePrefix("• ") }
    val kept = mutableListOf<String>()
    val frames = mutableListOf<CrossServerFrame>()
    var i = 0
    while (i < lines.size) {
        val row = lines[i]
        val parsed = if (row.startsWith("HDMSG2 ")) parseFrame(lines, i, row.removePrefix("HDMSG2 ")) else null
        if (parsed == null) {
            kept += raw[i++]
            continue
        }
        frames += parsed.first
        i = parsed.second
        if (kept.lastOrNull()?.let { frameLine(it).removePrefix("• ").startsWith("```") } == true &&
            lines.getOrNull(i) == "```") {
            kept.removeAt(kept.lastIndex)
            i++
        }
    }
    return RelayDisplay(kept.joinToString("\n"), frames.distinct())
}

/** One frame starting at [start], with the index after its end line, or null. */
private fun parseFrame(lines: List<String>, start: Int, code: String): Pair<CrossServerFrame, Int>? {
    if (!CrossServerCode.valid(code)) return null
    val to = lines.getOrNull(start + 1)?.takeIf { it.startsWith("HDTO ") }?.removePrefix("HDTO ")?.trim() ?: return null
    if (to.isEmpty() || to.length > 120 || to.any { Character.isISOControl(it) }) return null
    val payload = StringBuilder()
    var i = start + 2
    while (i < lines.size) {
        val line = lines[i]
        if (line == "HDEND $code") {
            if (payload.isEmpty()) return null
            val text = decodeMessage(payload.toString()) ?: return null
            return CrossServerFrame(code, to, text) to i + 1
        }
        if (!line.startsWith("HD> ")) return null
        val chunk = line.substring(4)
        if (chunk.length !in 1..40 || payload.length + chunk.length > 1_368) return null
        payload.append(chunk)
        i++
    }
    return null
}

/** A terminal line as the agent meant it: some agent UIs indent fenced text, mark the reply's first line, or draw a box around code. */
internal fun frameLine(raw: String): String {
    var line = raw.trim(' ')
    for (mark in listOf("⏺ ", "● ", "│ ", "┃ ")) if (line.startsWith(mark)) line = line.substring(mark.length).trim(' ')
    for (mark in listOf(" │", " ┃")) if (line.endsWith(mark)) line = line.dropLast(mark.length).trim(' ')
    return line
}

private fun decodeMessage(encoded: String): String? {
    val bytes = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return null }
    if (bytes.size > 1_024 || Base64.getEncoder().encodeToString(bytes) != encoded) return null
    val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: CharacterCodingException) { return null }
    return text.takeIf { it.isNotBlank() && it.codePoints().noneMatch { cp ->
        cp != '\n'.code && (Character.isISOControl(cp) || when (Character.getType(cp)) {
            Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> true
            else -> false
        })
    } }
}

/**
 * Codes the phone has seen, by server, pane and code, with when each was first seen and whether it
 * is spent (sent, refused, failed or cancelled). Stored as JSON, so a frame still on screen after
 * an app restart never raises a second card for a spent or expired code.
 */
internal class CrossServerCodeLedger(private val load: () -> String, private val save: (String) -> Unit) {
    private data class Entry(val firstSeen: Long, val spent: Boolean, val fingerprint: String?,
        val binding: String? = null, val until: Long = 0L, val expired: Boolean = false, val deliveredTo: String? = null,
        val queueOwner: String? = null, val queueText: String? = null, val seenInQueue: Boolean = false)

    fun binding(key: String) = entries[key]?.binding
    fun expired(key: String) = entries[key]?.expired == true

    fun queue(key: String, now: Long, binding: String): Long {
        val until = now + DELIVERY_WAIT_MS
        entries[key] = entries.getValue(key).copy(binding = binding, until = until, expired = false)
        persist(now)
        return until
    }

    fun renew(key: String, now: Long): Long {
        entries[key] = entries.getValue(key).copy(firstSeen = now, binding = null, until = 0, expired = true)
        persist(now)
        return now + CrossServerCode.LIFETIME_MS
    }

    private companion object { const val DELIVERY_WAIT_MS = 30L * 60_000 }

    private val entries: MutableMap<String, Entry> = runCatching {
        val o = JSONObject(load().ifBlank { "{}" })
        o.keys().asSequence().associateWith { k ->
            o.getJSONObject(k).let { Entry(it.getLong("at"), it.getBoolean("spent"), it.optString("fingerprint").takeIf(String::isNotEmpty),
                it.optString("binding").takeIf(String::isNotEmpty), it.optLong("until"), it.optBoolean("expired"),
                it.optString("deliveredTo").takeIf(String::isNotBlank),
                it.optString("queueOwner").takeIf(String::isNotBlank), it.optString("queueText").takeIf(String::isNotBlank),
                it.optBoolean("seenInQueue")) }
        }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun fingerprint(frame: CrossServerFrame) = frame.let {
        MessageDigest.getInstance("SHA-256")
            .digest((it.destination + "\u0000" + it.text).toByteArray(Charsets.UTF_8))
            .let { bytes -> Base64.getEncoder().encodeToString(bytes) }
    }

    private fun owner(server: String, pane: Pane) =
        sha256Hex("$server|${Occupant.of(pane)}".toByteArray())

    private fun words(text: String) = sha256Hex(text.removePrefix("❯ ").trim().replace(Regex("""\s+"""), " ").toByteArray())

    /** Keep only a session binding and a digest of the actual framed write, never another sendable copy. */
    fun queued(key: String, server: String, pane: Pane, text: String, now: Long) {
        val entry = entries[key]?.takeIf { it.spent } ?: return
        entries[key] = entry.copy(queueOwner = owner(server, pane), queueText = words(text))
        persist(now)
    }

    fun waiting(key: String) = entries[key]?.queueOwner != null

    fun tracks(key: String, server: String, pane: Pane) =
        pane.agent.equals("claude", true) && entries[key]?.queueOwner == owner(server, pane)

    /** Return only receipts whose exact message is visible on this live, complete read. */
    fun observe(server: String, pane: Pane, screen: String, now: Long): Set<String> {
        if (entries.values.none { it.queueOwner != null } || pane.scrollOffset != 0) return emptySet()
        val who = owner(server, pane)
        val watching = entries.filterValues { it.queueOwner == who }
        if (watching.isEmpty()) return emptySet()
        val rows = claudeQueuedMessages(screen)
        val held = claudeQueueHeld(screen) ?: return emptySet()
        if (held < 0 || held > 0 && (!claudeQueueIsLive(screen) || !claudeQueueComplete(rows))) return emptySet()
        val visible = rows.map(::words)
        val present = mutableSetOf<String>()
        var changed = false
        for ((key, entry) in watching) {
            val next = when {
                entry.queueText in visible -> {
                    present.add(key)
                    entry.copy(seenInQueue = true)
                }
                entry.seenInQueue || held == 0 && idleForInput(pane) && !claudeTurnRunning(screen) ->
                    entry.copy(queueOwner = null, queueText = null)
                else -> continue
            }
            if (next != entry) {
                entries[key] = next
                changed = true
            }
        }
        if (changed) persist(now)
        return present
    }

    /** A spent code alone could also mean cancelled or uncertain. Record only confirmed delivery. */
    fun delivered(key: String, destination: String, now: Long) {
        val entry = entries[key]?.takeIf { it.spent } ?: return
        entries[key] = entry.copy(deliveredTo = destination)
        persist(now)
    }

    fun receipt(key: String, frame: CrossServerFrame): String? =
        entries[key]?.takeIf { it.spent && it.fingerprint == fingerprint(frame) }?.deliveredTo

    /** The card's deadline when [key] may show a card now: not spent and not expired. Records the first sighting. */
    fun admit(key: String, now: Long, frame: CrossServerFrame? = null): Long? {
        val fingerprint = frame?.let(::fingerprint)
        val e = entries[key] ?: Entry(now, false, fingerprint).also { entries[key] = it; persist(now) }
        if (e.spent || e.fingerprint != fingerprint) return null
        if (e.binding != null) return if (now < e.until) e.until else renew(key, now)
        val deadline = e.firstSeen + CrossServerCode.LIFETIME_MS
        return deadline.takeIf { now < it }
    }

    fun spend(key: String, now: Long) {
        entries[key] = entries[key]?.copy(spent = true) ?: Entry(now, true, null)
        persist(now)
    }

    fun spent(key: String): Boolean = entries[key]?.spent == true

    /** 2.2.7: whether [key] was ever recorded (a pane read's code, or the fingerprint of what it asked). */
    fun seen(key: String): Boolean = key in entries

    /**
     * 2.2.1: a code spent for a send that typed nothing (a refusal decided before the write) is
     * open again, with its first sighting, so its ten minutes do not start over.
     */
    fun release(key: String, now: Long) {
        val e = entries[key] ?: return
        entries[key] = e.copy(spent = false)
        persist(now)
    }

    private fun persist(now: Long) {
        entries.entries.removeAll { now - it.value.firstSeen > 30L * 24 * 3_600_000 }
        save(JSONObject().apply {
            entries.forEach { (k, e) -> put(k, JSONObject().put("at", e.firstSeen).put("spent", e.spent).put("fingerprint", e.fingerprint)
                .put("binding", e.binding).put("until", e.until).put("expired", e.expired).put("deliveredTo", e.deliveredTo)
                .put("queueOwner", e.queueOwner).put("queueText", e.queueText).put("seenInQueue", e.seenInQueue)) }
        }.toString())
    }
}
