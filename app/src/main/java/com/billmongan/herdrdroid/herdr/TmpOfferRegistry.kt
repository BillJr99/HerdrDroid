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

/** UI-neutral snapshot of one tracked temporary pane and its finish-offer phase. */
internal data class TmpOfferCard(
    val serverId: String,
    val tabId: String,
    val label: String,
    val paneId: String?,
    val originPaneId: String?,
    val sentAtWallMs: Long,
    val phase: TmpOfferPhase,
) {
    val key: TmpTabKey get() = TmpTabKey(serverId, tabId)
}

/** Verified pane status sample from a snapshot for one server. */
internal data class TmpPaneSample(
    val tabId: String,
    val paneId: String,
    val label: String,
    val status: Status?,
)

/** Verified temporary-pane registry row from a complete status/probe reply. */
internal data class TmpVerifiedTab(
    val tabId: String,
    val label: String,
    val live: Boolean,
)

/**
 * S5a per-`(serverId, tabId)` offer registry wrapping unchanged [TmpOfferWatcher] instances,
 * with restart persistence via [TmpOpenedStore] and conservative reconciliation rules:
 * - Partial or missing pane snapshots break continuous DONE dwell without erasing registration.
 * - Permanent Keep dismissals and one-shot offer verdicts survive restart restore without re-emitting.
 * - Only a complete verified registry snapshot ([reconcileRegistry] with non-null list) prunes entries
 *   whose `(tabId, label)` is no longer live.
 */
internal class TmpOfferRegistry(
    private val store: TmpOpenedStore? = null,
) {
    private class Entry(
        var record: TmpOpenedRecord,
        val watcher: TmpOfferWatcher,
    ) {
        fun toCard(): TmpOfferCard = TmpOfferCard(
            serverId = record.serverId,
            tabId = record.tabId,
            label = record.label,
            paneId = record.paneId,
            originPaneId = record.originPaneId,
            sentAtWallMs = record.sentAtWallMs,
            phase = if (record.offered) TmpOfferPhase.OFFERED else TmpOfferPhase.TRACKING,
        )
    }

    private val lock = Any()
    private val entries = LinkedHashMap<TmpTabKey, Entry>()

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
        val entry = Entry(rec, TmpOfferWatcher(nowMonoMs))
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
        val loaded = store?.load().orEmpty()
        for (rec in loaded) {
            val elapsedMs = (nowWallMs - rec.sentAtWallMs).coerceIn(0L, TmpOfferWatcher.NEVER_WORKING_MS)
            val watcher = TmpOfferWatcher(nowMonoMs - elapsedMs)
            if (rec.dismissed) watcher.dismiss()
            entries[TmpTabKey(rec.serverId, rec.tabId)] = Entry(rec, watcher)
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
     * Reconciles [serverId] against a complete verified temporary-tab registry list, or handles an
     * unknown/partial check when [verifiedTabs] is null (breaks dwell without erasing registrations).
     * Returns the set of pruned [TmpTabKey]s.
     */
    fun reconcileRegistry(
        serverId: String,
        verifiedTabs: List<TmpVerifiedTab>?,
        nowMonoMs: Long,
    ): Set<TmpTabKey> = synchronized(lock) {
        if (verifiedTabs == null) {
            for ((key, entry) in entries) {
                if (key.serverId == serverId && !entry.record.dismissed && !entry.record.offered) {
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
            if (key.serverId != serverId) continue
            if ((entry.record.tabId to entry.record.label) !in live) {
                removed += key
                it.remove()
            }
        }
        if (removed.isNotEmpty()) persist()
        removed
    }

    /** Permanently dismisses [key] ("Keep"), hiding its card and suppressing future offers. */
    fun dismissKeep(key: TmpTabKey): Boolean = synchronized(lock) {
        val entry = entries[key] ?: return false
        entry.watcher.dismiss()
        if (!entry.record.dismissed) {
            entry.record = entry.record.copy(dismissed = true)
            persist()
        }
        true
    }

    /** Removes [key] after a confirmed close. */
    fun remove(key: TmpTabKey): Boolean = synchronized(lock) {
        if (entries.remove(key) == null) return false
        persist()
        true
    }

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
