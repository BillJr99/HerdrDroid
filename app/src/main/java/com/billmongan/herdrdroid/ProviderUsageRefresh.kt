package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.UsageRequest
import com.billmongan.herdrdroid.herdr.durationOf
import com.billmongan.herdrdroid.providerusage.ProviderUsage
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
internal fun AppViewModel.providerUsageSections(costs: com.billmongan.herdrdroid.providerusage.CostDisplay = com.billmongan.herdrdroid.providerusage.CostDisplay()): List<ProviderSection> =
    providerSections(providerUsages.values.toList(), System.currentTimeMillis(), shownProviders(), costs)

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
                    var windows = emptyList<UsageWindow>()
                    var noChannel = false
                    val usage = try {
                        h.readProviderUsageFile()?.let { parseProviderUsage(it, allowSynthetic = false) }
                            ?.also { windows = it.pollWindows() }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        noChannel = true
                        throw e
                    } catch (e: Exception) {
                        noChannel = e is HerdrError && e.exit == NO_CHANNEL
                        return@launch
                    } finally {
                        polls.provider.finish(polls.now(), windows, noChannel)
                    }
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

/** A named pool can identify the window even when the file omits its start time. */
internal fun ProviderUsage.pollWindows(): List<UsageWindow> = rows.mapNotNull { row ->
    if (row.errorClass != null || row.value == null) return@mapNotNull null
    val end = row.resetAtSec
    val span = row.windowStartSec?.let { start -> end?.minus(start) }
    UsageWindow(span ?: durationOf(row.pool.replace('_', ' ')), row.value.takeIf { row.metric == "used_percent" }, end?.times(1000))
}
