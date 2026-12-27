package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.SearchRow
import com.billmongan.herdrdroid.SearchedServer
import com.billmongan.herdrdroid.herdr.ChatSearch
import com.billmongan.herdrdroid.openFound
import com.billmongan.herdrdroid.searchAllChats
import java.text.DateFormat
import java.util.Date

internal const val SEARCH_ALL_SCOPE =
    "Searches what you and your agents said in each agent's current chat and earlier sessions of the same agent in the same folder, on every server. " +
        "This includes the open Hermes pane chat. Tool output, thinking and Hermes Telegram conversations are not searched. Open chat first, then newest first, " +
        "at most 10 results for an agent and 100 for a server."

/** 2.3.1, "Search chats": the current chat of every agent on every server. */
@Composable
internal fun SearchAllScreen(vm: AppViewModel) {
    val state = vm.chatSearch
    val focus = LocalFocusManager.current
    val asked = state.asked
    // In the servers' own order, so a server's line does not move when another answers.
    val servers = state.found.values.toList()
    val rows = (state.local + servers.flatMap { it.rows })
        .distinctBy { "${it.serverId}|${it.paneId}|${it.hit.session?.ref ?: ""}|${it.hit.key}" }
        .sortedWith(compareBy<SearchRow> { it.past }.thenByDescending { it.hit.at ?: 0L })
    val (hereRows, others) = rows.partition { state.openPane == (it.serverId to it.paneId) }
    fun search() { focus.clearFocus(); vm.searchAllChats() }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = vm.chatToolBack }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            BarTitle("Search chats", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        OutlinedTextField(
            state.query, { state.query = it }, singleLine = true,
            label = { Text("Words to find (3 characters or more)") },
            trailingIcon = { TextButton(onClick = { search() }, enabled = state.query.trim().length >= ChatSearch.MIN,
                modifier = Modifier.testTag("search-all-submit")) { Text("Search") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("search-all-box"),
        )
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("search-all-list"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "scope") { Text(SEARCH_ALL_SCOPE, color = Palette.Muted, fontSize = 12.5.sp) }
            if (asked != null) {
                if (hereRows.isNotEmpty()) {
                    item(key = "here") { SearchHeading("This chat") }
                    items(hereRows, key = { "${it.serverId}|${it.paneId}|${it.hit.session?.ref ?: ""}|${it.hit.key}" }) { ResultCard(it, asked) { vm.openFound(it) } }
                }
                if (state.openPane != null) item(key = "others") { SearchHeading("Other chats") }
                items(servers.size, key = { "server$it" }) { ServerLines(servers[it]) }
                if (servers.all { it.done } && rows.isEmpty()) item(key = "none") { Text("Nothing found.", color = Palette.Ink) }
                items(others, key = { "${it.serverId}|${it.paneId}|${it.hit.session?.ref ?: ""}|${it.hit.key}" }) { ResultCard(it, asked) { vm.openFound(it) } }
            }
            val here = vm.current?.label
            if (here != null) item(key = "past") {
                TextButton(onClick = { vm.screen = Screen.Search }) { Text("Search past conversations on $here") }
            }
        }
    }
}

@Composable
private fun SearchHeading(label: String) {
    Text(label, color = Palette.Ink, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
}

@Composable
private fun ServerLines(s: SearchedServer) {
    Column(Modifier.fillMaxWidth()) {
        val count = "${s.rows.size} found"
        val line = when {
            !s.done -> if (s.pastRunning) "Searching earlier sessions" else "searching…"
            s.problem == null -> count
            s.fromPhone -> "${s.problem}. From this phone's copy: $count"
            else -> "${s.problem}. No copy on this phone to search."
        }
        Text("${s.label}: $line", color = if (s.problem != null) Palette.OrangeInk else Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        val notes = buildList {
            if (s.capped) add("Only the newest ${ChatSearch.MOST} are shown.")
            if (s.older.isNotEmpty()) add("More was left out (older messages or more matches): ${s.older.joinToString()}.")
            if (s.unread.isNotEmpty()) add("Not searched: ${s.unread.joinToString("; ")}.")
            val p = s.past
            if (p != null) {
                if (p.stopped > 0 && p.total > p.stopped) add("Stopped after ${p.stopped} sessions. Older ones were not searched.")
                if (p.cut == "hits") add("Only the newest ${ChatSearch.PAST_MOST} earlier-session hits are shown.")
                if (p.agy) add("Earlier sessions of Antigravity can't be listed.")
            }
        }
        notes.forEach { Text(it, color = Palette.Muted, fontSize = 12.5.sp) }
    }
}

@Composable
private fun ResultCard(r: SearchRow, query: String, onOpen: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).testTag("search-hit"),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val at = r.hit.at?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) } ?: "time not known"
            val head = r.hit.session?.let { s -> "Earlier session" + s.title?.let { " · $it" }.orEmpty() } ?: r.agent
            Text("$head · ${r.server} · $at", color = Palette.Blue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(if (r.hit.fromYou) "You" + if (r.fromPhone) " · phone copy" else "" else "Agent" + if (r.fromPhone) " · phone copy" else "",
                color = Palette.Muted, fontSize = 11.5.sp)
            val said = ChatSearch.plain(r.hit.snippet, query)
            val mark = ChatSearch.mark(said, query)
            Text(buildAnnotatedString {
                append(said)
                if (mark != null) addStyle(SpanStyle(fontWeight = FontWeight.Bold, background = Palette.Blue.copy(alpha = 0.22f)), mark.first, mark.last + 1)
            }, color = Palette.Ink, fontSize = 13.sp)
        }
    }
}
