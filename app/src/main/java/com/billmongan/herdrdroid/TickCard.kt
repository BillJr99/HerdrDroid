package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class TickDisplay(
    val wanted: Map<String, Boolean>, val sending: Set<String>, val submit: String?, val note: String?,
)

internal fun Prompt.queuesTicks(): Boolean = !terminalReview && !historyReviewOnly && !clipped &&
    !readingQuestion && !asksPermission(this) && (ompAsk != null || loneCheckbox ||
    claudeAsk && shownParts().tabs.size > 1)

private fun Prompt.tickState() = TickState(choices.filter { multi && isCheckbox(it.label) }.associate {
    it.keys to (!it.label.startsWith("[ ]") && it.label.first() !in "☐◻□")
}, claudeWriteIn)

private fun Prompt.sameStep(other: Prompt): Boolean {
    if (question != other.question || multi != other.multi || !other.queuesTicks()) return false
    if (ompAsk?.questions != other.ompAsk?.questions || ompAsk?.openAt != other.ompAsk?.openAt) return false
    if (shownParts().tabs.map { it.copy(done = false) } != other.shownParts().tabs.map { it.copy(done = false) }) return false
    fun rows(p: Prompt) = p.choices.filterNot { it.keys == OmpAsk.SUBMIT }.map {
        if (isCheckbox(it.label)) it.copy(label = it.label.substringAfter("] ")) else it
    }
    return rows(this) == rows(other)
}

internal fun AppViewModel.tickDisplay(server: String?, paneId: String, prompt: Prompt): TickDisplay? {
    if (server == null || !prompt.queuesTicks()) return null
    val card = tickCards[server to paneId]
    return if (card != null && card.matches(prompt)) card.display
        else TickDisplay(prompt.tickState().ticks, emptySet(), null, null)
}

internal fun AppViewModel.queueTick(a: HeldAnswer): Boolean {
    val key = a.server to a.pane.id
    val old = tickCards[key]
    val p = a.prompt
    val pick = (a.act as? AnswerAct.Pick)?.choice
    val typed = a.act as? AnswerAct.Typed
    if (!p.queuesTicks() || pick == null && typed == null || pick?.keys == "esc" ||
        pick != null && (approveAllAsk(p, pick) != null || cardChoiceBlockedReason(p, pick) != null)) {
        old?.stop()
        return false
    }
    val target = heldTarget(a) ?: run {
        old?.stop()
        return false
    }
    val card = old?.takeIf { it.active && it.matches(p) && it.sameTarget(target) }
        ?: TickCard(this, a, target).also { old?.stop(); tickCards[key] = it }
    val submit = pick != null && (pick.keys == OmpAsk.SUBMIT || pick == p.claudeCheckboxAction ||
        pick.label.equals("Submit answers", true))
    card.add(TickEdit(pick?.keys ?: typed?.choice?.keys ?: "text", a,
        toggle = p.multi && pick != null && isCheckbox(pick.label), submit = submit, text = typed?.text))
    return true
}

/** Both views share this sender. Only the original connection, occupant and question can spend a tap. */
internal class TickCard(
    private val vm: AppViewModel, private val first: HeldAnswer, private val target: AppViewModel.CardTarget,
) {
    private val key = first.server to first.pane.id
    private val call = vm.runningCall(first.server, first.pane.id, menu = first.prompt.claudeAsk)
    private val visit = vm.current?.id
    private var verified = first.prompt
    private var changed = false
    private val queue = TickQueue<HeldAnswer>(verified.tickState(), SystemClock::elapsedRealtime, ::publish, ::send)
    var display by mutableStateOf(TickDisplay(queue.read.ticks, emptySet(), null, null))
        private set
    val active get() = queue.failure == null
    fun matches(p: Prompt) = first.prompt.sameStep(p)
    fun sameTarget(t: AppViewModel.CardTarget) = t.connection === target.connection &&
        t.client === target.client && t.pane.sameCardOccupant(first.pane)

    private fun current() = vm.tickCards[key] === this && vm.current?.id == visit &&
        vm.heldTarget(first)?.let(::sameTarget) == true &&
        (call == null || vm.runningCall(first.server, first.pane.id, menu = first.prompt.claudeAsk) == call)

    fun stop() { changed = true; queue.stop() }
    fun closed() { if (!queue.submitting) stop() }

    private fun publish() {
        val problem = queue.failure?.let { rest ->
            val labels = rest.joinToString(", ") { if (it.text != null) "Typed answer" else it.action.label }
            val why = if (changed) "The question changed." else "The last change could not be confirmed."
            "$why Check the screen before trying again. Remaining steps: $labels"
        }
        display = TickDisplay(queue.wanted.ticks, queue.pending.mapTo(mutableSetOf()) { it.key },
            queue.pending.firstOrNull { it.submit && !queue.submitting }?.key, problem)
        if (problem != null) {
            vm.flash(problem)
            first.feedback(problem)
        }
    }

    fun add(edit: TickEdit<HeldAnswer>) {
        queue.add(edit)
        vm.viewModelScope.launch {
            try {
                queue.drain()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                queue.stop()
            }
            if (vm.tickCards[key] === this@TickCard && queue.pending.isEmpty() && active) vm.tickCards.remove(key)
        }
    }

    private suspend fun read(): Prompt? = with(vm) {
        target.freshAnswerGuarded(target.client, verified, fits = { _, _ -> true })?.first
    }

    private suspend fun send(edit: TickEdit<HeldAnswer>, expected: TickState, write: () -> Boolean): TickState? {
        if (!current()) { changed = true; return null }
        val live = read() ?: return null
        if (!matches(live) || !current()) { changed = true; return null }
        val same = if (verified.hasNativeClaudeChatAnswer()) claudeChatAnswerFits(verified, live)
            else cardAnswerStillFits(verified, live)
        if (!same || live.tickState() != queue.read) {
            changed = true
            return null
        }
        val tapped = edit.action
        val row = live.answerRows().singleOrNull { it.keys == edit.key }
        val act = when (val old = tapped.act) {
            is AnswerAct.Pick -> AnswerAct.Pick(row ?: return null)
            is AnswerAct.Typed -> AnswerAct.Typed(if (old.choice == null) null else row ?: return null, old.text)
            is AnswerAct.Key -> return null
        }
        val a = HeldAnswer(first.server, first.pane, live, act, tapped.label, tapped.fromQuestions,
            tapped.feedback, tapped.delivered).also { it.call = call }
        val result = vm.attempt(a, target, stillQueued = { current() && queue.pending.firstOrNull() === edit }) {
            write().also { if (it) publish() }
        }
        if (!result.committed && !result.delivered) return null
        if (result.said?.let { !it.startsWith("Sent ") } == true) return null
        if (!edit.toggle && (edit.text == null || !live.multi)) {
            vm.record(a, Arrival.ARRIVED)
            return expected
        }
        var last: TickState? = null
        repeat(4) {
            if (!current()) { changed = true; return null }
            val after = read()
            if (after != null) {
                if (!matches(after)) { changed = true; return null }
                last = after.tickState()
                if (last == expected) {
                    verified = after
                    return expected
                }
            }
            if (it < 3) delay(100)
        }
        return last
    }
}

/** An arrow can be lost too. Read its destination before spending another key. */
internal suspend fun AppViewModel.moveQueuedChoice(
    target: AppViewModel.CardTarget, shown: Prompt, choice: Choice, moves: List<String>,
    guard: CardGuard?, viewport: (String) -> Unit,
): CardGuard? {
    var checked = guard ?: return null
    var before = shown
    for (move in moves) {
        val rows = before.answerRows()
        val from = rows.indexOfFirst { it.keys == before.selected }
        if (from < 0) return null
        val next = rows.getOrNull(from + when (move) {
            "down", "right" -> 1
            "up", "left" -> -1
            else -> return null
        }) ?: return null
        sendCheckedCardInput(target.client, target.server, target.pane.id, before,
            CardInput.Keys(listOf(move)), checked, target.connection, remembered = false)
        val (live, proof) = target.freshAnswerGuarded(target.client, shown, onViewport = viewport,
            fits = { old, p -> p.selected == next.keys && (if (old.hasNativeClaudeChatAnswer())
                claudeChatAnswerFits(old, p) else cardAnswerStillFits(old, p)) }) ?: return null
        checked = proof ?: return null
        before = live
    }
    return checked.takeIf { before.selected == choice.keys }
}
