package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.TmpOpenedRecord
import com.billmongan.herdrdroid.store.TmpOpenedStore

/** Unique identity of one registered temporary tab on one server. */
internal data class TmpTabKey(
    val serverId: String,
    val tabId: String,
)

/** Visible lifecycle phase of a tracked temporary-pane offer card. */
internal enum class TmpOfferPhase {
    TRACKING,
    OFFERED,
}

/** Verified temporary-pane registry row from a complete status/probe reply. */
internal data class TmpVerifiedTab(
    val tabId: String,
    val label: String,
    val live: Boolean,
)

/** Exact identity of one registered temporary-pane record (guards reuse of tab ID or label). */
internal data class TmpOfferIdentity(
    val serverId: String,
    val tabId: String,
    val label: String,
    val instanceId: Long,
    val sentAtWallMs: Long,
) {
    val key: TmpTabKey get() = TmpTabKey(serverId, tabId)
}

/**
 * Per-server token minted when a verified registry read begins ([TmpOfferRegistry.beginRegistryRead]),
 * binding reconciliation to that read's generation and the server's registration watermark at start.
 */
internal data class TmpRegistryReadToken(
    val serverId: String,
    val generation: Long,
    val registrationWatermark: Long,
)

/** UI-neutral snapshot of one tracked temporary pane and its finish-offer phase. */
internal data class TmpOfferCard(
    val serverId: String,
    val tabId: String,
    val label: String,
    val paneId: String?,
    val originPaneId: String?,
    val sentAtWallMs: Long,
    val phase: TmpOfferPhase,
    val instanceId: Long,
) {
    val key: TmpTabKey get() = TmpTabKey(serverId, tabId)
    val identity: TmpOfferIdentity get() = TmpOfferIdentity(serverId, tabId, label, instanceId, sentAtWallMs)
}

/** Verified pane status sample from a snapshot for one server. */
internal data class TmpPaneSample(
    val tabId: String,
    val paneId: String,
    val label: String,
    val status: Status?,
)

/**
 * S5a per-`(serverId, tabId)` offer registry wrapping unchanged [TmpOfferWatcher] instances,
 * with restart persistence via [TmpOpenedStore] and conservative reconciliation rules:
 * - Partial or missing pane snapshots break continuous DONE dwell without erasing registration.
 * - Permanent Keep dismissals and one-shot offer verdicts survive restart restore without re-emitting.
 * - Verified registry reconciliation requires a per-server [TmpRegistryReadToken] from [beginRegistryRead]
 *   (ignoring out-of-order, duplicate, or pre-restore reads and never pruning registrations created
 *   after the read began).
 * - Dismissals and removals require exact [TmpOfferIdentity] (including label, instanceId, and sentAtWallMs)
 *   so stale card callbacks cannot affect reused tabs or same-label replacements.
 */
internal class TmpOfferRegistry(
    private val store: TmpOpenedStore? = null,
) {
    private class Entry(
        var record: TmpOpenedRecord,
        val watcher: TmpOfferWatcher,
        val instanceId: Long,
        val registeredAtSeq: Long,
    ) {
        fun toCard(): TmpOfferCard = TmpOfferCard(
            serverId = record.serverId,
            tabId = record.tabId,
            label = record.label,
            paneId = record.paneId,
            originPaneId = record.originPaneId,
            sentAtWallMs = record.sentAtWallMs,
            phase = if (record.offered) TmpOfferPhase.OFFERED else TmpOfferPhase.TRACKING,
            instanceId = instanceId,
        )
    }

    private val lock = Any()
    private val entries = LinkedHashMap<TmpTabKey, Entry>()
    private var nextInstanceId: Long = 0L
    private val registrationSeq = HashMap<String, Long>()
    private val readGeneration = HashMap<String, Long>()
    private val appliedReadGeneration = HashMap<String, Long>()

    private fun nextRegistrationSeq(serverId: String): Long =
        ((registrationSeq[serverId] ?: 0L) + 1L).also { registrationSeq[serverId] = it }

    /**
     * Registers a newly sent temporary pane for tracking. Re-registering the same `(serverId, tabId)`
     * with the same [label] preserves any existing watcher, offer, or Keep dismissal; a different
     * [label] on a reused tab ID starts a fresh tracker.
     */
    fun register(
        serverId: String,
        tabId: String,
        label: String,
        paneId: String? = null,
        originPaneId: String? = null,
        sentAtWallMs: Long,
        nowMonoMs: Long,
    ): TmpOfferCard? = synchronized(lock) {
        if (serverId.isBlank() || tabId.isBlank() || label.isBlank() || sentAtWallMs < 0L) return null
        val key = TmpTabKey(serverId, tabId)
        val cleanPaneId = paneId?.takeIf { it.isNotBlank() }
        val cleanOriginId = originPaneId?.takeIf { it.isNotBlank() }
        val existing = entries[key]
        if (existing != null && existing.record.label == label) {
            var updated = false
            if (existing.record.paneId == null && cleanPaneId != null) {
                existing.record = existing.record.copy(paneId = cleanPaneId)
                updated = true
            }
            if (existing.record.originPaneId == null && cleanOriginId != null) {
                existing.record = existing.record.copy(originPaneId = cleanOriginId)
                updated = true
            }
            if (updated) persist()
            return if (existing.record.dismissed) null else existing.toCard()
        }
        val rec = TmpOpenedRecord(
            serverId = serverId,
            tabId = tabId,
            label = label,
            paneId = cleanPaneId,
            originPaneId = cleanOriginId,
            sentAtWallMs = sentAtWallMs,
        )
        val entry = Entry(rec, TmpOfferWatcher(nowMonoMs), ++nextInstanceId, nextRegistrationSeq(serverId))
        entries.remove(key)
        entries[key] = entry
        persist()
        return entry.toCard()
    }

    /**
     * Restores persisted records from [store], translating wall-clock [TmpOpenedRecord.sentAtWallMs]
     * into monotonic [TmpOfferWatcher.startedAtMs] and preserving Keep and one-shot offer flags.
     */
    fun restore(nowMonoMs: Long, nowWallMs: Long) = synchronized(lock) {
        entries.clear()
        for ((sid, gen) in readGeneration) {
            appliedReadGeneration[sid] = gen
        }
        val loaded = store?.load().orEmpty()
        for (rec in loaded) {
            val elapsedMs = (nowWallMs - rec.sentAtWallMs).coerceIn(0L, TmpOfferWatcher.NEVER_WORKING_MS)
            val watcher = TmpOfferWatcher(nowMonoMs - elapsedMs)
            if (rec.dismissed) watcher.dismiss()
            entries[TmpTabKey(rec.serverId, rec.tabId)] = Entry(
                rec,
                watcher,
                ++nextInstanceId,
                nextRegistrationSeq(rec.serverId),
            )
        }
    }

    /**
     * Feeds one pane snapshot for [serverId]. Never erases registrations. When [complete] is false,
     * breaks dwell for active entries via `null`. Returns newly triggered one-shot offer cards only.
     */
    fun observeSnapshot(
        serverId: String,
        panes: List<TmpPaneSample>,
        complete: Boolean,
        nowMonoMs: Long,
    ): List<TmpOfferCard> = synchronized(lock) {
        val newlyOffered = mutableListOf<TmpOfferCard>()
        var dirty = false
        for ((key, entry) in entries) {
            if (key.serverId != serverId) continue
            val rec = entry.record
            if (rec.dismissed) continue
            if (!complete) {
                if (!rec.offered) entry.watcher.observe(null, nowMonoMs)
                continue
            }
            val match = findMatchingSample(panes, rec)
            if (match != null && rec.paneId == null && match.paneId.isNotBlank()) {
                entry.record = rec.copy(paneId = match.paneId)
                dirty = true
            }
            if (entry.record.offered) continue
            if (entry.watcher.observe(match?.status, nowMonoMs)) {
                entry.record = entry.record.copy(offered = true)
                dirty = true
                newlyOffered += entry.toCard()
            }
        }
        if (dirty) persist()
        newlyOffered
    }

    /**
     * Mints a per-server token before starting an async verified registry read, binding reconciliation
     * to this read generation and the server's registration watermark at the moment the read started.
     */
    fun beginRegistryRead(serverId: String): TmpRegistryReadToken = synchronized(lock) {
        if (serverId.isBlank()) return TmpRegistryReadToken(serverId, 0L, 0L)
        val gen = (readGeneration[serverId] ?: 0L) + 1L
        readGeneration[serverId] = gen
        val watermark = registrationSeq[serverId] ?: 0L
        TmpRegistryReadToken(serverId, gen, watermark)
    }

    /**
     * Reconciles a read started with [beginRegistryRead] against a complete verified temporary-tab
     * registry list, or handles an unknown/partial check when [verifiedTabs] is null (breaks dwell
     * without erasing registrations). Out-of-order, duplicate, or pre-restore reads return empty;
     * registrations created after [read.registrationWatermark] are never pruned by this read.
     */
    fun reconcileRegistry(
        read: TmpRegistryReadToken,
        verifiedTabs: List<TmpVerifiedTab>?,
        nowMonoMs: Long,
    ): Set<TmpTabKey> = synchronized(lock) {
        val serverId = read.serverId
        if (serverId.isBlank()) return emptySet()
        val issued = readGeneration[serverId] ?: 0L
        val applied = appliedReadGeneration[serverId] ?: 0L
        if (read.generation <= 0L || read.registrationWatermark < 0L || read.generation > issued || read.generation <= applied) {
            return emptySet()
        }
        appliedReadGeneration[serverId] = read.generation
        if (verifiedTabs == null) {
            for ((key, entry) in entries) {
                if (key.serverId != serverId || entry.registeredAtSeq > read.registrationWatermark) continue
                if (!entry.record.dismissed && !entry.record.offered) {
                    entry.watcher.observe(null, nowMonoMs)
                }
            }
            return emptySet()
        }
        val live = HashSet<Pair<String, String>>(verifiedTabs.size)
        for (tab in verifiedTabs) {
            if (tab.live) live += tab.tabId to tab.label
        }
        val removed = LinkedHashSet<TmpTabKey>()
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val (key, entry) = it.next()
            if (key.serverId != serverId || entry.registeredAtSeq > read.registrationWatermark) continue
            if ((entry.record.tabId to entry.record.label) !in live) {
                removed += key
                it.remove()
            }
        }
        if (removed.isNotEmpty()) persist()
        removed
    }

    /** Permanently dismisses the entry matching exact [identity] ("Keep"), suppressing future offers. */
    fun dismissKeep(identity: TmpOfferIdentity): Boolean = synchronized(lock) {
        val entry = entries[identity.key] ?: return false
        if (!matchesIdentity(entry, identity)) return false
        entry.watcher.dismiss()
        if (!entry.record.dismissed) {
            entry.record = entry.record.copy(dismissed = true)
            persist()
        }
        true
    }

    /** Permanently dismisses the entry matching [card]'s exact identity ("Keep"). */
    fun dismissKeep(card: TmpOfferCard): Boolean = dismissKeep(card.identity)

    /** Removes the entry matching exact [identity] after a confirmed close. */
    fun remove(identity: TmpOfferIdentity): Boolean = synchronized(lock) {
        val entry = entries[identity.key] ?: return false
        if (!matchesIdentity(entry, identity)) return false
        entries.remove(identity.key)
        persist()
        true
    }

    /** Removes the entry matching [card]'s exact identity after a confirmed close. */
    fun remove(card: TmpOfferCard): Boolean = remove(card.identity)

    fun cardsFor(serverId: String, originPaneId: String? = null): List<TmpOfferCard> = synchronized(lock) {
        entries.values
            .filter { entry ->
                val rec = entry.record
                rec.serverId == serverId && !rec.dismissed && (originPaneId == null || rec.originPaneId == originPaneId)
            }
            .map { it.toCard() }
    }

    fun cardFor(key: TmpTabKey): TmpOfferCard? = synchronized(lock) {
        entries[key]?.takeIf { !it.record.dismissed }?.toCard()
    }

    fun isDismissed(key: TmpTabKey): Boolean = synchronized(lock) {
        entries[key]?.record?.dismissed == true
    }

    fun trackedKeys(serverId: String? = null): Set<TmpTabKey> = synchronized(lock) {
        entries.keys.filterTo(LinkedHashSet()) { serverId == null || it.serverId == serverId }
    }

    private fun matchesIdentity(entry: Entry, identity: TmpOfferIdentity): Boolean =
        entry.record.serverId == identity.serverId &&
            entry.record.tabId == identity.tabId &&
            entry.record.label == identity.label &&
            entry.instanceId == identity.instanceId &&
            entry.record.sentAtWallMs == identity.sentAtWallMs

    private fun findMatchingSample(panes: List<TmpPaneSample>, rec: TmpOpenedRecord): TmpPaneSample? {
        val candidates = panes.filter { it.tabId == rec.tabId && it.label == rec.label }
        return if (rec.paneId != null) {
            candidates.singleOrNull { it.paneId == rec.paneId }
        } else {
            candidates.singleOrNull()
        }
    }

    private fun persist() {
        store?.save(entries.values.map { it.record })
    }
}
