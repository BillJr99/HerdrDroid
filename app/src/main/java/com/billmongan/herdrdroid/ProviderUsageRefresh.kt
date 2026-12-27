package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.UsageRequest
import com.billmongan.herdrdroid.herdr.UsageWindow
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.providerusage.ProviderSection
import com.billmongan.herdrdroid.providerusage.SourcedUsage
import com.billmongan.herdrdroid.providerusage.parseProviderUsage
import com.billmongan.herdrdroid.providerusage.providerSections
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** The providers whose bar the agent cards above already draw; these add only their other metrics. */
internal fun AppViewModel.shownProviders(): Set<String> =
    QuotaProfiles.builtIn.mapNotNull { it.reportProvider }.toSet()

/** The Usage screen's Providers part: every server's file merged, a provider's newest snapshot shown once. */
internal fun AppViewModel.providerUsageSections(): List<ProviderSection> =
    providerSections(providerUsages.values.toList(), System.currentTimeMillis(), shownProviders())

/**
 * 2.3.5: reads each connected server's provider-usage file when due. The other servers are read even
 * when the open one has no connection; a slow or dead one never holds up the rest. A server whose file is gone or
 * refused loses its entry, and an entry stays only when the read itself failed.
 */
internal fun AppViewModel.refreshProviderUsage(request: UsageRequest = UsageRequest.NORMAL) {
    val ids = servers.map { it.id }.ifEmpty { listOfNotNull(current?.id) }
    val connected = ids.filter { serverLive(it) }
    if (connected.isEmpty()) return
    viewModelScope.launch {
        coroutineScope {
            connected.map { sid ->
                launch {
                    val h = clientFor(sid) ?: return@launch
                    val polls = h.usagePolls
                    if (!polls.provider.start(polls.now(), request)) return@launch
                    val usage = try {
                        h.readProviderUsageFile()?.let { parseProviderUsage(it, allowSynthetic = false) }
                    } catch (_: Exception) {
                        polls.provider.finish(polls.now(), emptyList())
                        return@launch
                    }
                    val rows = usage?.rows.orEmpty().filter { it.errorClass == null && it.value != null }
                    polls.provider.finish(polls.now(), rows.map { row ->
                        val end = row.resetAtSec
                        val span = row.windowStartSec?.let { start -> end?.minus(start) }
                        UsageWindow(span, row.value.takeIf { row.metric == "used_percent" }, end?.times(1000))
                    })
                    if (clientFor(sid) !== h) return@launch
                    if (usage == null || usage.refused || (usage.rows.isEmpty() && usage.needsUpdate.isEmpty())) {
                        providerUsages = providerUsages - sid
                        return@launch
                    }
                    val label = servers.firstOrNull { it.id == sid }?.label ?: sid
                    providerUsages = providerUsages + (sid to SourcedUsage(sid, label, usage))
                }
            }.joinAll()
        }
    }
}
