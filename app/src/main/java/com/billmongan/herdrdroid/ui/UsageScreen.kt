package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.PhoneReport
import com.billmongan.herdrdroid.providerusage.providerSections
import com.billmongan.herdrdroid.shownProviders

import com.billmongan.herdrdroid.usageAccounts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.UsageAccount
import com.billmongan.herdrdroid.agentUseEntries
import com.billmongan.herdrdroid.contextPartsAt
import com.billmongan.herdrdroid.openContextParts
import com.billmongan.herdrdroid.providerUsageSections
import com.billmongan.herdrdroid.refreshProviderUsage
import com.billmongan.herdrdroid.herdr.UsageRequest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PlotPoint
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.resetMillis
import com.billmongan.herdrdroid.herdr.pacePreviewEnd
import com.billmongan.herdrdroid.herdr.usageWindowStart

/**
 * Every agent's usage across all saved servers: each account's latest percent, when it resets, and a chart
 * of the last week with lines at 80% and 95%.
 */
@Composable
fun UsageScreen(vm: AppViewModel) {
    var partsKey by remember { mutableStateOf<String?>(null) }
    var partsTarget by remember { mutableStateOf<PartsTarget?>(null) }
    val all = vm.usageAccounts()
    // The screen's own round: read when it opens, then every minute, and on a pull.
    var chartNow by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(vm.servers.any { vm.serverLive(it.id) }) {
        var request = UsageRequest.OPEN
        while (true) {
            chartNow = System.currentTimeMillis()
            vm.refreshUsageServers(request)
            vm.refreshProviderUsage(request)
            request = UsageRequest.NORMAL
            kotlinx.coroutines.delay(60_000)
        }
    }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.leavePage() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            BarTitle("Usage", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        val openCode = vm.openCodeServers()
        val unread = vm.unreadAgents(all)
        val costs = LocalCosts.current
        val providers = vm.providerUsageSections(costs)
        val agentTokens = vm.agentUseEntries()
        PullRefresh(
            onRefresh = { vm.refreshUsageServers(UsageRequest.PULL); vm.refreshProviderUsage(UsageRequest.PULL) },
            modifier = Modifier.fillMaxSize(),
        ) {
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(vm.seek) { if (vm.seek == SEEK_USAGE) { list.scrollToItem(Int.MAX_VALUE); vm.seek = null } }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Spacer(Modifier.height(6.dp)) }
            if (all.isEmpty() && openCode.isEmpty() && unread.isEmpty() && providers.isEmpty()) item {
                Text("No usage read yet. Readings appear here as the app checks each agent.", color = Palette.Muted)
            }
            items(all, key = { it.agent }) { entry ->
                Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(Pane("", "", "", entry.agent, Status.UNKNOWN, "", "").agentName,
                            color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        val heldLabels = entry.readings.filter { s -> panesOn(vm, s.serverId, entry.agent).any { p -> vm.holdFor(s.serverId, p)?.active(java.time.Instant.now()) == true } }
                            .mapNotNull { s -> vm.servers.firstOrNull { it.id == s.serverId }?.label }
                        if (heldLabels.size in 1 until entry.readings.size) {
                            Text("Held on ${heldLabels.joinToString(", ")}", color = Palette.OrangeInk, fontSize = 12.sp)
                        }
                        for ((index, source) in entry.readings.withIndex()) {
                            val r = source.reading
                            val server = source.serverId
                            val panes = panesOn(vm, server, entry.agent)
                            val old = r.past || r.offline || System.currentTimeMillis() - r.at > com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
                            if (entry.readings.size > 1 || old) {
                                val label = vm.servers.firstOrNull { it.id == server }?.label ?: server
                                Text(label + if (old) " · read ${ago(r.at)}" else "", color = Palette.Muted, fontSize = 12.sp)
                            }
                            if (entry.agent == "agy" && panes.isNotEmpty()) {
                                // Each open tab can use a different allowance.
                                for (pane in panes) {
                                    Text(pane.tabLabel.ifBlank { pane.id }, color = Palette.Muted, fontSize = 12.sp)
                                    QuotaHeldBadge(r, vm.modelFor(server, pane.id), vm.holdFor(server, pane))
                                }
                            } else {
                                QuotaHeldBadge(r, hold = panes.firstNotNullOfOrNull { p -> vm.holdFor(server, p)?.takeUnless { it.none } })
                            }
                            quotaStatusDetail(r, agent = entry.agent)?.let { Text(it.text, color = if (it.highlight) Palette.OrangeInk else Palette.Muted, fontSize = 12.sp) }
                            if (old) {
                                Text("Current usage is unknown. These are the last readings.", color = Palette.Muted, fontSize = 12.sp)
                            } else if (!r.estimated && System.currentTimeMillis() - r.at >= com.billmongan.herdrdroid.quota.ESTIMATE_MIN_AGE_MS) {
                                Text("Showing the last reading. No newer estimate is available.", color = Palette.Muted, fontSize = 12.sp)
                            }
                            r.items.forEach { i ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row {
                                        Text(i.label, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                        val shownEstimated = i.estimated
                                        Text("${quotaPercent(i.usedPercent)} used" + if (shownEstimated) " (estimated)" else "",
                                            color = if (i.usedPercent >= 80) Palette.OrangeInk else Palette.Muted,
                                            fontStyle = if (shownEstimated) FontStyle.Italic else FontStyle.Normal,
                                            fontSize = 13.sp)
                                    }
                                    i.resets?.takeUnless { r.past }?.let { quotaResetText(it) }?.let { Text("Resets $it", color = Palette.Muted, fontSize = 12.sp) }
                                    val points = entry.histories.getOrNull(index).orEmpty().mapNotNull { pt -> pt.used[i.label]?.let { PlotPoint(pt.at, it) } }
                                        // What the figure above adds to the last reading.
                                        .let { read -> if (i.estimated) read + PlotPoint(System.currentTimeMillis(), i.usedPercent, estimated = true) else read }
                                    val reset = i.resets?.takeUnless { r.past }?.let { resetMillis(it, r.at) }
                                    val start = reset?.let { usageWindowStart(i, it, java.time.ZoneId.systemDefault()) }
                                    val now = maxOf(chartNow, r.at)
                                    val previewEnd = if (old) null else i.pacePreviewEnd(now)
                                    if (previewEnd != null) {
                                        UseChart(listOf(PlotPoint(now, 0.0)), start = now, now = now, previewEnd = previewEnd)
                                    } else if (points.size >= 2 || (start != null && reset != null && now >= start && now < reset)) {
                                        val plot = points.ifEmpty { listOf(PlotPoint(r.at, i.usedPercent, estimated = i.estimated)) }
                                        UseChart(plot, reset = reset, start = start, now = now)
                                    } else Text("Not enough readings for a chart yet.", color = Palette.Muted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
            items(openCode, key = { "opencode-${it.id}" }) { OpenCodeUsageCard(vm, it) }
            if (agentTokens.isNotEmpty()) {
                item { Spacer(Modifier.height(12.dp)) }
                item { Text("Agent tokens", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink) }
            }
            items(agentTokens, key = { "agent-use-${it.serverId}-${it.agent}-${it.cwd}" }) { entry ->
                Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(Pane("", "", "", entry.agent, Status.UNKNOWN, "", "").agentName,
                            color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(vm.servers.firstOrNull { it.id == entry.serverId }?.label ?: entry.serverId, color = Palette.Muted, fontSize = 12.sp)
                        if (entry.cwd.isNotBlank()) Text(entry.cwd, color = Palette.Muted, fontSize = 12.sp)
                        AgentUseLine(entry.summary, onTap = {
                            val pane = vm.sessions().firstOrNull {
                                it.server.id == entry.serverId && it.pane.agent == entry.agent && it.pane.cwd == entry.cwd
                            }?.pane
                            val session = pane?.namedSession ?: pane?.sessionLog
                            vm.openContextParts(entry.serverId, entry.agent, entry.cwd, session)
                            partsTarget = PartsTarget(entry.serverId, entry.agent, entry.cwd, session)
                            partsKey = "${entry.serverId}|${entry.agent}|${entry.cwd}"
                        })
                    }
                }
            }
            items(unread, key = { "unread-${it.agent}" }) { UnreadAgentCard(it) }
            if (providers.isNotEmpty()) {
                item { Spacer(Modifier.height(12.dp)) }
                item { Text("Providers", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink) }
            }
            for (section in providers) {
                item(key = "provider-group-${section.group.name}") {
                    Text(section.group.title, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
                items(section.cards, key = { "provider-${section.group.name}-${it.providerId}" }) { ProviderCardView(it) }
                if (section.unavailable.isNotEmpty()) {
                    item(key = "provider-unavailable-${section.group.name}") { UnavailableProvidersView(section.unavailable) }
                }
                if (section.needsUpdate > 0) {
                    item(key = "provider-newer-${section.group.name}") {
                        Text("${section.needsUpdate} figures need a newer app", color = Palette.Muted, fontSize = 12.sp)
                    }
                }
            }
            val sources = all.flatMap { it.readings }.map { it.serverId } + agentTokens.map { it.serverId } +
                openCode.map { it.id } + vm.providerUsages.keys
            for (server in sources.distinct()) {
                item(key = "export-$server") {
                    Text("Usage on " + (vm.servers.firstOrNull { it.id == server }?.label ?: server))
                    ReportActions(vm, server) {
                        val sections = providerSections(listOfNotNull(vm.providerUsages[server]), System.currentTimeMillis(), vm.shownProviders(), costs)
                        PhoneReport("usage", buildString {
                            appendLine("HerdrDroid usage")
                            for (entry in agentTokens.filter { it.serverId == server && it.summary.read }) {
                                appendLine("${entry.agent} tokens today ${entry.summary.today}, week ${entry.summary.week}")
                            }
                            for ((window, rows) in vm.openCodeUsage.of(server)?.windows.orEmpty()) {
                                appendLine("OpenCode $window: ${rows.sumOf { it.tokens }} tokens")
                            }
                            for (card in sections.flatMap { it.cards }) for (line in card.lines) {
                                appendLine("${card.name} ${line.label}: ${line.valueText ?: "unavailable"}")
                            }
                            for (account in all) for (source in account.readings.filter { it.serverId == server }) {
                                appendLine("${account.agent} at ${java.time.Instant.ofEpochMilli(source.reading.at)}")
                                for (i in source.reading.items) appendLine("${i.label}: ${quotaPercent(i.usedPercent)} used")
                            }
                        }, server)
                    }
                }
            }
            item(key = "usage-alerts") { UsageAlertSetting(vm) }
            item { Spacer(Modifier.height(24.dp)) }
        }
        }
        val open = partsKey?.let { vm.contextParts.parts[it] }
        if (shouldShowPartsSheet(partsKey != null, open)) ContextPartsSheet(open!!) { partsKey = null; partsTarget = null }
        if (partsKey != null && open == null && vm.contextParts.failed[partsKey] == true) {
            val t = partsTarget
            AlertDialog(
                onDismissRequest = { partsKey = null; partsTarget = null },
                confirmButton = {
                    TextButton(onClick = {
                        if (t != null) vm.openContextParts(t.serverId, t.agent, t.cwd, t.session)
                    }) { Text("Try again") }
                },
                text = { Text("Could not read the log.") },
            )
        }
        if (partsKey != null && open == null && vm.contextParts.failed[partsKey] != true) AlertDialog(
            onDismissRequest = { partsKey = null; partsTarget = null },
            confirmButton = { TextButton(onClick = { partsKey = null; partsTarget = null }) { Text("Close") } },
            text = { Text("Reading the log…") },
        )
    }
}

/** hd238 B: the tap that opened the sheet, kept so Try again reads the same pane's session. */
private data class PartsTarget(val serverId: String, val agent: String, val cwd: String, val session: String?)

private fun panesOn(vm: AppViewModel, serverId: String, agent: String) = run {
    val stored = vm.serverPanes[serverId].orEmpty()
    if (stored.isEmpty() && serverId == vm.current?.id) vm.panes else stored
}.filter { com.billmongan.herdrdroid.herdr.QuotaProfiles.key(it.agent) == agent }
