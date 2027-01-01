package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.cardLineNext
import com.billmongan.herdrdroid.questions.QuestionAnswer
import com.billmongan.herdrdroid.questions.QuestionItem
import com.billmongan.herdrdroid.questions.QuestionPrompt
import com.billmongan.herdrdroid.questions.QuestionRows
import com.billmongan.herdrdroid.questions.QuestionSaid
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
) {
    /** The answers to send, or null while any question has neither an answer nor a skip. */
    fun answers(item: QuestionItem): List<QuestionAnswer>? {
        val rows = mutableListOf<QuestionAnswer>()
        item.questions.forEachIndexed { i, q ->
            when {
                i in skipped -> rows += QuestionAnswer(i, null, null, skipped = true)
                !q.multi && picks[i]?.singleOrNull() != null -> rows += QuestionAnswer(i, picks[i]!!.first(), null)
                q.multi && !q.freeText && picks[i].orEmpty().isNotEmpty() ->
                    picks[i].orEmpty().forEach { rows += QuestionAnswer(i, it, null) }
                q.freeText && texts[i]?.orBlank() != null -> rows += QuestionAnswer(i, picks[i]?.singleOrNull(), texts[i])
                else -> return null
            }
        }
        return rows
    }
}

internal fun String.orBlank(): String? = takeIf { it.isNotBlank() }

/** One queue card. Private items keep their words on the phone only; their identity never carries the words. */
@Composable
internal fun QuestionDeck(vm: AppViewModel) {
    val rows = vm.waiting.questionRows.visible()
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("question-deck"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row -> key(row.identity) { QuestionCard(vm, row) } }
    }
}

@Composable
private fun QuestionCard(vm: AppViewModel, row: QuestionRows.QuestionRow) {
    val item = row.item
    var draft by remember(row.identity) { mutableStateOf(QuestionDraft()) }
    var note by remember(row.identity) { mutableStateOf("") }
    var sent by remember(row.identity) { mutableStateOf(false) }
    Surface(color = Palette.Card, shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().testTag("question-card-${item.id}")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Question from ${item.agent.ifBlank { "an agent" }}", color = Palette.Ink, fontSize = 15.sp)
            if (item.private) Text("(private)", color = Palette.Muted, fontSize = 12.sp)
            if (item.holdsWork) Text("This agent is waiting on this question.", color = Palette.OrangeInk, fontSize = 12.sp)
            if (item.defaulted) {
                QuestionDefaulted(item)
            } else if (item.isUserAnswer) {
                Text("Answered by the user.", color = Palette.Ink, fontSize = 13.sp,
                    modifier = Modifier.testTag("question-user-answer-${item.id}"))
            } else {
                item.questions.forEachIndexed { i, q -> QuestionField(i, q, draft) { copy -> draft = copy } }
            }
            if (note.isNotBlank()) Text(note, color = Palette.OrangeInk, fontSize = 12.sp,
                modifier = Modifier.testTag("question-note-${item.id}"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.cardLineNext(row.serverId, row.paneId) },
                    modifier = Modifier.testTag("question-later-${item.id}")) { Text("Answer later") }
                Button(onClick = {
                    val answers = draft.answers(item)
                    if (answers == null) {
                        note = "Every question needs an answer or a skip."
                    } else {
                        vm.viewModelScope.launch {
                            when (val said = vm.sendQuestionAnswer(row.serverId, item, answers)) {
                                is QuestionSaid.Accepted -> { sent = true; note = ""; vm.cardLineNext(row.serverId, row.paneId) }
                                is QuestionSaid.Refused -> note = "Not sent: ${said.reason}. Your choices stay here."
                            }
                        }
                    }
                }, enabled = !sent && !item.defaulted && !item.isUserAnswer,
                    modifier = Modifier.testTag("question-answer-${item.id}")) { Text("Answer") }
            }
        }
    }
}

/** A defaulted card says so in words; it never reads as an answer Bill gave. */
@Composable
internal fun QuestionDefaulted(item: QuestionItem) {
    val choices = item.defaultChoices.map { it.label }.ifEmpty { item.answers.mapNotNull { it.label ?: it.text } }
    Text("No answer from the user. The agent goes on with its default: " + choices.joinToString("; "),
        color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("question-defaulted-${item.id}"))
}

@Composable
internal fun QuestionField(index: Int, q: QuestionPrompt, draft: QuestionDraft, change: (QuestionDraft) -> Unit) {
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
                        onClick = { change(draft.copy(picks = draft.picks + (index to setOf(option.label)))) })
                }
                Text(option.label + if (option.label == q.default) " (recommended)" else "",
                    color = Palette.Ink, fontSize = 13.sp)
                if (option.description.isNotBlank()) Text(" - " + option.description, color = Palette.Muted, fontSize = 12.sp)
            }
        } }
        if (q.freeText) OutlinedTextField(value = draft.texts[index].orEmpty(), onValueChange = { change(draft.copy(texts = draft.texts + (index to it))) },
            label = { Text("Or type an answer") }, modifier = Modifier.fillMaxWidth().testTag("question-text-$index"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (q.default != null) Text("If you do not answer: ${q.default}", color = Palette.Muted, fontSize = 12.sp)
            OutlinedButton(onClick = { change(draft.copy(skipped = if (index in draft.skipped) draft.skipped - index else draft.skipped + index)) },
                modifier = Modifier.testTag("question-skip-$index")) { Text(if (index in draft.skipped) "Unskip" else "Skip") }
        }
    }
}
