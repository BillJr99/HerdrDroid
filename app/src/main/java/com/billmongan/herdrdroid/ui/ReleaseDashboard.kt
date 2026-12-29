package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.*
import com.billmongan.herdrdroid.update.OkUpdateHttp
import com.billmongan.herdrdroid.update.updateUserAgent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ConnectedDashboard(vm: AppViewModel) {
    val boards by vm.boardStore.state.collectAsState()
    val servers = vm.servers.filter { vm.boardAvailable(it.id) }.associate { it.id to it.label }
    val http = remember { OkUpdateHttp() }
    val agent = updateUserAgent(vm.updates.installedVersion)
    ReleaseDashboard(boards.filterKeys { it in servers }, servers, { vm.leavePage() },
        checkRepo = { repo -> readDashboard(repo) { http.getText(it, agent) } },
        discover = { owner -> recentRepositories(owner) { http.getText(it, agent) } },
    )
}

@Composable
internal fun ReleaseDashboard(
    boards: Map<String, BoardServer>, servers: Map<String, String>, close: () -> Unit,
    checkRepo: (String) -> DashboardEvidence,
    discover: (String) -> List<String> = { emptyList() },
) {
    var recent by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var owner by rememberSaveable { mutableStateOf(APP_REPO.substringBefore('/')) }
    var finding by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val searchScope = rememberCoroutineScope()
    val groups = remember(boards, recent) { dashboardCards(boards, recent) }
    val choices = (listOf(APP_REPO) + groups.keys).distinctBy { it.lowercase() }
    var selected by rememberSaveable { mutableStateOf(APP_REPO) }
    val repo = selected.takeIf { it in choices } ?: APP_REPO
    Column(Modifier.fillMaxSize().background(Palette.Ground).padding(12.dp).testTag("release-dashboard")) {
        Row {
            Text("Release dashboard", Modifier.weight(1f), color = Palette.Ink, style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = close) { Text("Close") }
        }
        ChoiceMenu(repo, "Repository", "dashboard-repo", choices.map { it to it }) { selected = it }
        TextButton(onClick = { finding = true }, modifier = Modifier.testTag("dashboard-find")) {
            Text("Match repositories to cards")
        }
        if (finding) AlertDialog(
            onDismissRequest = { if (!searching) finding = false },
            title = { Text("Recent public repositories") },
            text = {
                Column {
                    OutlinedTextField(owner, { owner = it.trim(); problem = null }, enabled = !searching,
                        singleLine = true, label = { Text("GitHub user or organization") })
                    problem?.let { Text(it) }
                }
            },
            dismissButton = { TextButton(enabled = !searching, onClick = { finding = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(enabled = !searching && owner.isNotBlank(), modifier = Modifier.testTag("dashboard-load"),
                    onClick = {
                        searching = true
                        problem = null
                        searchScope.launch {
                            try {
                                val found = withContext(Dispatchers.IO) { discover(owner) }
                                val matched = dashboardCards(boards, found)
                                val first = found.firstOrNull { it in matched }
                                if (first == null) problem = "No public repositories matched the saved cards."
                                else {
                                    recent = ArrayList(found)
                                    selected = matched.keys.first { it.equals(first, true) }
                                    finding = false
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                problem = "Could not load repositories. Check the account and connection."
                            } finally {
                                searching = false
                            }
                        }
                    }) { Text(if (searching) "Loading…" else "Load repositories") }
            },
        )
        key(repo) {
            var evidence by remember { mutableStateOf(DashboardEvidence()) }
            var loading by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            val rows = groups[repo].orEmpty().sortedBy { it.card.status == "done" }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    TextButton(enabled = !loading, modifier = Modifier.testTag("dashboard-check"), onClick = {
                        loading = true
                        scope.launch {
                            try {
                                evidence = withContext(Dispatchers.IO) { checkRepo(repo) }
                            } finally {
                                loading = false
                            }
                        }
                    }) { Text(if (loading) "Checking…" else "Check GitHub") }
                    Text("Latest release: ${evidence.release ?: "Unknown"}", color = Palette.Ink)
                    Text("CI: ${evidence.ci ?: "Unknown"}", color = Palette.Ink)
                    Text("The latest workflow run may cover a different change.", color = Palette.Muted)
                }
                item {
                    Text(if (rows.isEmpty()) "No matching cards in the saved boards."
                        else "Saved boards · ${rows.count { it.card.status == "done" }} of ${rows.size} done",
                        color = Palette.Ink, style = MaterialTheme.typography.titleMedium)
                }
                items(rows) { (server, card) ->
                    val extra = card.data.optJSONObject("extra")
                    fun field(name: String) = (card.data.string(name) ?: extra?.string(name))?.takeIf { it.isNotBlank() }
                    val review = field("review") ?: if (card.status == "review") "In review" else "Unknown"
                    val build = buildResult(card) ?: field("ci") ?: field("build") ?: "Unknown"
                    val status = boardStatusLabel(card.status).ifBlank { "Unknown" }
                    val waiting = card.waitingOn.filter { boards[server]?.cards?.get(it)?.status != "done" }
                    val blocker = field("blocker") ?: waiting.joinToString().ifBlank { "Unknown" }
                    HorizontalDivider(color = Palette.Line)
                    Text(card.title.ifBlank { card.id }, color = Palette.Ink, style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(servers[server], card.owner.takeIf { it.isNotBlank() }, status).joinToString(" · "),
                        color = Palette.Ink)
                    Text("Review: $review · Build: $build", color = Palette.Muted)
                    if (card.status != "done") Text("Blockers: $blocker", color = Palette.Muted)
                }
            }
        }
    }
}
