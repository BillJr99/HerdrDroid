package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Herdr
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
 * 2.3.5: reads each connected server's provider-usage file. The open server uses the app's own connection; the others
 * use theirs. A slow or dead server never holds up the rest, and a refused file is simply left out.
 */
fun AppViewModel.refreshProviderUsage() {
    val open = herdr ?: return
    val ids = servers.map { it.id }.ifEmpty { listOfNotNull(current?.id) }
    viewModelScope.launch {
        coroutineScope {
            ids.map { sid ->
                launch {
                    val h: Herdr? = if (sid == current?.id) open
                        else fleet?.herdr(sid)?.takeIf { it.connectionIdentity != null }
                    if (h == null) return@launch
                    val json = runCatching { h.readProviderUsageFile() }.getOrNull() ?: return@launch
                    val usage = parseProviderUsage(json, allowSynthetic = false)
                    if (usage.refused || usage.rows.isEmpty()) return@launch
                    val label = servers.firstOrNull { it.id == sid }?.label ?: sid
                    providerUsages = providerUsages + (sid to SourcedUsage(sid, label, usage))
                }
            }.joinAll()
        }
    }
}
