package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.UsageRequest
import com.billmongan.herdrdroid.herdr.pollQuota
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.afterResets
import com.billmongan.herdrdroid.herdr.current
import com.billmongan.herdrdroid.herdr.resetsInZone
import com.billmongan.herdrdroid.herdr.sameResetTime
import com.billmongan.herdrdroid.herdr.supersedes
import com.billmongan.herdrdroid.herdr.withNewest
import com.billmongan.herdrdroid.quota.estimateQuota
import com.billmongan.herdrdroid.quota.readQuotaReport
import com.billmongan.herdrdroid.quota.resolvePaceWindows
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.herdr.itemsForModel
import com.billmongan.herdrdroid.herdr.planForModel
import com.billmongan.herdrdroid.ui.paceExpired
import com.billmongan.herdrdroid.ui.paceStatus
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Ask the shared schedule at least this often, even before a server has a known report. */
internal const val REPORT_READ_EVERY_MS = 5 * 60_000L

/** Foreground and linked accounts also check the schedule between regular rounds. */
internal fun AppViewModel.reportDue(serverId: String, now: Long, known: Map<String, QuotaReading>): Boolean =
    (showQuotas && inFront && screenOn() && known.keys.any { QuotaProfiles.forAgent(it)?.reportOnly == true }) ||
        linkedReportDue(serverId, now, backgroundTry)

/**
 * 2.3.0: remembers the reading a newer one replaced, for estimates. While the new reading is under half an hour
 * after the stored previous one (and the window has not reset), the older base stays: a close pair gives a noisy rate.
 */
internal fun AppViewModel.rememberQuotaPrevious(serverId: String, key: String, old: QuotaReading?, new: QuotaReading) {
    if (old == null || new.at <= old.at) return
    val map = quotaPrevious.getOrPut(serverId) { mutableMapOf() }
    val stored = map[key]
    val left = stored?.plan
    val right = new.plan
    val sameWindow = left == null || right == null || (left.label == right.label && sameResetTime(left.resets, stored?.at ?: 0L, right.resets, new.at))
    if (stored != null && sameWindow && new.at - stored.at < 30 * 60_000L) return
    map[key] = old
}

/** Reads what is due of [s]'s usage on [h], a connection the app already has, and keeps whatever is newer than what is shown. */
internal suspend fun AppViewModel.readServerQuotas(s: Server, h: Herdr, fresh: List<Pane>, soon: Boolean = false,
    request: UsageRequest = UsageRequest.NORMAL) = coroutineScope {
    // The report and passive profiles share a polling lock. OpenCode and the agent token totals have their own input channel.
    if (s.id != current?.id) launch { readOpenCodeUse(s.id, h, fresh, soon) }
    launch { readAgentUse(s.id, h, fresh) }
    val stored = prefs.quotas(s.id).toMutableMap()
    val previousStored = stored.toMap()
    val now = System.currentTimeMillis()
    if (soon || reportDue(s.id, now, stored) || fresh.any { QuotaProfiles.forAgent(it.agent)?.reportOnly == true }) {
        val report = h.readQuotaReport(request).readings.mapValues { (_, r) -> r.resetsInZone(hostTzs[s.id]) }
        for ((key, reading) in report) {
            if (!reading.supersedes(stored[key], now)) continue
            val updated = resolvePaceWindows(prefs, s.id, key, reading.afterResets(stored[key]), stored[key],
                java.time.ZoneId.systemDefault())
            stored[key] = updated
            recordQuota(s.id, key, updated)
        }
    }
    val byAgent = fresh.mapNotNull { p -> QuotaProfiles.key(p.agent)?.let { it to p } }.groupBy({ it.first }, { it.second })
    for ((agentKey, list) in byAgent) {
        val profile = QuotaProfiles.forAgent(list.first().agent) ?: continue
        if (!profile.hasPassiveSource || profile.reportOnly) continue
        if (!soon && s.id == current?.id && profile.screenUsage != null) continue
        val r = try {
            h.pollQuota(list.map { it.id }, profile, inFront, request)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (r != null) {
            if (stored.withNewest(mapOf(agentKey to r), now)[agentKey] != r) continue
            val updated = resolvePaceWindows(prefs, s.id, agentKey, r.afterResets(stored[agentKey]), stored[agentKey],
                java.time.ZoneId.systemDefault())
            stored[agentKey] = updated
            recordQuota(s.id, agentKey, updated)
        }
    }
    // The open server's own round may have saved newer readings meanwhile.
    prefs.saveQuotas(s.id, prefs.quotas(s.id).withNewest(stored, now))
    serverQuotas = serverQuotas + (s.id to serverQuotas[s.id].orEmpty().withNewest(stored, now))
    // 2.3.0: every server keeps the reading a newer one replaced, for estimates of its own figures.
    for ((key, r) in stored) rememberQuotaPrevious(s.id, key, previousStored[key], r)
    // The open server's cards take the new readings at once.
    if (s.id == current?.id) quotas = quotas.withNewest(stored, now)
}

/** Whether [serverId] can't be read now, so what is shown of it is only the last known. */
internal fun AppViewModel.quotaOffline(serverId: String): Boolean =
    (serverId == current?.id && link != Link.CONNECTED) || paneBadgesBlocked(serverId)

/** [pane]'s hold; one with [PaneQuotaHold.none] when its server listed the holds without it, null when that isn't known. */
internal fun listedHold(pane: Pane): PaneQuotaHold? =
    pane.quotaHold ?: PaneQuotaHold(null, Instant.EPOCH, none = true).takeIf { pane.holdsRead }

/**
 * What to show for [pane] on [serverId] (2.2.32): [own], what is known of its server's account (or of the one it is set
 * to share), else the newest current figure another saved server has for that kind of agent, named after that server.
 * Which account a pane is signed in to is not known, so such a figure never counts as the pane's own ([QuotaReading.own]).
 */
internal fun AppViewModel.shownQuota(serverId: String, pane: Pane?, own: SourcedQuota?): QuotaReading? {
    val key = QuotaProfiles.key(pane?.agent)
    val (source, base) = shownQuotaBase(serverId, pane, own, key) ?: return null
    val previous = quotaPrevious[source]?.get(key)
    val now = System.currentTimeMillis()
    return estimateQuota(previous, base, now) { item ->
        if (previous == null) null else agentUse.samples.growth(source, key, item, previous.at, base.at, now)
    }
}

/** The real figure before any estimate: [shownQuota]'s old choice, plus the fallback to another saved server. */
private fun AppViewModel.shownQuotaBase(serverId: String, pane: Pane?, own: SourcedQuota?, key: String?): SourcedQuota? {
    if (!showQuotas || own?.reading?.plan != null) return own
    val agentKey = key?.takeUnless { QuotaProfiles.noPlan(pane?.agent) } ?: return own
    val now = System.currentTimeMillis()
    return servers.filter { it.id != serverId }.mapNotNull { s ->
        val there = quotas[agentKey]?.takeIf { s.id == current?.id } ?: serverQuotas[s.id]?.get(agentKey)
        there?.current(now)?.takeIf { it.plan != null }?.let { SourcedQuota(s.id, it.copy(from = s.label, offline = quotaOffline(s.id))) }
    }.maxByOrNull { it.reading.at } ?: own
}

/** Only the drawer and tab cards borrow pace. Dispatch and holds still use the pane's own quota. */
internal fun AppViewModel.panePaceFor(serverId: String, pane: Pane, isCurrent: Boolean): QuotaReading? {
    val local = quotaFor(serverId, pane, isCurrent)
    if (!showQuotas || QuotaProfiles.noPlan(pane.agent)) return local
    val now = Instant.now()
    val ms = now.toEpochMilli()
    val model = modelFor(serverId, pane.id)
    fun usable(r: QuotaReading) = !r.paceExpired(now) && r.planForModel(model) != null &&
        paceStatus(r.itemsForModel(model), ms, r.estimated, r.at, agent = com.billmongan.herdrdroid.herdr.QuotaProfiles.forAgent(pane.agent)?.agents?.first()) != null
    if (local != null && (usable(local) || local.plan?.manual == true ||
            com.billmongan.herdrdroid.herdr.quotaHeldLabel(local, java.time.ZonedDateTime.now(), holdFor(serverId, pane), model) != null)) return local
    val agentKey = QuotaProfiles.key(pane.agent) ?: return local
    var paced: QuotaReading? = null
    for (s in servers) {
        if (s.id == serverId || quotaOffline(s.id)) continue
        val there = if (s.id == current?.id) quotas else serverQuotas[s.id].orEmpty()
        val r = there[agentKey]?.current(ms) ?: continue
        if (r.from == null && r.at > (paced?.at ?: 0L) && usable(r)) paced = r.copy(from = s.label)
    }
    return paced ?: local
}
