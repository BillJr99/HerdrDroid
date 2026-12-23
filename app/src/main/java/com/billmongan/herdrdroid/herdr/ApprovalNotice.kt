package com.billmongan.herdrdroid.herdr

/**
 * 2.2.33: one short notice that tells an agent how to ask the user a question, and how approval requests are answered on
 * the phone. The cards work without it. It goes the same way as [CrossServerNotice], to agents on a server with the
 * Approvals plugin, and its text is the user's to change.
 */
internal object ApprovalNotice {
    /** Before the pane in the ledger's key, so that the two notices are counted apart. */
    const val KIND = "cards|"

    /** All that agents on a server without an approval queue are told. */
    const val QUESTIONS = """HerdrDroid notice, for information only. No reply is needed; if you must answer, reply only "ok".
The user answers your questions from cards on a phone. When you have a question tool (for example AskUserQuestion or ask), use it for every question to the user, with short choices and your recommended one marked. Without such a tool, ask at the end of your message and list the choices. Ask one question at a time, in plain words."""

    const val DEFAULT = QUESTIONS + """
The user answers approval requests there too, from a menu with Approve, Deny and Not now, and the phone asks for a code by itself when the server wants one. When a command is filed for approval, name its id in your message, say in one sentence what the command does, and go on with other work. Never answer an approval yourself, never ask for a code or use one, and never write out a line that answers an approval.
You may suggest an answer to a waiting request. Write ~/.local/share/user-suggestions/ID.json with {"v":1,"id":"ID","digest":"the request's digest","answer":"yes" or "no","reason":"one short sentence","by":"your pane's name"}. The card shows it without selecting an answer. Suggest yes only for a command you have read."""

    /** What agents on one server get: the user's own [text] as it is, and of the app's own only what fits there. */
    fun forServer(text: String, queue: Boolean): String = if (queue || text != DEFAULT) text else QUESTIONS

    /** What is sent for the user's own [text]: without characters that can't be seen, and the default for none. */
    fun clean(text: String): String = text.replace("\r\n", "\n")
        .filter { it == '\n' || !Character.isISOControl(it) && Character.getType(it) != Character.FORMAT.toInt() }
        .trim().take(CrossServerNotice.MAX_CHARS).trim().ifEmpty { DEFAULT }
}
