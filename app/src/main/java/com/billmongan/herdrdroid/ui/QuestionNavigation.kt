package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import com.billmongan.herdrdroid.AnswerPlan
import com.billmongan.herdrdroid.returnedPicks
import com.billmongan.herdrdroid.savedWords
import com.billmongan.herdrdroid.driveQuestions
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.tickState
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
    move: StepTap?, target: AppViewModel.CardTarget?, supplied: StructuredQuestion? = null,
    confirmed: () -> Boolean = { true },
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
    val connection = target?.connection ?: supplied
    val identity = listOf(connection, Occupant.of(pane), tabs.map { it.title })
    val present = run.plan
    val matching = present?.takeIf { it.binding == identity && it.ask == log }
    val stepLive = index?.let { log?.steps?.getOrNull(it) }
    val rows = stepLive?.liveChoices(live)
    val ready = log != null && index != null && rows != null && log.steps.map { it.header } ==
        tabs.filterNot { it.submit }.map { it.title } && tabs.lastOrNull()?.submit == true
    val onReview = log != null && index == log.steps.size && tabs.lastOrNull()?.submit == true &&
        tabs.dropLast(1).map { it.title } == log.steps.map { it.header }
    if (vm != null && target != null) {
        LaunchedEffect(lane, pane.namedSession) {
            KeyWorker.fetch({ vm.claudeDraftStore.get(lane.first, lane.second) }) { value ->
                if (run.plan == null) run.saved = value.getOrNull().orEmpty()
            }
        }
    }
    if (present != null && matching == null && !run.driving && present.returned.isEmpty() && !present.finished) {
        LaunchedEffect(present, identity, log) { present.fail("The question or connection changed. Check the live question.") }
    }
    if (present == null && run.saved.isNotEmpty()) {
        val saved = run.saved
        LaunchedEffect(saved, ready, onReview, log, identity, index) {
            if ((ready || onReview) && log != null && index != null && run.plan == null && !run.driving) {
                run.plan = returnedPicks(saved, log, identity, index)
            }
        }
        SelectionContainer { Text("Kept on this phone: " + savedWords(saved)) }
    }
    if (present != null && present.returned.isNotEmpty()) {
        val sameAsk = present.ask == log && present.binding.drop(1) == identity.drop(1)
        if (!sameAsk) Text("Earlier question: ${present.ask.question}")
        Text(present.returned)
        SelectionContainer { Text(present.words()) }
        if (sameAsk && vm != null && target != null && index != null &&
            (ready && index in present.answers || onReview && present.ask.steps.indices.all { !present.answers[it].isNullOrEmpty() })) {
            TextButton(onClick = {
                if (run.plan !== present || run.driving || !confirmed()) return@TextButton
                val restored = AnswerPlan(present.ask, identity, index)
                restored.answers = present.answers
                restored.confirmed = present.confirmed
                restored.typed = present.typed
                restored.returned = present.returned
                if (restored.restore(index)) {
                    run.plan = restored
                    vm.driveQuestions(run, target, live)
                }
            }) { Text("Send again") }
            if (onReview) {
                QuestionBacktrackRow(live, busy, move, null)
                return
            }
        }
        content(move)
        return
    }
    if (matching?.finished == true) return
    if (present?.submitting == true && present.binding.drop(1) == identity.drop(1)) {
        SendingAnswers(present, pane.agentName)
        return
    }
    if (matching != null || ready && !busy && (supplied != null || target != null && vm != null &&
            hasStableOccupant(pane) && vm.heldAnswers[lane] == null)) {
        val ask = checkNotNull(log)
        val plan = matching ?: remember(lane, identity, ask, index) {
            AnswerPlan(ask, identity, checkNotNull(index)).also { fresh ->
                if (live.multi) {
                    val selected = rows.orEmpty().filter { live.tickState().ticks[it.keys] == true }
                    if (selected.isNotEmpty()) {
                        fresh.answers = mapOf(index to selected.map { ask.steps[index].options[rows!!.indexOf(it)].label })
                        fresh.confirmed = fresh.answers
                    }
                }
            }
        }
        PlannedQuestion(plan, live) { edit ->
            if (run.plan !== plan && !confirmed()) return@PlannedQuestion
            if (run.driving && run.plan !== plan) return@PlannedQuestion
            run.plan = plan
            edit()
            if (vm != null && target != null) vm.driveQuestions(run, target, live)
            else plan.queue.firstOrNull()?.let { move(it.to, tabs[it.to]) }
        }
        return
    }
    if (connection == null || index == null) {
        content(move)
        return
    }
    val step: StepTap = { i, tab ->
        run.visit(i, index, log, identity)
        if (!busy && !run.moving && run.visits.size == 1 && i != index) {
            run.moving = true
            move(i, tab)
        }
    }
    if (run.visits.isEmpty()) {
        if (run.notice.isNotEmpty()) Text(run.notice)
        content(step)
        return
    }
    val head = run.visits.first()
    val drawn = run.visits.last()
    val known = run.expected?.steps?.getOrNull(drawn)
    val valid = identity == run.binding && (run.expected == null || run.expected == log)
    LaunchedEffect(head, run.origin, run.moving) {
        delay(30_000)
        run.stop()
    }
    LaunchedEffect(index, live, busy, valid, head, run.moving) {
        if (!valid || head !in tabs.indices) return@LaunchedEffect run.stop()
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

@Composable
private fun SendingAnswers(plan: AnswerPlan, agent: String) {
    var showCount by remember(plan) { mutableStateOf(false) }
    LaunchedEffect(plan) { delay(2000); showCount = true }
    Text(if (showCount) "${plan.confirmed.size} of ${plan.ask.steps.size} answers sent"
        else "Sending your answers to $agent")
}

@Composable
internal fun PlannedQuestion(plan: AnswerPlan, live: Prompt, change: (() -> Unit) -> Unit) {
    val index = plan.drawn
    val step = plan.ask.steps.getOrNull(index)
    val tabs = live.shownParts().tabs.mapIndexed { i, tab ->
        tab.copy(current = i == index, done = !plan.answers[i].isNullOrEmpty() || tab.done)
    }
    val move: StepTap = { i, _ -> change { plan.go(i, android.os.SystemClock.elapsedRealtime()) } }
    Column {
        QuestionSteps(live.shownParts().copy(tabs = tabs), move)
        if (step == null) {
            Text("Review your answers", color = Palette.Ink)
            plan.ask.steps.forEachIndexed { i, question ->
                Text(question.question)
                Text(plan.answers[i]?.joinToString(", ") ?: "Not answered")
            }
            Button(enabled = plan.ask.steps.indices.all { !plan.answers[it].isNullOrEmpty() },
                onClick = { change { plan.submit() } }) { Text("Submit answers") }
        } else {
            Text(step.question, color = Palette.Ink)
            val selected = plan.answers[index].orEmpty()
            step.options.forEachIndexed { row, option ->
                key(index, row, option.label) {
                    TextButton(onClick = {
                        change {
                            if (step.multi) {
                                val before = plan.answers[index].orEmpty()
                                val wanted = if (option.label in before) before - option.label else before + option.label
                                plan.checks(index, step.options.map { it.label }.filter { it in wanted })
                            } else plan.choose(index, row, android.os.SystemClock.elapsedRealtime())
                        }
                    }) { Text((if (option.label in selected) "✓ " else "") + option.label) }
                    option.note?.let { Text(it, color = Palette.Muted) }
                }
            }
            var text by remember(plan, index) { mutableStateOf("") }
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Type an answer") })
            if (text.isNotBlank()) Button(onClick = { change { plan.type(index, text) } }) { Text("Use this answer") }
        }
        QuestionBacktrackRow(live.copy(parts = live.shownParts().copy(tabs = tabs)), false, move, null)
    }
}
