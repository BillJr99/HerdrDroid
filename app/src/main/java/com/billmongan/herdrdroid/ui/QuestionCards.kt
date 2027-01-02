package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalConfiguration
import com.billmongan.herdrdroid.questions.QuestionAnswer
import com.billmongan.herdrdroid.questions.QuestionItem
import com.billmongan.herdrdroid.questions.QuestionPrompt
import com.billmongan.herdrdroid.questions.QuestionRows
import com.billmongan.herdrdroid.sendQuestionAnswer
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

/*
 * hd-async-questions-1231 part 4: the queue's cards in Waiting on you. Every question of a set is on one card, with the
 * recommended option marked, typed text where it is allowed, several choices, an explicit skip for each question and
 * an Answer later that never answers. The card reads the queue item through the same line as chat and dialogs.
 *
 * A choice is not a command: there is no code here, and nothing on the card reads like an approval. An answer goes out
 * once, through [AppViewModel.sendQuestionAnswer], and only after the tool confirms it.
 */

/** The choices for one card so far: picked labels, typed text, and the questions explicitly skipped. */
internal data class QuestionDraft(
    val picks: Map<Int, Set<String>> = emptyMap(),
    val texts: Map<Int, String> = emptyMap(),
    val skipped: Set<Int> = emptySet(),
) : java.io.Serializable {
    fun answers(item: QuestionItem): List<QuestionAnswer>? {
        val rows = mutableListOf<QuestionAnswer>()
        item.questions.forEachIndexed { i, q ->
            if (i in skipped) {
                rows += QuestionAnswer(i, null, null, skipped = true)
                return@forEachIndexed
            }
            val labels = picks[i].orEmpty()
            val text = texts[i]?.takeIf { it.isNotBlank() }
            val count = labels.size + if (text == null) 0 else 1
            if (count == 0 || !q.multi && count > 1 || text != null && !q.freeText) return null
            labels.forEach { rows += QuestionAnswer(i, it, null) }
            if (text != null) rows += QuestionAnswer(i, null, text)
        }
        return rows
    }
}

/** Keep each draft with its own server, request and digest while another card is open. */
@Composable
internal fun QuestionDeck(vm: AppViewModel) {
    val queue = vm.waiting.questionRows
    val rows = queue.visible()
    // Save by exact identity. The same map serves the sheet and the full page.
    rememberSaveable(saver = Saver<QuestionRows, HashMap<String, QuestionDraft>>(
        save = { it.saveDrafts() },
        restore = { saved -> queue.also { if (!vm.locked) it.restoreDrafts(saved) } }
    )) { queue }
    val row = queue.shown(rows) ?: return
    Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.6f).dp)
        .padding(horizontal = 12.dp, vertical = 6.dp).testTag("question-deck")) {
        if (rows.size > 1) Text("${rows.size - 1} more waiting", color = Palette.Muted)
        key(row.identity) {
            if (row.item.private) androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.runtime.saveable.LocalSaveableStateRegistry provides null
            ) { QuestionCard(vm, row, rows.size > 1) }
            else QuestionCard(vm, row, rows.size > 1)
        }
    }
}

@Composable
private fun QuestionCard(vm: AppViewModel, row: QuestionRows.QuestionRow, more: Boolean) {
    val item = row.item
    val queue = vm.waiting.questionRows
    val draft = queue.drafts[row.identity] ?: QuestionDraft()
    var note by remember(row.identity) { mutableStateOf("") }
    val busy = queue.busy(row)
    val scroll = rememberScrollState()
    val fieldY = remember { mutableStateMapOf<Int, Float>() }
    Surface(color = Palette.Card, shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("question-card-${item.id}")) {
        Column(Modifier.verticalScroll(scroll).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Question from ${item.agent.ifBlank { "an agent" }} on ${row.serverLabel}", color = Palette.Ink, fontSize = 15.sp)
            if (item.private) Text("(private)", color = Palette.Muted, fontSize = 12.sp)
            if (item.holdsWork && !item.defaulted) Text("This agent is waiting on this question.", color = Palette.OrangeInk, fontSize = 12.sp)
            when {
                item.defaulted -> QuestionDefaulted(item)
                !row.canAnswer -> {
                    Text(item.questions.first().text, color = Palette.Ink)
                    Text("Update the Questions plugin on this server to answer here.", color = Palette.OrangeInk)
                }
                else -> item.questions.forEachIndexed { i, q -> key(i) {
                    Box(Modifier.onGloballyPositioned { fieldY[i] = it.positionInParent().y }) {
                        QuestionField(i, q, draft,
                            agentPick = q.recommended.joinToString(", ").ifEmpty { null }, agentReason = q.recommendedReason,
                            onSendRecommended = if (q.recommended.isEmpty()) null else ({
                                val filled = draft.withRecommendations(item, i)
                                queue.drafts[row.identity] = filled
                                val answers = filled.answers(item)
                                if (answers == null) {
                                    note = "Question ${i + 1} chosen. Answer the rest to send."
                                    val next = item.questions.indices.firstOrNull { j -> j != i && filled.unanswered(item, j) } ?: -1
                                    if (next >= 0) {
                                        val y = fieldY[next]?.toInt() ?: 0
                                        vm.viewModelScope.launch { scroll.animateScrollTo(y) }
                                    }
                                } else vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                    vm.sendQuestionAnswer(row.serverId, item, answers)
                                }
                            }),
                            sending = busy, card = row.identity,
                            change = { if (!busy) { queue.drafts[row.identity] = it; note = "" } })
                    }
                } }
            }
            queue.warning(row.serverId)?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.sp) }
            if (row.identity in queue.unconfirmed) Text("Answer unconfirmed. Check the question before trying again.",
                color = Palette.OrangeInk, fontSize = 12.sp)
            if (note.isNotBlank()) Text(note, color = Palette.OrangeInk, fontSize = 12.sp,
                modifier = Modifier.testTag("question-note-${item.id}"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (more) OutlinedButton(onClick = { queue.later(row) }, enabled = !busy,
                    modifier = Modifier.testTag("question-later-${item.id}")) { Text("Answer later") }
                if (row.canAnswer && !item.defaulted) Button(onClick = {
                    val answers = draft.answers(item)
                    if (answers == null) {
                        note = "Every question needs an answer or a skip."
                    } else {
                        vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            vm.sendQuestionAnswer(row.serverId, item, answers)
                        }
                    }
                }, enabled = !busy && !queue.stale(row.serverId), modifier = Modifier.testTag("question-answer-${item.id}")) {
                    Text(if (busy) "Sending…" else "Answer")
                }
            }
        }
    }
}

/** A defaulted card says so in words; it never reads as a user answer. */
@Composable
internal fun QuestionDefaulted(item: QuestionItem) {
    val choices = item.defaultChoices.map { it.label }.ifEmpty { item.answers.mapNotNull { it.label ?: it.text } }
    Text(if (choices.isEmpty()) "No answer from the user. The agent skipped this question."
        else "No answer from the user. The agent goes on with its default: " + choices.joinToString("; "),
        color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("question-defaulted-${item.id}"))
}

/** The draft with the recommended option(s) filled for [index] and for every other open question that has one. */
internal fun QuestionDraft.withRecommendations(item: QuestionItem, index: Int): QuestionDraft {
    var d = this
    item.questions.forEachIndexed { i, q ->
        if (q.recommended.isEmpty()) return@forEachIndexed
        if (i == index || d.unanswered(item, i)) {
            d = d.copy(picks = d.picks + (i to q.recommended.toSet()), texts = if (!q.multi) d.texts - i else d.texts,
                skipped = if (i == index) d.skipped - i else d.skipped)
        }
    }
    return d
}

/** Whether question [index] still has no answer and no skip. */
internal fun QuestionDraft.unanswered(item: QuestionItem, index: Int): Boolean =
    picks[index].isNullOrEmpty() && texts[index].isNullOrBlank() && index !in skipped

@Composable
internal fun QuestionField(index: Int, q: QuestionPrompt, draft: QuestionDraft,
    agentPick: String? = null, agentReason: String? = null, onSendRecommended: (() -> Unit)? = null,
    sending: Boolean = false, card: Any? = null, change: (QuestionDraft) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("question-field-$index")) {
        Text(q.header, color = Palette.Ink, fontSize = 14.sp)
        Text(q.text, color = Palette.Muted, fontSize = 13.sp)
        q.options.forEach { option -> key(option.label) {
            Row(modifier = Modifier.fillMaxWidth()) {
                if (q.multi) {
                    Checkbox(checked = option.label in draft.picks[index].orEmpty(),
                        onCheckedChange = { on ->
                            val now = draft.picks[index].orEmpty()
                            change(draft.copy(picks = draft.picks + (index to if (on) now + option.label else now - option.label)))
                        })
                } else {
                    RadioButton(selected = option.label == draft.picks[index]?.singleOrNull(),
                        onClick = { change(draft.copy(picks = draft.picks + (index to setOf(option.label)), texts = draft.texts - index)) })
                }
                Text(option.label + if (option.label == q.default || option.label in q.recommended) " (recommended)" else "",
                    color = Palette.Ink, fontSize = 13.sp)
                if (option.description.isNotBlank()) Text(" - " + option.description, color = Palette.Muted, fontSize = 12.sp)
            }
        } }
        if (q.freeText) OutlinedTextField(value = draft.texts[index].orEmpty(), onValueChange = { change(draft.copy(texts = draft.texts + (index to it),
            picks = if (!q.multi && it.isNotBlank()) draft.picks - index else draft.picks)) },
            label = { Text(if (q.multi) "Additional answer" else "Or type an answer") }, modifier = Modifier.fillMaxWidth().testTag("question-text-$index"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (q.default != null) Text("If you do not answer: ${q.default}", color = Palette.Muted, fontSize = 12.sp)
            OutlinedButton(onClick = { change(draft.copy(skipped = if (index in draft.skipped) draft.skipped - index else draft.skipped + index)) },
                modifier = Modifier.testTag("question-skip-$index")) { Text(if (index in draft.skipped) "Unskip" else "Skip") }
        }
        if (agentPick != null) QuestionAdviceLines(advice = null, choices = q.options.map { it.label },
            agentPick = agentPick, agentReason = agentReason, onSend = onSendRecommended, sending = sending, card = card)
    }
}
