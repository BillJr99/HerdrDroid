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
 * 2.3.5: reads each connected server's provider-usage file, at most once a minute. The other servers are read even
 * when the open one has no connection; a slow or dead one never holds up the rest. A server whose file is gone or
 * refused loses its entry, and an entry stays only when the read itself failed.
 */
fun AppViewModel.refreshProviderUsage() {
    val now = System.currentTimeMillis()
    if (now - lastProviderUsageRefresh < PROVIDER_USAGE_READ_EVERY_MS) return
    lastProviderUsageRefresh = now
    val open = herdr
    val ids = servers.map { it.id }.ifEmpty { listOfNotNull(current?.id) }
    viewModelScope.launch {
        coroutineScope {
            ids.map { sid ->
                launch {
                    val h: Herdr? = if (sid == current?.id) open
                        else fleet?.herdr(sid)?.takeIf { it.connectionIdentity != null }
                    // No link to this server: the read did not happen, so what it showed before stays.
                    if (h == null) return@launch
                    val json = try {
                        h.readProviderUsageFile()
                    } catch (_: Exception) {
                        return@launch
                    }
                    // No file, a link, too big, or a refused shape: nothing to show for this server any more.
                    if (json == null) {
                        providerUsages = providerUsages - sid
                        return@launch
                    }
                    val usage = parseProviderUsage(json, allowSynthetic = false)
                    if (usage.refused || usage.rows.isEmpty()) {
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

/** The phone reads the file at most this often, whatever asks. */
private const val PROVIDER_USAGE_READ_EVERY_MS = 60_000L

private var lastProviderUsageRefresh = 0L
