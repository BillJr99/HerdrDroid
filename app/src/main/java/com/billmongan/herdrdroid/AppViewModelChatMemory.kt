package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.transcript.coercedToPhoneLimits
import com.billmongan.herdrdroid.transcript.memSize
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 2.3.5 step 2: the chats kept in memory, held to a budget. Split out of AppViewModel, which has a file-size budget of its own. */

/** The app uses at most an eighth of its heap for kept chats, and never more than 64 MB. */
internal fun AppViewModel.chatBudgetBytes(): Long =
    memoryBudgetForTest ?: minOf(Runtime.getRuntime().maxMemory() / 8, 64L * 1024 * 1024)

/** Rough retained bytes of one kept chat: its items' text plus the four per-item time maps. */
internal fun AppViewModel.estimateChatBytes(c: CachedChat): Long {
    var n = 256L + (c.cursor.length + (c.title?.length ?: 0)) * 2L
    for (i in c.items) n += 128L + i.memSize() * 2L
    for (m in listOf(c.times, c.seen, c.logTimes, c.shown)) n += m.size * 160L
    return n
}

/** Rough retained bytes of all chats kept in memory: a running number, not a recount. */
internal fun AppViewModel.cachedBytesTotal(): Long = chatBytesTotal.get()

/** Keeps a chat in memory held to the phone copy's limits (2.3.5 step 2). Sizing happens in [evictChatsIfNeeded], off the main thread. */
internal fun AppViewModel.keepCached(key: String, c: CachedChat): CachedChat =
    c.coercedToPhoneLimits().also { transcriptCache[key] = it }

/** Drops one kept chat everywhere it is held in memory (2.3.5 step 2 M2). The phone copy is the caller's business. */
internal fun AppViewModel.dropCached(key: String) {
    if (transcriptCache.remove(key) != null) {
        chatBytesTotal.addAndGet(-(chatSizes.remove(key) ?: 0L))
        sizedContent.remove(key)
    } else {
        chatSizes.remove(key)
        sizedContent.remove(key)
    }
    shownAt.remove(key)
}

/**
 * A chat evicted from memory, back from the phone copy (2.3.5 review 2 M1): the same checks as
 * [prefetchChats] (evicting, epoch, agent, other chat), kept in memory, read off the main thread.
 * Null when there is no phone copy, or it no longer belongs to this pane.
 */
internal suspend fun AppViewModel.loadKeptFromDisk(sid: String, p: Pane): CachedChat? {
    val key = ck(p.id)
    transcriptCache[key]?.let { return it }
    if (chatDiskEvicting.containsKey(key)) return null
    val epoch = chatDiskEvictEpoch[key]
    withContext(Dispatchers.IO) {
        if (chatDiskEvicting.containsKey(key) || chatDiskEvictEpoch[key] != epoch) null
        else chatStore?.load(sid, p.id)
    }?.takeIf {
        !chatDiskEvicting.containsKey(key) && chatDiskEvictEpoch[key] == epoch &&
            (it.agent == null || p.agent == null || it.agent == p.agent.lowercase()) &&
            !otherChat(it, p, current, liveSessions[key])
    }?.let {
        // A read that landed while the disk was read wins over it.
        return transcriptCache[key] ?: keepCached(key, it)
    }
    return transcriptCache[key]
}

/** Whether a kept chat may leave memory (2.3.5 step 2 M3): never with a rebind or resume wait, an open question, or a message still being sent. */
internal fun AppViewModel.evictionSafe(key: String): Boolean {
    if (hermesRebindHold.containsKey(key) || hermesResumeWait.containsKey(key)) return false
    if (questionLogs[key]?.any { it.state == QState.OPEN } == true) return false
    if (transcriptCache[key]?.items?.any { it is UserItem && it.sending } == true) return false
    return true
}

/**
 * Reports Android memory pressure (2.3.5 step 4): at [ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW]
 * and above, or with the heap 80 % full, kept chats past half the normal budget go. Drafts, the
 * send queue and cards are never touched: eviction only drops kept chats.
 */
internal fun AppViewModel.memoryPressure(level: Int) {
    val runtime = Runtime.getRuntime()
    val heapFull = runtime.totalMemory() - runtime.freeMemory() >= runtime.maxMemory() * 4L / 5L
    if (level < android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && !heapFull) return
    viewModelScope.launch {
        evictChatsIfNeeded(
            except = setOfNotNull(transcriptPane?.let { "${current?.id}|$it" }),
            budget = chatBudgetBytes() / 2,
        )
    }
}

/**
 * Drops kept chats past [budget] ([chatBudgetBytes] by default), least recently shown first,
 * until the total fits (2.3.5 step 2). Disk first: a chat leaves memory only after its copy is
 * safely on the phone; a failed write keeps it in memory, as does a missing phone store. Keys
 * in [except] (the chat on screen) and unsafe chats never go. Everything here runs on
 * [chatSaveDispatcher], never on the main thread (2.3.5 step 3 H3).
 */
internal suspend fun AppViewModel.evictChatsIfNeeded(except: Set<String> = emptySet(), budget: Long = chatBudgetBytes()) {
    withContext(chatSaveDispatcher) {
        // Weigh each changed chat once; an unchanged re-read recounts nothing.
        for ((key, c) in transcriptCache.entries) {
            if (sizedContent[key] != c) {
                val size = estimateChatBytes(c)
                chatBytesTotal.addAndGet(size - (chatSizes.put(key, size) ?: 0L))
                sizedContent[key] = c
                chatSizeComputations.incrementAndGet()
            }
        }
        for (key in chatSizes.keys.toList()) {
            if (!transcriptCache.containsKey(key)) {
                chatBytesTotal.addAndGet(-(chatSizes.remove(key) ?: 0L))
                sizedContent.remove(key)
            }
        }
        if (chatBytesTotal.get() <= budget) return@withContext
        val ordered = transcriptCache.keys
            .filter { it !in except && !chatDiskEvicting.containsKey(it) && evictionSafe(it) }
            .sortedBy { shownAt[it] ?: 0L }
        for (key in ordered) {
            if (chatBytesTotal.get() <= budget) break
            val c = transcriptCache[key] ?: continue
            val sid = key.substringBefore('|')
            val pid = key.substringAfter('|')
            val gen = saveCounter.incrementAndGet().also { saveGen[key] = it }
            chatDiskEvictEpoch[key] = gen
            chatDiskEvicting[key] = gen
            val saved = chatStore?.save(sid, pid, c) ?: false
            // A failed write keeps the chat in memory; a concurrent forget owns the outcome instead.
            if (saved && chatDiskEvictEpoch[key] == gen) dropCached(key)
            chatDiskEvicting.remove(key, gen)
            if (!saved) break
        }
    }
}
