package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OpenCodeUse
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Peek
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.UseSettings
import com.billmongan.herdrdroid.herdr.isOpenCode
import com.billmongan.herdrdroid.herdr.limitUse
import com.billmongan.herdrdroid.herdr.manualReading
import com.billmongan.herdrdroid.herdr.readOpenCodeUse
import com.billmongan.herdrdroid.herdr.spendLimitOnScreen
import com.billmongan.herdrdroid.store.AppPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The use is read from a log that can be large, so not with every round. */
private const val USE_EVERY_MS = 5 * 60_000L
private const val USE_SOON_MS = 60_000L

/** 2.3.1: what was read of each server's OpenCode, and the limits and prices the user set for it. */
internal class OpenCodeUsage(private val prefs: AppPrefs) {
    var use by mutableStateOf<Map<String, OpenCodeUse>>(emptyMap())
        private set
    private var saved by mutableStateOf<Map<String, UseSettings>>(emptyMap())
    private var screenHits by mutableStateOf<Map<String, Map<String, Long>>>(emptyMap())
    private val tried = mutableMapOf<String, Long>()
    /** Servers whose last read gave no answer. */
    var failed by mutableStateOf<Set<String>>(emptySet())
        private set

    fun settings(serverId: String): UseSettings = saved[serverId] ?: prefs.useSettings(serverId)

    fun save(serverId: String, settings: UseSettings) {
        prefs.saveUseSettings(serverId, settings)
        saved = saved + (serverId to settings)
        tried.remove(serverId)
    }

    fun forget(serverId: String) {
        prefs.saveUseSettings(serverId, null)
        saved = saved - serverId
        use = use - serverId
        screenHits = screenHits - serverId
    }

    /** [serverId]'s use with what its panes' screens show now. */
    fun of(serverId: String): OpenCodeUse? = use[serverId]?.copy(screenHits = screenHits[serverId].orEmpty())

    fun due(serverId: String, every: Long, now: Long): Boolean {
        if (now - (tried[serverId] ?: 0L) < every) return false
        tried[serverId] = now
        return true
    }

    fun took(serverId: String, read: OpenCodeUse?) {
        failed = if (read == null) failed + serverId else failed - serverId
        // A read from before a limit changed can end after the one that followed it.
        if (read != null && read.at >= (use[serverId]?.at ?: 0L)) use = use + (serverId to read)
    }

    /**
     * The ends of the panes' screens, which the app reads anyway. A limit text counts from when it was first seen, or from
     * the reply that failed with it; one that stays on the screen after a later reply is not a new one.
     */
    fun screens(serverId: String, panes: Collection<Pane>, tails: Map<String, Peek>, now: Long = System.currentTimeMillis()) {
        val old = screenHits[serverId].orEmpty()
        val read = use[serverId]
        val next = panes.filter { isOpenCode(it.agent) }.mapNotNull { p ->
            val tail = tails[p.id]?.tail ?: return@mapNotNull old[p.id]?.let { p.id to it }
            if (!spendLimitOnScreen(tail)) return@mapNotNull null
            val said = read?.panes?.get(p.id)?.let { ref -> read.providers.firstOrNull { it.store == ref.store && it.provider == ref.provider } }
            p.id to (old[p.id] ?: said?.hitAt?.takeIf { it > 0 } ?: now)
        }.toMap()
        if (next != old) screenHits = screenHits + (serverId to next)
    }
}

/** Reads [serverId]'s OpenCode use when it is due, and tells of a limit of the user's that was crossed. */
internal suspend fun AppViewModel.readOpenCodeUse(serverId: String, h: Herdr, panes: List<Pane>, soon: Boolean = false) {
    val open = panes.filter { isOpenCode(it.agent) }
    val settings = openCodeUsage.settings(serverId)
    if (!showQuotas || (open.isEmpty() && settings.limits.isEmpty())) return
    val now = System.currentTimeMillis()
    if (!openCodeUsage.due(serverId, if (soon) USE_SOON_MS else USE_EVERY_MS, now)) return
    val read = try {
        h.readOpenCodeUse(openCodeUseProgram, settings, open, now)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    if (servers.none { it.id == serverId } && current?.id != serverId) return
    openCodeUsage.took(serverId, read)
    if (read == null) return
    val items = settings.limits.mapNotNull { limitUse(it, read, settings, now).item(now) }
    if (items.isNotEmpty()) recordQuota(serverId, "opencode", QuotaReading(now, items))
}

/** Reads [serverId]'s use again; [soon] when the Usage screen was opened or a limit changed. */
internal fun AppViewModel.refreshOpenCodeUse(serverId: String?, soon: Boolean = true) {
    val id = serverId ?: return
    val h = (if (id == current?.id) herdr else fleet?.herdr(id))?.takeIf { it.connectionIdentity != null } ?: return
    viewModelScope.launch { runCatching { readOpenCodeUse(id, h, openPanes(id), soon) } }
}

/** [serverId]'s panes as last listed. */
internal fun AppViewModel.openPanes(serverId: String): List<Pane> =
    if (serverId == current?.id) panes else serverPanes[serverId].orEmpty()

internal fun AppViewModel.saveUseSettings(serverId: String, settings: UseSettings) {
    openCodeUsage.save(serverId, settings)
    refreshOpenCodeUse(serverId)
}

/** A figure OpenCode itself reported. No version of it does yet; if one is read, the user's limits step back. */
internal fun AppViewModel.realOpenCodeReading(serverId: String): QuotaReading? =
    (if (serverId == current?.id) quotas else serverQuotas[serverId].orEmpty())["opencode"]?.current(System.currentTimeMillis())?.takeIf { it.plan != null }

/** The quota of a pane that has none of its own: see [manualReading]. */
internal fun AppViewModel.manualQuota(serverId: String, pane: Pane?): QuotaReading? {
    if (!showQuotas || pane == null || !isOpenCode(pane.agent)) return null
    return manualReading(realOpenCodeReading(serverId), openCodeUsage.of(serverId), openCodeUsage.settings(serverId), pane.id, pane.cwd, System.currentTimeMillis())
        ?.copy(offline = quotaOffline(serverId))
}
