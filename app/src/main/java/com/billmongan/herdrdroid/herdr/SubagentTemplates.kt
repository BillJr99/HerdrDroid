package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17: "Send as subagent". The message in the box is wrapped in a short instruction that asks the agent to
 * hand the task to one fresh subagent and to answer with a single line. The first sentence names the agent's own
 * mechanism; an agent with no confirmed mechanism gets [FALLBACK], which also works for a harness that has no
 * subagents (it just does the task with a fresh mind). The message itself goes between two marker lines, verbatim.
 */
object SubagentTemplates {
    /** First sentence per agent id; the agent does not do the task itself. */
    private val first = mapOf(
        "claude" to "Run this task in one fresh-context subagent using the Agent tool (general-purpose, lowest model that fits).",
        "codex" to "Run this task in one new subagent using your multi-agent tools (spawn one, wait for it).",
        "grok" to "Run this task in one fresh subagent using the task tool.",
        "muse" to "Run this task in one fresh subagent.",
        "vibe" to "Run this task in one fresh subagent using your task tool.",
        "omp" to "Run this task with one call of your task tool (one fresh subagent).",
    )

    const val DELEGATE_TAIL = "Do not do the task yourself in this session."

    /** For an agent with no confirmed subagent mechanism: delegate if you can, else do it fresh-minded. */
    const val FALLBACK = "If you can hand this task to one fresh subagent, do that and do not do it yourself in this session. " +
        "If you cannot, do the task yourself now with a fresh mind, as if it were the only thing you were asked."

    const val REPLY_LINE = "When it is finished, reply with exactly one line: the result in one sentence, then the path of any file written."

    /** True when [agent] has its own sentence (otherwise [FALLBACK] is used). */
    fun hasMechanism(agent: String?): Boolean = agent != null && agent in first

    /** Why [message] cannot be sent as a subagent task, or null. A slash or bang command cannot be delegated. */
    fun blockedReason(message: String): String? {
        val t = message.trim()
        return when {
            t.isEmpty() -> "Type the task first, then choose Send as subagent."
            t.startsWith("/") || t.startsWith("!") -> "A command that starts with / or ! cannot be sent as a subagent task."
            else -> null
        }
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNPQRSTUVWXYZ23456789"

    /** An 8-character id that does not occur in [message]. [draw] is replaceable for tests. */
    fun token(message: String, draw: () -> String = ::randomToken): String {
        var t = draw()
        var tries = 0
        while (t in message && tries++ < 50) t = draw()
        return t
    }

    private fun randomToken(): String {
        val r = java.security.SecureRandom()
        return String(CharArray(8) { ALPHABET[r.nextInt(ALPHABET.length)] })
    }

    /** The text to send for [agent]: the instruction, then [message] verbatim between the two marker lines. */
    fun wrap(agent: String?, message: String, id: String = token(message)): String {
        val head = first[agent]?.let { "$it $DELEGATE_TAIL" } ?: FALLBACK
        return "$head\n$REPLY_LINE\n---- TASK BEGINS (id $id) ----\n$message\n---- TASK ENDS (id $id) ----"
    }
}
