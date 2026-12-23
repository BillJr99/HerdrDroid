package com.billmongan.herdrdroid.herdr

/**
 * 2.2.33: one short notice that tells an agent how the user answers questions and approval requests on the phone. The
 * cards work without it. It goes the same way as [CrossServerNotice], only to agents on a server with an approval queue,
 * and its text is the user's to change.
 */
internal object ApprovalNotice {
    /** Before the pane in the ledger's key, so that the two notices are counted apart. */
    const val KIND = "cards|"

    const val DEFAULT = """HerdrDroid notice, for information only. No reply is needed; if you must answer, reply only "ok".
The user answers questions and approval requests from cards on a phone. A request shows there as a menu with Approve, Deny and Not now, and the phone asks for a code by itself when the server wants one. Ask one question at a time, at the end of your message, in plain words, with short choices if there are any. When a command is filed for approval, name its id in your message, say in one sentence what the command does, and go on with other work. Never answer an approval yourself, never ask for a code or use one, and never write out a line that answers an approval.
You may suggest an answer to a waiting request. Write ~/.local/share/user-suggestions/ID.json with {"v":1,"id":"ID","digest":"the request's digest","answer":"yes" or "no","reason":"one short sentence","by":"your pane's name"}. It only marks a choice on the card. Suggest yes only for a command you have read."""

    /** What is sent for the user's own [text]: without characters that can't be seen, and the default for none. */
    fun clean(text: String): String = text.replace("\r\n", "\n")
        .filter { it == '\n' || !Character.isISOControl(it) && Character.getType(it) != Character.FORMAT.toInt() }
        .trim().take(CrossServerNotice.MAX_CHARS).trim().ifEmpty { DEFAULT }
}
