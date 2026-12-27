package com.billmongan.herdrdroid.transcript

/** Where the "New" line goes: above row [index]; [older] when the unread start is above what is loaded. */
data class NewLine(val index: Int, val older: Boolean)

/** The keys of the messages a row holds. */
fun Row.itemKeys(): List<String> = when (this) {
    is OneRow -> listOf(item.key)
    is ActivityRow -> items.map { it.key }
}

/** Questions are the app's own record and your messages are not news to you: neither starts the unread part. */
private val Row.news get() = this !is OneRow || item !is UserItem && item !is QuestionItem

/**
 * The line for a chat whose last read message was [last]: above the first message from the agent after it. None when the
 * chat was never read or everything is read. When [last] is not loaded and there is [more] above, it is at the top.
 */
fun newLineAt(rows: List<Row>, last: String?, more: Boolean): NewLine? {
    if (last == null || rows.isEmpty()) return null
    val at = rows.indexOfLast { last in it.itemKeys() }
    if (at < 0) return if (more) NewLine(0, older = true) else null
    return (at + 1 until rows.size).firstOrNull { rows[it].news }?.let { NewLine(it, older = false) }
}

/**
 * The message to remember once row [seen] was on screen, or null when [reached] is that far already. Reading only moves
 * forward; a question is not remembered, as its row can go.
 */
fun readUpTo(rows: List<Row>, seen: Int, reached: String?): String? {
    val at = (minOf(seen, rows.lastIndex) downTo 0).firstOrNull { rows[it].let { r -> r !is OneRow || r.item !is QuestionItem } } ?: return null
    val had = rows.indexOfLast { reached in it.itemKeys() }
    val key = rows[at].itemKeys().lastOrNull() ?: return null
    return key.takeIf { at >= had && it != reached }
}

/** The last message read per chat, one "chat<tab>session<tab>message" line each, the newest last. */
object ReadMarks {
    private const val MAX = 200

    /** The last message read in [chat]; none when it was read in another session than [session]. */
    fun of(saved: String, chat: String, session: String?): String? {
        val (was, key) = saved.lineSequence().map { it.split('\t') }.firstOrNull { it.size == 3 && it[0] == chat }?.let { it[1] to it[2] } ?: return null
        return key.takeIf { session.isNullOrEmpty() || was.isEmpty() || was == session }
    }

    fun put(saved: String, chat: String, session: String?, key: String): String =
        (saved.lines().filter { it.isNotBlank() && it.substringBefore('\t') != chat } + "$chat\t${session.orEmpty()}\t$key")
            .takeLast(MAX).joinToString("\n")
}
