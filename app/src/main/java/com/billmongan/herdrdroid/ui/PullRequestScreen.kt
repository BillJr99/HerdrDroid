package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.billmongan.herdrdroid.*
import com.billmongan.herdrdroid.herdr.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun PullRequestScreen(vm: AppViewModel, page: Screen.Pull) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var card by remember { mutableStateOf<PullRequest?>(null) }
    var source by remember { mutableStateOf<PrTarget?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val browser = LocalUriHandler.current
    suspend fun refresh() {
        if (busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        busy = true
        try {
            val target = vm.prTarget(page.paneId) ?: error("Open a server and a pane with a working folder.")
            val result = target.pullRequest()
            check(target.matches(vm)) { "The pane changed. Refresh to try again." }
            source = target
            card = result
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            card = null
            error = if (e is IllegalStateException) e.message else "Could not read the pull request. Refresh to try again."
        } finally {
            busy = false
        }
    }
    LaunchedEffect(lifecycle, page) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                refresh()
                delay(60_000)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.screen = page.back }) { Text("Back") }
            Text("Pull request", color = Palette.Ink)
        }
        ScreenToast()
        PullRefresh(onRefresh = { refresh() }, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { item { Text(redactSecrets(it), color = Palette.Ink) } }
                val pr = card
                val target = source
                if (pr == null || target == null) {
                    if (busy) item { CircularProgressIndicator() }
                    return@LazyColumn
                }
                if (!target.matches(vm)) {
                    item { Text("The pane changed. Refresh to try again.", color = Palette.Ink) }
                    return@LazyColumn
                }
                fun draft(message: String) {
                    if (!target.matches(vm)) return
                    val old = vm.composerDraft(page.paneId)
                    vm.setComposerDraft(page.paneId, if (old.isBlank()) message else "$old\n$message")
                    vm.screen = Screen.Agent(page.paneId)
                }
                item {
                    Text("#${pr.number} ${pr.title}", color = Palette.Ink)
                    Text("${pr.branch} into ${pr.base} · ${if (pr.draft) "Draft" else pr.state}", color = Palette.Ink)
                    val conflicts = when (pr.conflicts) { true -> "Yes"; false -> "No"; null -> "Not known yet" }
                    Text("Conflicts: $conflicts", color = Palette.Ink)
                    Text("Review: ${pr.decision.ifBlank { "No decision" }}", color = Palette.Ink)
                }
                if (pr.conflicts == true) item {
                    TextButton(onClick = { draft("Resolve the conflicts in pull request #${pr.number}, then push.") }) {
                        Text("Ask the agent to resolve the conflicts")
                    }
                }
                if (pr.checks.isEmpty()) item { Text("No checks", color = Palette.Ink) }
                pr.checks.groupBy { it.group }.forEach { (group, checks) ->
                    item { Text("$group checks", color = Palette.Ink) }
                    items(checks) { check ->
                        val link = check.url
                        if (link == null) Text(check.name, color = Palette.Ink)
                        else TextButton(onClick = {
                            runCatching { browser.openUri(link) }.onFailure { error = "Could not open the check link." }
                        }) { Text(check.name) }
                        if (group == CheckGroup.Failed) TextButton(onClick = {
                            draft(listOfNotNull(check.name.replace(Regex("[\\p{Cntrl}]"), " "), link,
                                "Fix this check, then push.").joinToString("\n"))
                        }) { Text("Ask the agent to fix it") }
                    }
                }
                item { Text("Comments (${pr.comments.size})", color = Palette.Ink) }
                items(pr.comments) { comment ->
                    var expanded by remember(comment) { mutableStateOf(false) }
                    Text(comment.author, color = Palette.Muted)
                    val lines = comment.body.lines()
                    Text(if (expanded) comment.body else lines.take(20).joinToString("\n"), color = Palette.Ink)
                    if (lines.size > 20) TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Show less" else "Show more")
                    }
                }
            }
        }
    }
}
