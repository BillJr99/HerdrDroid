package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneScreen
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.questions.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A saved Codex queue can outlive the turn that asked the question. */
internal fun PaneScreen.savedQuestion(pane: Pane): Prompt? {
    if (pane.isProbe || !fits(pane)) return null
    val blocked = listedStatus == Status.NEEDS_YOU
    val codex = pane.agent.equals("codex", true)
    if (!blocked && !codex) return null
    val text = viewport?.joinToString("\n") ?: return null
    val prompt = runCatching { detectPrompt(sanitizeLivePaneText(text), blocked, pane.agent, null) }
        .getOrNull() ?: return null
    return prompt.takeIf {
        blocked && it.choices.isNotEmpty() || codex && it.codexQuestion && (it.codexQueued || it.terminalReview)
    }
}

/** Display only. A sealed screen must never become a live card, an answer target or a timed default. */
internal class WaitingPreview(private val vm: AppViewModel) {
    private var saved by mutableStateOf<List<QuestionEntry>>(emptyList())
    private var load: Job? = null
    private val loaded = mutableSetOf<String>()

    private val readDuringLoad = mutableSetOf<String>()

    fun checked(key: String) {
        if (load?.isActive == true) readDuringLoad += key
        if (saved.any { it.key == key }) saved = saved.filterNot { it.key == key }
    }

    fun dropServer(id: String) {
        // Do not restore the same snapshot if a disk read finishes after disconnect.
        loaded += id
        saved = saved.filterNot { it.source.serverId == id }
    }

    fun clear() {
        readDuringLoad.clear()
        load?.cancel()
        load = null
        loaded.clear()
        saved = emptyList()
    }

    fun warm() {
        if (vm.locked) return
        val servers = vm.servers
        val ids = servers.mapTo(mutableSetOf()) { it.id }
        if (ids == loaded) return
        load?.cancel()
        loaded.retainAll(ids)
        saved = saved.filter { it.source.serverId in ids }
        load = vm.viewModelScope.launch {
            for (server in servers.filterNot { it.id in loaded }) {
                val entries = withContext(Dispatchers.IO) {
                    val raw = vm.chatStore?.loadScreens(server.id) ?: return@withContext emptyList()
                    val kept = KeptScreens.decode(raw, System.currentTimeMillis(), SystemClock.elapsedRealtime())
                        ?: return@withContext emptyList()
                    previews(server.id, server.label, kept)
                }
                if (vm.locked) return@launch
                if (server in vm.servers && loaded.add(server.id)) {
                    saved += entries.filterNot { it.key in readDuringLoad }
                }
            }
            readDuringLoad.clear()
        }
    }

    private fun previews(id: String, label: String, kept: KeptPanes): List<QuestionEntry> {
        val screens = kept.screens.associateBy { it.pane }
        return kept.panes.mapNotNull { pane ->
            val prompt = screens[pane.id]?.savedQuestion(pane) ?: return@mapNotNull null
            QuestionEntry(QuestionSource(id, label, false, pane), EntryState.READING, kept.savedAt, prompt)
        }
    }

    /** Called by composition, before DisposableEffect starts the first network round. */
    fun entries(): List<QuestionEntry> {
        if (vm.locked) return emptyList()
        val shown = vm.visibleQuestions().associateByTo(linkedMapOf()) { it.key }
        for ((key, e) in shown) {
            if (e.state == EntryState.READY && vm.questionsFeed.checking(key))
                shown[key] = e.copy(state = EntryState.READING, target = null)
        }
        val now = System.currentTimeMillis()
        val disk = saved.associateBy { it.key }
        for (source in vm.questionSources()) {
            if (vm.feedbackOnly(source.serverId, source.pane)) continue
            val old = shown[source.key]
            if (old != null) {
                if (!QuestionsAggregator.sameOccupant(old.source.pane, source.pane)) shown.remove(source.key)
                else if (old.state != EntryState.READING || old.readAt > 0) continue
            }
            val pane = source.pane
            // A saved Muse menu cannot confirm a new wait between tool calls.
            if (pane.agent.equals("muse", true)) continue
            val cached = vm.cardCache.get(source.serverId, pane.id, pane)
                ?: vm.cardCache.queuedPreview(source.serverId, pane)
            val restored = disk[source.key]?.takeIf { QuestionsAggregator.sameOccupant(it.source.pane, pane) }
            val prompt = cached?.prompt ?: vm.questionsFeed.aggregator.previous(source) ?: restored?.prompt
            if (prompt == null) {
                if (!source.candidate)
                    shown.putIfAbsent(source.key, QuestionEntry(source, EntryState.READING, now))
                continue
            }
            if (vm.forWaiting(source, QuestionRead(prompt, null))?.prompt == null) continue
            shown[source.key] = QuestionEntry(source, EntryState.READING, old?.since ?: restored?.since ?: now, prompt)
        }
        for (entry in saved) {
            if (entry.source.pane.agent.equals("muse", true)) continue
            val id = entry.source.serverId
            if (id in vm.deletedServers || vm.servers.none { it.id == id }) continue
            if (vm.current?.id == id && (vm.panesComplete || vm.panes.isNotEmpty()) ||
                id in vm.fleetStates || id in vm.serverPanes) continue
            shown.putIfAbsent(entry.key, entry)
        }
        return inboxOrdered(shown.values.toList())
    }
}
