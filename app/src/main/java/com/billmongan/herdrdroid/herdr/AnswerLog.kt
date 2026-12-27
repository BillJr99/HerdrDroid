package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.3.1: the answered questions and approvals kept on the phone. No Android in it, so it is tested on its own.
 * Nothing from a password or code prompt is ever kept, and what is kept is masked first.
 */

enum class Arrival(val words: String) { ARRIVED("arrived"), UNCONFIRMED("not confirmed"), NOT_SENT("not sent") }

data class AnsweredEntry(
    val agent: String, val server: String, val question: String, val answer: String, val at: Long, val arrival: Arrival,
)

object AnswerLog {
    const val MAX = 200
    const val MAX_AGE_MS = 30L * 24 * 60 * 60_000
    private const val MAX_TEXT = 400

    /** Words that make a question a password or code prompt. Run together too, as a narrow screen can join them. */
    private val SECRET_JOINED = Regex(
        "passw(or)?d|passwd|passcode|passphrase|secret|credential|privatekey|apikey|api[_-]key|" +
            "(access|auth|bearer|refresh|github|personal)[_-]?token|one-?time|totp|authenticator|[0-9]-?digit|(six|four|eight)-?digit|" +
            "(verification|authorization|authentication|auth|security|recovery|login|sign-?in|device)-?code|" +
            "(enter|paste|input|provide)(your|the|a|an|this)?(code|pin|token|key)")
    /** The same, with a few words in between; only as whole words. */
    private val SECRET_SPACED = Regex(
        """\b(otp|2fa|mfa|pwd|pin code)\b|(?<!press |hit )\b(enter|type|paste|input|provide)\b[^.?!\n]{0,40}?\b(code|pin|token|key)\b""")
    private val CODE = Regex("""(?<!\w|\d\.)(\d{6,8}|\d{3}[ -]\d{3})(?!\w|\.\d)""")

    fun asksForSecret(text: String): Boolean {
        val low = text.lowercase()
        return SECRET_SPACED.containsMatchIn(low) || SECRET_JOINED.containsMatchIn(low.filterNot(Char::isWhitespace))
    }

    internal fun plainAnswer(question: String, text: String) =
        !asksForSecret(question) && !asksForSecret(text) && !CODE.containsMatchIn(text) &&
            !SecretDrop.isSecretPath(text) && !RelaySecretScan.found(text) && redactCommandText(text) == text

    private fun clean(text: String) = CODE.replace(redactCommandText(text), "‹code›").trim().take(MAX_TEXT)

    /** What to keep of one answer, or null for a password or code prompt. [prompt]: everything the question says. */
    fun entry(agent: String, server: String, question: String, prompt: String, answer: String, at: Long, arrival: Arrival): AnsweredEntry? =
        if (asksForSecret(question) || asksForSecret(prompt)) null
        else AnsweredEntry(agent, server, clean(question), clean(answer), at, arrival)

    fun read(saved: String, now: Long): List<AnsweredEntry> = runCatching {
        val a = JSONArray(saved)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            AnsweredEntry(o.getString("agent"), o.getString("server"), o.getString("question"), o.getString("answer"),
                o.getLong("at"), Arrival.valueOf(o.getString("arrival")))
        }.filter { now - it.at < MAX_AGE_MS }.take(MAX)
    }.getOrDefault(emptyList())

    /** [saved] with [entry] on top. */
    fun add(saved: String, entry: AnsweredEntry, now: Long): String = JSONArray(
        (listOf(entry) + read(saved, now)).take(MAX).map {
            JSONObject().put("agent", it.agent).put("server", it.server).put("question", it.question)
                .put("answer", it.answer).put("at", it.at).put("arrival", it.arrival.name)
        }).toString()
}
