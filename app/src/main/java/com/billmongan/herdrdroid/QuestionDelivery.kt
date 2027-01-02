package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.store.KeyWorker
import kotlinx.coroutines.*

internal fun AppViewModel.driveQuestions(run: QuestionRun, target: AppViewModel.CardTarget, original: Prompt) {
    val plan = run.plan ?: return
    val lane = target.server to target.pane.id
    if (plan.submitting) answerStatusChanged(target.server, target.pane)
    val words = if (plan.answers.isEmpty()) "" else plan.savedPicks()
    if (words.isNotEmpty()) KeyWorker.save { claudeDraftStore.put(lane.first, lane.second, words) }
    if (run.driving || plan.queue.isEmpty() || plan.returned.isNotEmpty()) return
    val owner = current?.id
    val bound = target.copy(held = true)
    run.driving = true
    viewModelScope.launch {
        try {
            val sender = QuestionDelivery(this@driveQuestions, bound, plan, original) {
                current?.id == owner && run.plan === plan && plan.returned.isEmpty()
            }
            while (plan.queue.isNotEmpty()) {
                // Fold rapid checkbox taps and Next into the same desired state.
                if (plan.queue.first().let { it.answer != null && it.at == it.to }) delay(120)
                val op = plan.start() ?: break
                if (!sender.applyVisit(op)) {
                    plan.fail(sender.reason)
                    break
                }
                plan.confirm(op)
                if (op.submit) {
                    submittedQuestions[lane] = AppViewModel.SubmittedQuestion(target.pane, sender.review ?: original)
                    run.saved = ""
                    KeyWorker.save { claudeDraftStore.clear(lane.first, lane.second) }
                }
            }
        } catch (e: CancellationException) {
            plan.fail("Sending stopped. Check Claude before trying again.")
            throw e
        } catch (_: Exception) {
            plan.fail("Could not confirm the answer. Check Claude before trying again.")
        } finally {
            run.driving = false
            if (plan.finished || plan.returned.isNotEmpty()) answerStatusChanged(target.server, target.pane)
            if (serverLive(target.server)) readAfter(target.server, target.pane.id)
        }
    }
}

private class QuestionDelivery(
    val vm: AppViewModel, val target: AppViewModel.CardTarget, val plan: AnswerPlan,
    val original: Prompt, val active: () -> Boolean,
) {
    val h = target.client
    val id = target.pane.id
    val lane = target.server to id
    private var laneMs = 0L
    var reason = "The question changed. Your answers are still on this phone."
    var review: Prompt? = null
        private set
    private val logged = LoggedAsk(plan.ask.steps.map { step ->
        LoggedQuestion(step.header, step.question, step.multi, step.options.map { it.label }, step.options.map { it.note.orEmpty() })
    })
    private val titles = original.shownParts().tabs.map { it.title }
    private fun same(): Boolean = active() && vm.run { target.isCurrent(h) } &&
        (vm.logQuestionState(target.server, id, "claude") as? LogQuestionState.Open)?.question == plan.ask &&
        (vm.current?.id != target.server || !vm.hermesUnconfirmed(id, keysOnly = true))

    private fun matches(p: Prompt, index: Int): Boolean {
        val tabs = p.shownParts().tabs
        if (!p.claudeAsk || p.terminalReview || p.historyReviewOnly || tabs.map { it.title } != titles ||
            tabs.withIndex().singleOrNull { it.value.current }?.index != index) return false
        return if (index == plan.ask.steps.size) tabs.last().submit
            else plan.ask.steps.getOrNull(index)?.liveChoices(p) != null
    }

    private data class Screen(val p: Prompt, val guard: CardGuard, val raw: String)
    private suspend fun read(index: Int): Screen? {
        if (!same()) return null
        var raw = ""
        val pair = vm.run { target.freshAnswerGuarded(h, original, plannedAsk = logged, onViewport = { raw = it },
            fits = { _, p -> matches(p, index) }) } ?: return null
        return Screen(pair.first, pair.second ?: return null, raw).takeIf { same() }
    }

    private suspend fun guarded(screen: Screen, op: AnswerVisit, ticks: Map<Int, Boolean>, pick: Int?): ClaudeBatchResult? {
        val queuedAt = SystemClock.elapsedRealtime()
        val release = vm.paneDispatch.acquireWithin(lane, 3000) ?: throw CardChanged()
        laneMs = SystemClock.elapsedRealtime() - queuedAt
        try {
            val permit = vm.writeGate.open(lane, WritePermit { active() && !vm.locked && h.connectionIdentity === target.connection })
                ?: throw CardChanged()
            return try {
                if (!same()) throw CardChanged()
                h.claudeAnswerBatch(id, target.connection, permit, screen.guard, screen.p,
                    ticks, pick, op.answer?.singleOrNull()?.takeIf { op.typed },
                    next = screen.p.multi && op.to == op.at + 1, submit = op.submit, raw = screen.raw,
                    ask = logged, before = plan.ask.steps.getOrNull(op.at)?.visibleTicks(screen.p))
            } finally { vm.writeGate.finish(lane, permit) }
        } finally { release() }
    }

    suspend fun applyVisit(op: AnswerVisit): Boolean {
        if (op.at != plan.remote || vm.answerInFlight(lane.first, id) || vm.heldAnswer(lane.first, id) != null) return false
        val start = SystemClock.elapsedRealtime()
        val screen = read(op.at) ?: return false
        val readMs = SystemClock.elapsedRealtime() - start
        if (!op.submit && op.at == plan.ask.steps.size && op.to == op.at) {
            if (!claudeReviewMatches(screen.p, plan.ask, plan.answers)) return false
            plan.confirmed = plan.answers
            return true
        }
        if (op.submit) {
            if (plan.confirmed != plan.answers || !claudeReviewMatches(screen.p, plan.ask, plan.confirmed)) return false
            review = screen.p
        } else if (op.answer == null) return move(screen, op)
        val step = plan.ask.steps.getOrNull(op.at)
        val labels = step?.options.orEmpty().map { it.label }
        val previous = plan.confirmed[op.at].orEmpty()
        val ticks = if (step?.multi == true && !op.typed) step.changes(previous, op.answer.orEmpty()) else emptyMap()
        val pick = if (step?.multi == false && !op.typed) labels.indexOf(op.answer?.single()) + 1 else null
        if (pick == 0) return false
        if (step?.multi == true && !op.typed) {
            val visible = step.visibleTicks(screen.p) ?: return false
            if (visible.any { (i, value) -> value != (labels[i-1] in previous) }) return false
            if (ticks.isEmpty() && op.at == op.to) return true
        }
        val result = guarded(screen, op, ticks, pick)
        if (result == null) {
            val ok = fallback(screen, op, ticks, pick)
            DiagLog.log("answer", "fallback=1 readMs=$readMs laneMs=$laneMs totalMs=${SystemClock.elapsedRealtime()-start}")
            return ok
        }
        DiagLog.log("answer", "keys=${result.keys} readMs=$readMs laneMs=$laneMs herdrMs=${result.herdrMs} commandMs=${result.elapsedMs} totalMs=${SystemClock.elapsedRealtime()-start}")
        if (!result.ok) {
            reason = if (result.row > 0) "Stopped at row ${result.row}. Check your answers." else "Could not confirm the answer. Check Claude."
            return false
        }
        if (op.submit) return true
        if (!same() || !result.proof.containsAll(ticks.keys) || pick != null && pick !in result.proof) return false
        val after = withContext(Dispatchers.Default) {
            val viewport = sanitizeStyledLivePaneText(result.viewport)
            ClaudeCompactAsk.card(viewport, logged) ?: detectPrompt(viewport, true, "claude")
        } ?: return false
        return same() && matches(after, op.to)
    }

    private suspend fun move(first: Screen, op: AnswerVisit): Boolean {
        if (op.to < op.at) reason = "Could not verify the earlier question. Check the pane. Your answers are still on this phone."
        var screen = first
        var at = op.at
        for (key in QuestionPills.claudeKeys(op.at, op.to)) {
            if (!same() || QuestionPills.focusOnTypedRow(screen.p)) return false
            val release = vm.paneDispatch.acquireWithin(lane, 3000) ?: return false
            try {
                val permit = vm.writeGate.open(lane, WritePermit { active() && !vm.locked }) ?: return false
                try {
                    vm.sendCheckedCardInput(h, lane.first, id, screen.p, CardInput.Keys(listOf(key)), screen.guard,
                        target.connection, permit, remembered = false)
                } finally { vm.writeGate.finish(lane, permit) }
            } finally { release() }
            at += if (op.to > at) 1 else -1
            delay(100)
            screen = read(at) ?: return false
        }
        reason = "The question changed. Your answers are still on this phone."
        return at == op.to
    }

    /** Only entered on a positive unsupported response before any input. Never retry an uncertain write. */
    private suspend fun fallback(first: Screen, op: AnswerVisit, ticks: Map<Int, Boolean>, pick: Int?): Boolean {
        suspend fun once(p: Prompt, act: AnswerAct): Boolean {
            if (!same()) return false
            val answer = HeldAnswer(lane.first, target.pane, p, act, "Question answer").also {
                it.provisional = true
                vm.noteInstance(it)
            }
            val t = vm.attempt(answer, target, stillQueued = ::same, beforeAnswer = ::same)
            return t.committed && !t.moved && (t.said == null || t.said!!.startsWith("Sent "))
        }
        var p = first.p
        if (op.submit) return once(p, AnswerAct.Pick(p.choices.first()))
        val step = plan.ask.steps[op.at]
        for ((i, wanted) in ticks) {
            val c = step.liveChoices(p)?.getOrNull(i-1) ?: return false
            val checked = p.tickState().ticks[c.keys] ?: return false
            if (checked == wanted) continue
            if (!once(p, AnswerAct.Pick(c))) return false
            p = read(op.at)?.p ?: return false
            if (p.tickState().ticks[c.keys] != wanted) return false
        }
        val act = when {
            op.typed -> AnswerAct.Typed(p.choices.singleOrNull { it.label != "Chat about this" && isTypedAnswerChoice(it.label) } ?: return false, op.answer!!.single())
            pick != null -> AnswerAct.Pick(step.liveChoices(p)?.getOrNull(pick-1) ?: return false)
            op.at == op.to -> return true
            else -> AnswerAct.Pick(p.claudeCheckboxAction ?: return false)
        }
        if (!once(p, act)) return false
        return read(op.to)?.p?.shownParts()?.tabs?.getOrNull(op.at)?.done == true
    }
}
