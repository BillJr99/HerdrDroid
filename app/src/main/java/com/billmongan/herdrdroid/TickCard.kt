package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class TickDisplay(
    val wanted: Map<String, Boolean>, val sending: Set<String>, val submit: String?, val note: String?,
)

internal fun Prompt.queuesTicks(): Boolean = !terminalReview && !historyReviewOnly && !clipped &&
    !readingQuestion && !asksPermission(this) && (ompAsk != null || loneCheckbox ||
    claudeAsk && shownParts().tabs.size > 1 ||
    (museAsk || openCodeForm) && multi && !partlyRead(this) && choices.any { isCheckbox(it.label) })

internal fun Prompt.tickState() = TickState(choices.filter { multi && isCheckbox(it.label) }.associate {
    it.keys to (!it.label.startsWith("[ ]") && it.label.first() !in "☐◻□")
}, claudeWriteIn)

/** Stable keys from the original card to the screen now. Only numbered, unambiguous rows can move. */
internal fun Prompt.rowKeys(other: Prompt): Map<String, String>? {
    if (question != other.question || multi != other.multi || !other.queuesTicks()) return null
    if (museAsk != other.museAsk || openCodeForm != other.openCodeForm) return null
    if (museAsk && shownParts().blocks != other.shownParts().blocks) return null
    if (ompAsk?.questions != other.ompAsk?.questions || ompAsk?.openAt != other.ompAsk?.openAt) return null
    if (shownParts().tabs.map { it.copy(done = false) } != other.shownParts().tabs.map { it.copy(done = false) }) return null
    fun rows(p: Prompt) = p.choices.filterNot { it.keys == OmpAsk.SUBMIT }.map {
        if (isCheckbox(it.label)) it.copy(label = it.label.substringAfter("] ")) else it
    }
    val original = rows(this)
    val now = rows(other)
    if (original == now) return emptyMap()
    if (original.size != now.size || original.any { it.keys.toIntOrNull() == null } ||
        original.map { it.keys }.toSet() != now.map { it.keys }.toSet()) return null
    return original.associate { row ->
        val moved = now.singleOrNull { it.copy(keys = row.keys) == row } ?: return null
        row.keys to moved.keys
    }.takeIf { it.values.toSet().size == original.size }
}

/** Check the same complete card, including all ticks, after undoing a numbering change. */
internal fun followTick(shown: Prompt, live: Prompt, act: AnswerAct): AnswerAct? {
    val keys = shown.rowKeys(live) ?: return null
    if (keys.isEmpty()) return followAnswer(shown, live, act)
    val ordered = shown.choices.map { row ->
        live.choices.singleOrNull { it.keys == (keys[row.keys] ?: row.keys) }?.copy(keys = row.keys) ?: return null
    }
    val aligned = live.copy(choices = ordered).withSpanOf(live)
    if (if (shown.hasNativeClaudeChatAnswer()) !claudeChatAnswerFits(shown, aligned) else !cardAnswerStillFits(shown, aligned)) return null
    fun row(c: Choice) = live.answerRows().singleOrNull { it.keys == (keys[c.keys] ?: c.keys) }
    return when (act) {
        is AnswerAct.Pick -> AnswerAct.Pick(row(act.choice) ?: return null)
        is AnswerAct.Typed -> act.copy(choice = act.choice?.let { row(it) ?: return null })
        is AnswerAct.Key -> null
    }
}

internal fun AppViewModel.tickDisplay(server: String?, paneId: String, prompt: Prompt): TickDisplay? {
    if (server == null || !prompt.queuesTicks()) return null
    val card = tickCards[server to paneId]?.takeIf { it.matches(prompt) }
    val display = card?.displayFor(prompt)
    return if (card?.active == true) display
        else TickDisplay(prompt.tickState().ticks, emptySet(), null, display?.note)
}

internal fun Prompt.isTickSubmit(pick: Choice) = pick.keys == OmpAsk.SUBMIT || pick == claudeCheckboxAction ||
    museAsk && pick.label == "Submit answer" || pick.label.equals("Submit answers", true)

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
    val toggle = p.multi && pick != null && isCheckbox(pick.label)
    val existing = old?.takeIf { it.active && it.matches(p) && it.sameTarget(target) }
    if (existing == null) {
        old?.stop()
        tickCards.remove(key)
        if (!toggle) return false
    }
    noteInstance(a)
    val card = existing ?: TickCard(this, a, target).also { tickCards[key] = it }
    val submit = pick != null && p.isTickSubmit(pick)
    card.add(TickEdit(card.originalKey(p, a.choice?.keys ?: "text"), a,
        toggle = toggle, submit = submit, text = typed?.text))
    return true
}

internal const val LOCKED_BEFORE_SENT = "The app locked before every step was sent."

/** Both views share this sender. Only the original connection, occupant and question can spend a tap. */
internal class TickCard(
    private val vm: AppViewModel, private val first: HeldAnswer, private val target: AppViewModel.CardTarget,
) {
    private val key = first.server to first.pane.id
    private val call = vm.runningCall(first.server, first.pane.id, menu = first.prompt.claudeAsk)
    private val visit = vm.current?.id
    private var verified = first.prompt
    private var reason = ANSWER_UNCONFIRMED
    private var removal: Job? = null
    private val queue = TickQueue<HeldAnswer>(verified.tickState(), SystemClock::elapsedRealtime, ::publish, ::send)
    var display by mutableStateOf(TickDisplay(queue.read.ticks, emptySet(), null, null))
        private set
    val active get() = queue.failure == null
    fun matches(p: Prompt) = first.prompt.rowKeys(p) != null
    fun originalKey(p: Prompt, key: String) = first.prompt.rowKeys(p)?.entries?.find { it.value == key }?.key ?: key
    fun displayFor(p: Prompt): TickDisplay {
        val keys = first.prompt.rowKeys(p).orEmpty()
        if (keys.isEmpty()) return display
        return display.copy(wanted = display.wanted.mapKeys { keys[it.key] ?: it.key },
            sending = display.sending.mapTo(mutableSetOf()) { keys[it] ?: it })
    }
    fun sameTarget(t: AppViewModel.CardTarget) = t.connection === target.connection &&
        t.client === target.client && t.pane.sameCardOccupant(first.pane)

    private fun current() = vm.tickCards[key] === this && vm.current?.id == visit &&
        vm.heldTarget(first)?.let(::sameTarget) == true &&
        (call == null || vm.runningCall(first.server, first.pane.id, menu = first.prompt.claudeAsk) == call)

    fun stop(why: String = CURRENT_CARD_NOTE) {
        reason = why
        removal?.cancel()
        queue.stop()
        if (active && vm.tickCards[key] === this) vm.tickCards.remove(key)
    }
    fun closed() { if (!queue.submitting) stop() }

    private fun publish() {
        val problem = queue.failure?.let { rest ->
            val labels = rest.joinToString(", ") { if (it.text != null) "Typed answer" else it.action.label }
            for (edit in rest) {
                val typed = edit.action.act as? AnswerAct.Typed ?: continue
                if (!edit.action.mayHaveGone && vm.chatAnswerDraft(first.server, first.pane.id) == null) {
                    vm.setChatAnswerDraft(first.server, first.pane.id,
                        AppViewModel.ChatAnswerDraft(null, edit.action.prompt, typed.choice, typed.text))
                }
            }
            "$reason Remaining steps: $labels"
        }
        display = TickDisplay(queue.wanted.ticks, queue.pending.mapTo(mutableSetOf()) { it.key },
            queue.pending.firstOrNull { it.submit && !queue.submitting }?.key, problem)
        if (problem != null && !vm.paneOnScreen(first.server, first.pane.id) && !vm.listOnScreen) {
            vm.flash(problem)
        }
    }

    fun add(edit: TickEdit<HeldAnswer>) {
        removal?.cancel()
        queue.add(edit)
        vm.viewModelScope.launch {
            try {
                queue.drain()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                queue.stop()
            }
            if (vm.tickCards[key] === this@TickCard && queue.pending.isEmpty() && active) {
                removal?.cancel()
                removal = vm.viewModelScope.launch {
                    vm.tickIdlePause(3_000L)
                    if (vm.tickCards[key] === this@TickCard) vm.tickCards.remove(key)
                }
            }
        }
    }

    private suspend fun read(): Prompt? = with(vm) {
        target.freshAnswerGuarded(target.client, verified, fits = { _, _ -> true })?.first
    }

    private suspend fun send(edit: TickEdit<HeldAnswer>, expected: TickState, write: () -> Boolean): TickState? {
        val tapped = edit.action
        val live = verified
        val keyNow = first.prompt.rowKeys(live)?.get(edit.key) ?: edit.key
        val row = live.answerRows().singleOrNull { it.keys == keyNow }
        val act = when (val old = tapped.act) {
            is AnswerAct.Pick -> AnswerAct.Pick(row ?: return null)
            is AnswerAct.Typed -> AnswerAct.Typed(if (old.choice == null) null else row ?: return null, old.text)
            is AnswerAct.Key -> return null
        }
        val a = HeldAnswer(first.server, first.pane, live, act, tapped.label, tapped.fromQuestions,
            tapped.feedback, tapped.delivered).also { it.call = call; it.above = tapped.above }
        reason = ANSWER_UNCONFIRMED
        val result = vm.carryToWrite(a,
            stillQueued = { vm.tickCards[key] === this && vm.current?.id == visit && queue.pending.firstOrNull() === edit },
            beforeAnswer = {
                current() && write().also { if (it) {
                    tapped.mayHaveGone = true
                    publish()
                } }
            },
            onRefused = {
                tapped.mayHaveGone = false
                queue.refused(edit)
            }) ?: run {
                reason = a.note ?: CURRENT_CARD_NOTE
                return null
            }
        if (result.said?.let { !it.startsWith("Sent ") } == true) {
            reason = result.said ?: ANSWER_UNCONFIRMED
            if (!edit.toggle && edit.text == null) vm.record(a, Arrival.UNCONFIRMED)
            return null
        }
        if (!edit.toggle && (edit.text == null || !live.multi)) {
            vm.record(a, Arrival.ARRIVED)
            return expected
        }
        var last: TickState? = null
        repeat(4) {
            if (!current()) { reason = CURRENT_CARD_NOTE; return null }
            // Use the acknowledged tick only for the display. The next write still checks the live pane.
            val after = a.streamedStep?.takeIf { step -> it == 0 && matches(step) } ?: read()
            if (after != null) {
                if (!matches(after)) { reason = CURRENT_CARD_NOTE; return null }
                last = after.tickState().let { state -> state.copy(ticks = state.ticks.mapKeys { originalKey(after, it.key) }) }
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
