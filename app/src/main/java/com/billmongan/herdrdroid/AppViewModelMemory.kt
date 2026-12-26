package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatCodec
import com.billmongan.herdrdroid.transcript.coercedToPhoneLimits
import kotlinx.coroutines.withContext

/** 2.3.5 step 2: the chats kept in memory, held to a budget. Split out of AppViewModel, which has a file-size budget of its own. */

/** The app uses at most an eighth of its heap for kept chats, and never more than 64 MB. */
internal fun AppViewModel.chatBudgetBytes(): Long =
    memoryBudgetForTest ?: minOf(Runtime.getRuntime().maxMemory() / 8, 64L * 1024 * 1024)

/** Rough retained bytes of one kept chat: its items as the phone measures them, plus the four per-item time maps. */
internal fun AppViewModel.estimateChatBytes(c: CachedChat): Long {
    var n = 256L + (c.cursor.length + (c.title?.length ?: 0)) * 2L
    for (i in c.items) n += 128L + (ChatCodec.toJson(i)?.toString()?.length ?: 64) * 2L
    for (m in listOf(c.times, c.seen, c.logTimes, c.shown)) n += m.size * 160L
    return n
}

/** Rough retained bytes of all chats kept in memory, with their keys. */
internal fun AppViewModel.cachedBytesTotal(): Long =
    transcriptCache.entries.sumOf { (k, c) -> k.length * 2L + estimateChatBytes(c) }

/** Keeps a chat in memory held to the phone copy's limits (2.3.5 step 2). */
internal fun AppViewModel.keepCached(key: String, c: CachedChat): CachedChat =
    c.coercedToPhoneLimits().also { transcriptCache[key] = it }

/**
 * Drops kept chats past [chatBudgetBytes], least recently shown first, until the total fits
 * (2.3.5 step 2). Disk first: a chat leaves memory only after its copy is safely on the phone;
 * a failed write keeps it in memory. Keys in [except] (the chat on screen) never go.
 */
internal suspend fun AppViewModel.evictChatsIfNeeded(except: Set<String> = emptySet()) {
    val budget = chatBudgetBytes()
    if (cachedBytesTotal() <= budget) return
    val ordered = transcriptCache.keys
        .filter { it !in except && !chatDiskEvicting.containsKey(it) }
        .sortedBy { shownAt[it] ?: 0L }
    for (key in ordered) {
        if (cachedBytesTotal() <= budget) break
        val c = transcriptCache[key] ?: continue
        val sid = key.substringBefore('|')
        val pid = key.substringAfter('|')
        val gen = saveCounter.incrementAndGet().also { saveGen[key] = it }
        chatDiskEvictEpoch[key] = gen
        chatDiskEvicting[key] = gen
        val saved = withContext(chatSaveDispatcher) { chatStore?.save(sid, pid, c) ?: true }
        // A failed write keeps the chat in memory; a concurrent forget owns the outcome instead.
        if (saved && chatDiskEvictEpoch[key] == gen) transcriptCache.remove(key)
        chatDiskEvicting.remove(key, gen)
        if (!saved) break
    }
}
