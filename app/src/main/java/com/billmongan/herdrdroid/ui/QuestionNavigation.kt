package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.questions.recommendedOf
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
    if (present != null && log != null && matching == null && !run.driving && present.returned.isEmpty() && !present.finished) {
        LaunchedEffect(present, identity, log) { present.fail("Could not verify the next step. Check the pane.") }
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
                restored.syncChecks(live)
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
        if (sameAsk && ready && index != null && vm != null && target != null && !busy && !run.driving) {
            val resume = remember(present, identity, index, live) {
                AnswerPlan(present.ask, identity, index).also {
                    it.answers = present.answers
                    it.confirmed = present.confirmed
                    it.typed = present.typed
                    it.syncChecks(live)
                }
            }
            PlannedQuestion(resume, live) { edit ->
                if (run.plan !== present || run.driving || !confirmed()) return@PlannedQuestion
                run.plan = resume
                edit()
                vm.driveQuestions(run, target, live)
            }
        } else content(move)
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

internal fun AppViewModel?.checkingAsk(server: String?, pane: Pane?): StructuredQuestion? {
    if (this == null || pane?.agent != "claude") return null
    return (logQuestionState(server, pane.id, pane.agent) as? LogQuestionState.Open)?.question
}

/** A log can supply the words while the screen is loading, but never a key or a write target. */
@Composable
internal fun CheckingAsk(ask: StructuredQuestion) {
    val plan = remember(ask) { AnswerPlan(ask, emptyList(), 0) }
    val tabs = ask.steps.mapIndexed { i, step -> QTab(step.header.orEmpty(), false, i == 0) }
    val preview = Prompt(ask.question, emptyList(), claudeAsk = true, logChecking = true,
        parts = QuestionParts(tabs.takeIf { it.size > 1 }.orEmpty(), emptyList()))
    PlannedQuestion(plan, preview) {}
}

@Composable
internal fun PlannedQuestion(plan: AnswerPlan, live: Prompt, change: (() -> Unit) -> Unit) {
    val index = plan.drawn
    val step = plan.ask.steps.getOrNull(index)
    val tabs = live.shownParts().tabs.mapIndexed { i, tab ->
        tab.copy(current = i == index, done = !plan.answers[i].isNullOrEmpty() || tab.done)
    }
    val move: StepTap = { i, _ -> change { plan.go(i, android.os.SystemClock.elapsedRealtime()) } }
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Orange)) {
      Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (live.logChecking) Text("Checking this question…", color = Palette.Muted)
        QuestionSteps(live.shownParts().copy(tabs = tabs), move.takeUnless { live.logChecking })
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
            val labels = step.options.map { it.label }
            val card = remember(plan, index) {
                Prompt(step.question, step.options.mapIndexed { i, option ->
                    Choice(option.label, (i + 1).toString(), false, description = option.note)
                }, claudeAsk = true, multi = step.multi, appOwned = true,
                    parts = QuestionParts(tabs, listOf(QBlock(QKind.TEXT, step.question))))
            }
            val source = LocalQuestionAdvice.current.takeUnless { live.logChecking }
            val current = live.takeIf { it.shownParts().tabs.getOrNull(index)?.current == true && step.liveChoices(it) != null }
            val advice = source?.step(plan.ask.callId, index, card, current)
            val own = recommendedOf(labels)
            val suggested = advice?.answers ?: listOfNotNull(own)
            val valid = suggested.isNotEmpty() && (step.multi || suggested.size == 1) &&
                suggested.all { pick -> labels.count { it == pick } == 1 }
            step.options.forEachIndexed { row, option ->
                key(index, row, option.label) {
                    val marked = valid && option.label in suggested
                    OutlinedButton(enabled = !live.logChecking, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .adviceMark(advice, option.label), shape = RoundedCornerShape(14.dp),
                        border = if (marked) BorderStroke(3.dp, Palette.Green) else BorderStroke(1.dp, Palette.Line),
                        onClick = {
                        change {
                            if (step.multi) {
                                val before = plan.answers[index].orEmpty()
                                val wanted = if (option.label in before) before - option.label else before + option.label
                                plan.checks(index, step.options.map { it.label }.filter { it in wanted })
                            } else plan.choose(index, row, android.os.SystemClock.elapsedRealtime())
                        }
                    }) {
                        Column(Modifier.fillMaxWidth()) {
                            AdviceLabeled(advice.marks(option.label), option.label == own, fromPicker = advice?.fromPicker == true) {
                                val name = if (source == null) option.label else option.label.withoutRecommendation()
                                Text((if (option.label in selected) "✓ " else "") + name, color = Palette.Ink)
                            }
                            option.note?.let { Text(it, color = Palette.Muted) }
                        }
                    }
                }
            }
            if (live.logChecking) return@Column
            var text by remember(plan, index) { mutableStateOf("") }
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Type an answer") })
            if (text.isNotBlank()) Button(onClick = { change { plan.type(index, text) } }) { Text("Use this answer") }
            key(plan, index) {
                QuestionAdviceLines(advice, labels, own, note = { source?.note(card) }, card = card,
                    onSend = if (!valid) null else ({
                        change {
                            if (step.multi) plan.checks(index, labels.filter { it in suggested })
                            else plan.choose(index, labels.indexOf(suggested.single()), android.os.SystemClock.elapsedRealtime())
                        }
                    }))
            }
        }
        QuestionBacktrackRow(live.copy(parts = live.shownParts().copy(tabs = tabs)), false, move, null)
      }
    }
}
