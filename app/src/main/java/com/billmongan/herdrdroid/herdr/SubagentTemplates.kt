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
        "freehand" to "Run this task in one fresh subagent.",
        "junie" to "Run this task in one fresh subagent.",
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

    /** True when [message] names an attached file path from the inbox upload flow. */
    fun hasAttachmentText(message: String): Boolean {
        val t = message.trim()
        return t.startsWith("Attached file:") || t.contains(".herdrdroid/inbox/")
    }

    /** Why [message] cannot be sent as a subagent task, or null. Commands, attachments, and plain shells cannot delegate. */
    fun blockedReason(
        message: String,
        hasPendingAttachment: Boolean = false,
        isAgentPane: Boolean = true,
    ): String? {
        if (!isAgentPane) return "Send as subagent is only for agent panes, not plain shell tabs."
        val t = message.trim()
        return when {
            t.isEmpty() -> "Type the task first, then choose Send as subagent."
            t.startsWith("/") || t.startsWith("!") -> "A command that starts with / or ! cannot be sent as a subagent task."
            hasPendingAttachment || hasAttachmentText(t) ->
                "Attachments cannot be sent as a subagent task; wait for uploads and send attached files with normal Send."
            else -> null
        }
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNPQRSTUVWXYZ23456789"
    private val rng = java.security.SecureRandom()

    /** An 8-character id that does not occur in [message]. [draw] is replaceable for tests. */
    fun token(message: String, draw: () -> String = ::randomToken): String {
        var t = draw()
        while (t in message) t = draw()
        return t
    }

    private fun randomToken(): String = String(CharArray(8) { ALPHABET[rng.nextInt(ALPHABET.length)] })

    /** The text to send for [agent]: the instruction, then [message] verbatim between the two marker lines. */
    fun wrap(agent: String?, message: String, id: String = token(message)): String {
        val head = first[agent]?.let { "$it $DELEGATE_TAIL" } ?: FALLBACK
        return "$head\n$REPLY_LINE\n---- TASK BEGINS (id $id) ----\n$message\n---- TASK ENDS (id $id) ----"
    }
}
