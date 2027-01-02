package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.logQuestionState
import com.billmongan.herdrdroid.QuestionRun
import com.billmongan.herdrdroid.asksPermission
import com.billmongan.herdrdroid.liveChoices
import kotlinx.coroutines.delay

internal typealias StepTap = (Int, QTab) -> Unit

/** Keep the currently drawn tab separate from the one whose live answer controls are safe to use. */
@Composable
internal fun QuestionNavigation(
    vm: AppViewModel?, server: String?, pane: Pane?, live: Prompt, busy: Boolean,
    move: StepTap?, pick: (Choice) -> Unit, connection: Any?, supplied: StructuredQuestion? = null,
    content: @Composable (StepTap?) -> Unit,
) {
    if (pane?.agent != "claude" || move == null || !live.claudeAsk || asksPermission(live)) {
        content(move)
        return
    }
    val tabs = live.shownParts().tabs
    val index = tabs.withIndex().singleOrNull { it.value.current }?.index
    val log = supplied ?: (vm?.logQuestionState(server, pane.id, pane.agent) as? LogQuestionState.Open)?.question
    val lane = server.orEmpty() to pane.id
    val run = remember(vm, lane) { vm?.questionRuns?.getOrPut(lane) { QuestionRun() } ?: QuestionRun() }
    val identity = listOf(connection, Occupant.of(pane), tabs.map { it.title })
    val step: StepTap = { i, _ -> run.visit(i, index ?: -1, log, identity) }
    if (run.visits.isEmpty()) {
        if (run.notice.isNotEmpty()) Text(run.notice)
        content(step)
        return
    }
    val head = run.visits.first()
    val drawn = run.visits.last()
    val known = run.expected?.steps?.getOrNull(drawn)
    val valid = identity == run.binding && connection != null && (run.expected == null || run.expected == log)
    LaunchedEffect(head, run.origin, run.moving) {
        delay(30_000)
        run.stop()
    }
    LaunchedEffect(index, live, busy, valid, head, run.moving) {
        if (!valid || index == null || head !in tabs.indices) return@LaunchedEffect run.stop()
        if (busy) return@LaunchedEffect
        if (index != head) {
            if (index != run.origin) return@LaunchedEffect run.stop()
            if (!run.moving) {
                run.moving = true
                move(head, tabs[head])
            }
            return@LaunchedEffect
        }
        val target = run.expected?.steps?.getOrNull(index)
        if (target != null && target.liveChoices(live) == null) return@LaunchedEffect run.stop()
        run.origin = index
        run.moving = false
        run.visits = run.visits.drop(1)
    }
    Column {
        if (known == null) {
            Text("Loading question ${drawn + 1} of ${tabs.count { !it.submit }}")
        } else {
            Text(known.question, color = Palette.Ink)
            known.options.forEach { option -> Text(option.label) }
        }
        val marked = tabs.mapIndexed { i, tab -> tab.copy(current = i == drawn) }
        QuestionBacktrackRow(live.copy(parts = live.shownParts().copy(tabs = marked)), false, step, null)
    }
}
