package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.logQuestionState
import com.billmongan.herdrdroid.tickState
import kotlinx.coroutines.delay

internal typealias StepTap = (Int, QTab) -> Unit

/** The log supplies words only. Never construct a key from the option number in the log. */
internal fun StructuredStep.liveChoices(p: Prompt): List<Choice>? {
    if (p.multi != multi || claudeAnswerText(p.question) != claudeAnswerText(question) ||
        p.clipped || p.terminalReview || p.readingQuestion || p.logChecking) return null
    val rows = p.choices.filterNot { it == p.claudeCheckboxAction || it.keys == "esc" || isTypedAnswerChoice(it.label) }
    val names = rows.map { claudeAnswerText(it.label.replace(Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+"""), "")) }
    return rows.takeIf { names == options.map { o -> claudeAnswerText(o.label) } && names.distinct().size == names.size }
}

private data class Visit(val index: Int, val picks: List<Int> = emptyList())

/** Keep the currently drawn tab separate from the one whose live answer controls are safe to use. */
@Composable
internal fun QuestionNavigation(
    vm: AppViewModel?, server: String?, pane: Pane?, live: Prompt, busy: Boolean,
    move: StepTap?, pick: (Choice) -> Unit, connection: Any?, supplied: StructuredQuestion? = null,
    content: @Composable (StepTap?) -> Unit,
) {
    if (pane?.agent != "claude" || move == null) {
        content(move)
        return
    }
    val tabs = live.shownParts().tabs
    val index = tabs.withIndex().singleOrNull { it.value.current }?.index
    val log = supplied ?: (vm?.logQuestionState(server, pane.id, pane.agent) as? LogQuestionState.Open)?.question
    val lane = server to pane.id
    var visits by remember(lane) { mutableStateOf(emptyList<Visit>()) }
    var origin by remember(lane) { mutableIntStateOf(-1) }
    var expected by remember(lane) { mutableStateOf<StructuredQuestion?>(null) }
    var binding by remember(lane) { mutableStateOf<List<Any?>?>(null) }
    var moving by remember(lane) { mutableStateOf(false) }
    val identity = listOf(connection, Occupant.of(pane), tabs.map { it.title })
    var note by remember(lane) { mutableStateOf("") }
    fun stop() {
        note = "The question changed or the connection stopped. Check the live question."
        visits = emptyList()
        moving = false
    }
    val step: StepTap = { i, _ ->
        if (visits.isEmpty()) {
            origin = index ?: -1
            expected = log
            binding = identity
            note = ""
        }
        visits = visits + Visit(i)
    }
    val held = vm?.questionPreviewPicks?.get(lane)
    if (visits.isEmpty()) {
        if (note.isNotEmpty()) Text(note)
        if (!held.isNullOrEmpty()) SelectionContainer { Text("Kept on this phone: $held") }
        content(step)
        return
    }
    val head = visits.first()
    val drawn = visits.last()
    val known = expected?.steps?.getOrNull(drawn.index)
    val valid = identity == binding && connection != null && (expected == null || expected == log)
    LaunchedEffect(head.index, origin, moving) {
        delay(15_000)
        stop()
    }
    LaunchedEffect(index, live, busy, valid, head, moving) {
        if (!valid || index == null || head.index !in tabs.indices) return@LaunchedEffect stop()
        if (busy) return@LaunchedEffect
        if (index != head.index) {
            if (index != origin) return@LaunchedEffect stop()
            if (!moving) {
                moving = true
                move(head.index, tabs[head.index])
            }
            return@LaunchedEffect
        }
        val target = expected?.steps?.getOrNull(index)
        val rows = target?.liveChoices(live)
        if (target != null && rows == null) return@LaunchedEffect stop()
        if (head.picks.isNotEmpty()) {
            if (rows == null || head.picks.any { it !in rows.indices }) return@LaunchedEffect stop()
            for (i in head.picks) {
                val choice = rows[i]
                if (!live.multi || live.tickState().ticks[choice.keys] == false) pick(choice)
            }
        }
        origin = index
        moving = false
        visits = visits.drop(1)
        if (visits.isEmpty()) vm?.questionPreviewPicks?.remove(lane)
    }
    Column {
        if (known == null) {
            Text("Loading question ${drawn.index + 1} of ${tabs.count { !it.submit }}")
        } else {
            Text(known.question, color = Palette.Ink)
            known.options.forEachIndexed { i, option ->
                TextButton(onClick = {
                    val last = visits.lastOrNull() ?: return@TextButton
                    if (last.index != drawn.index || !valid) return@TextButton
                    val selected = if (!known.multi) listOf(i) else if (i in last.picks) last.picks - i else last.picks + i
                    visits = visits.dropLast(1) + last.copy(picks = selected)
                    vm?.questionPreviewPicks?.set(lane, visits.flatMap { v ->
                        v.picks.mapNotNull { expected?.steps?.getOrNull(v.index)?.options?.getOrNull(it)?.label }
                    }.joinToString(", "))
                }) { Text((if (i in drawn.picks) "✓ " else "") + option.label) }
                option.note?.let { Text(it) }
            }
        }
        val marked = tabs.mapIndexed { i, tab -> tab.copy(current = i == drawn.index) }
        QuestionBacktrackRow(live.copy(parts = live.shownParts().copy(tabs = marked)), false, step, null)
    }
}
