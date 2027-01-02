package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.addsUp
import com.billmongan.herdrdroid.herdr.ApprovalScope
import com.billmongan.herdrdroid.herdr.CHECKBOX_LABEL
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.approvalScope
import com.billmongan.herdrdroid.herdr.approveAllAsk
import com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.questions.ADVICE_BUSY
import com.billmongan.herdrdroid.questions.ADVICE_LATE
import com.billmongan.herdrdroid.questions.ADVICE_SOON
import com.billmongan.herdrdroid.questions.ADVICE_WAITING
import com.billmongan.herdrdroid.questions.ADVICE_OFF
import com.billmongan.herdrdroid.questions.QuestionAdvice
import com.billmongan.herdrdroid.questions.inertLine
import com.billmongan.herdrdroid.questions.onCard
import com.billmongan.herdrdroid.questions.ownRecommendation
import com.billmongan.herdrdroid.questions.plannedAdvice
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.questions.questionNote
import com.billmongan.herdrdroid.questions.recommendedOf

/** A waiting list can show several servers. Read advice only for the pane that owns this card. */
private fun pickerAdvice(p: Prompt): QuestionAdvice? {
    if (!p.codexQueued) return null
    val choice = com.billmongan.herdrdroid.questions.batchChoice(p, null) ?: return null
    return QuestionAdvice(listOf(choice.label), "Codex marked this option in the question.", fromPicker = true)
}

internal class QuestionAdviceSource(
    private val prompt: (Prompt) -> QuestionAdvice?, private val text: (TextQuestion) -> QuestionAdvice?,
    private val promptNote: (Prompt) -> String? = { null }, private val textNote: (TextQuestion) -> String? = { null },
    val onSettings: () -> Unit = {},
    val again: (Any) -> Unit = {},
    private val refreshPermission: (suspend (Prompt) -> Unit)? = null,
    private val planned: ((String, Int, Prompt) -> QuestionAdvice?)? = null,
) {
    fun note(p: Prompt) = promptNote(p)
    fun note(q: TextQuestion) = textNote(q)

    @Composable fun menu(p: Prompt): QuestionAdvice? {
        val advice = prompt(p) ?: pickerAdvice(p)
        if (advice == null && refreshPermission != null && com.billmongan.herdrdroid.asksPermission(p)) {
            val status = note(p)
            if (status == null || status == ADVICE_LATE || status.startsWith("No recommendation yet:") ||
                (status != ADVICE_BUSY && status.adviceClockRuns())) {
                LaunchedEffect(this, p) {
                    // Check promptly for two minutes, then leave late replies to the regular sync after ten.
                    kotlinx.coroutines.withTimeoutOrNull(600_000L) {
                        repeat(60) {
                            refreshPermission.invoke(p)
                            kotlinx.coroutines.delay(2_000)
                        }
                        repeat(32) {
                            refreshPermission.invoke(p)
                            kotlinx.coroutines.delay(15_000)
                        }
                    }
                }
            }
        }
        return atRest(p, advice)
    }
    @Composable fun step(call: String, index: Int, card: Prompt, live: Prompt?) =
        atRest(card, planned?.invoke(call, index, card) ?: live?.let(prompt) ?: if (planned == null) prompt(card) else null)

    @Composable fun prose(q: TextQuestion) = atRest(q, text(q))

    /** Advice above another card can move that card. Defer additions until lift, but drop stale advice immediately. */
    @Composable
    private fun atRest(question: Any, advice: QuestionAdvice?): QuestionAdvice? {
        val pressed = LocalCardPlace.current?.pressed == true
        val before = remember(question, pressed) { advice }
        return if (pressed && advice != null) before else advice
    }
}

/** The chat's PressGuard tracks presses already. Waiting also has rows without a PressGuard. */
internal fun Modifier.watchAdvicePress(cards: CardPlace): Modifier = pointerInput(cards) {
    try {
        awaitPointerEventScope {
            while (true) cards.pressed = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
        }
    } finally {
        cards.pressed = false
    }
}

internal val LocalQuestionAdvice = staticCompositionLocalOf<QuestionAdviceSource?> { null }

@Composable
internal fun WithQuestionAdvice(vm: AppViewModel, serverId: String?, paneId: String, content: @Composable () -> Unit) {
    val source = remember(vm, serverId, paneId) {
        serverId?.let {
            QuestionAdviceSource({ p -> vm.questionAdvice(it, paneId, p) }, { q -> vm.questionAdvice(it, paneId, q) },
                { p -> onCard(vm.questionNote(it, paneId, p)) }, { q -> onCard(vm.questionNote(it, paneId, q)) }, { vm.openAdviceSettings(it) },
                { card -> vm.waiting.batch.questionHints.askAgain(it) { q ->
                    when (card) {
                        is Prompt -> q.matches(it, paneId, card)
                        is TextQuestion -> q.matches(it, paneId, card)
                        else -> false
                    }
                } }, refreshPermission = { p -> vm.waiting.batch.questionHints.refreshPermission(it, paneId, p) },
                planned = { call, index, p -> vm.plannedAdvice(it, paneId, call, index, p) })
        }
    }
    CompositionLocalProvider(LocalQuestionAdvice provides source, content = content)
}

internal fun QuestionAdvice?.marks(label: String): Boolean =
    this != null && answers.any { it == label || it == label.replace(CHECKBOX_LABEL, "") }

internal fun Modifier.adviceMark(advice: QuestionAdvice?, label: String, shape: Shape = RoundedCornerShape(14.dp)): Modifier =
    if (!advice.marks(label)) this else background(Palette.GreenSoft, shape).border(3.dp, Palette.Green, shape)
        .semantics { contentDescription = (if (advice?.fromPicker == true) "Codex" else "Coordinator") + " recommends ${inertLine(label.replace(CHECKBOX_LABEL, "").withoutRecommendation())}" }

internal fun String.withoutRecommendation(): String {
    val suffix = "(Recommended)"
    return if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length).trimEnd().ifEmpty { this } else this
}

/**
 * [content] under its label, inside the button: PressGuard clips anything drawn beyond the button's edge. The label's
 * height is kept while there is none, half above and half under [content], so a label that comes later moves no button.
 */
@Composable
internal fun AdviceLabeled(marked: Boolean, agent: Boolean, focused: Boolean = false, fromPicker: Boolean = false, content: @Composable () -> Unit) {
    if (LocalQuestionAdvice.current == null) return content()
    if (!marked && !agent) {
        val half = Modifier.height(with(LocalDensity.current) { (LABEL_LINE / 2).sp.toDp() })
        Spacer(half); content(); Spacer(half)
        return
    }
    val label = if (!marked) "(Recommended)" else if (fromPicker) "Codex recommends" else "Coordinator recommends"
    val ink = if (focused) Palette.OnBlue else if (marked) Palette.Green else Palette.Muted
    Text(label, color = ink, fontSize = 13.sp, lineHeight = LABEL_LINE.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        fontWeight = if (marked) FontWeight.Bold else FontWeight.Normal)
    content()
}

private const val ADVICE_PROGRESS = "Recommendation on its way"
private const val LABEL_LINE = 16

internal val SETTING_NOTES = setOf(ADVICE_OFF, ADVICE_BUSY)

/**
 * hd236 B2/M3: "on its way" has a wall-clock end. A card that is already on screen must show the change without a touch
 * or new data, so while such a line is visible we wake once a second; nowhere else does this run.
 */
@Composable
internal fun rememberAdviceTick(): Long {
    var tick by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(1_000); tick++ }
    }
    return tick
}

/** True for a line whose words depend on the clock, so only those start the tick. */
internal fun String.adviceClockRuns(): Boolean =
    this == ADVICE_BUSY || this == ADVICE_WAITING || this == ADVICE_SOON || startsWith(ADVICE_PROGRESS) || endsWith(" s).")


/**
 * Why there is no advice (yet). Where the setting is the reason, a tap opens it. [note] is called again on every
 * [rememberAdviceTick] while its words depend on the clock, so a card that is already on screen shows the change with
 * no touch and no new data; the tick lives here, where the words are worked out, never in a caller that has already
 * finished them.
 */
@Composable
internal fun AdviceNote(note: @Composable () -> String?, tag: String, again: (() -> Unit)? = null, onSettings: () -> Unit) {
    val text = note() ?: return
    if (text.adviceClockRuns()) rememberAdviceTick()
    if (text == com.billmongan.herdrdroid.questions.ADVICE_CHAT_ONLY && again != null) {
        Column {
            Text(text, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.polite().testTag(tag))
            androidx.compose.material3.TextButton(onClick = again, modifier = Modifier.testTag("$tag-again")) { Text("Ask again") }
        }
        return
    }
    Text(text, maxLines = if (text.startsWith(ADVICE_PROGRESS)) 1 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = if (text in SETTING_NOTES) Palette.Blue else Palette.Muted, fontSize = 13.sp,
    modifier = (if (text in SETTING_NOTES) Modifier.clickable(role = Role.Button, onClick = onSettings).heightIn(min = 48.dp).wrapContentHeight() else Modifier).polite().testTag(tag))
}

/** After the controls, so a late reply does not push them down. */
@Composable
internal fun QuestionAdviceLines(advice: QuestionAdvice?, choices: List<String>, agentPick: String? = null, note: (@Composable () -> String?)? = null, onSend: (() -> Unit)? = null, sending: Boolean = false, card: Any? = null, agentReason: String? = null) {
    if (advice == null) {
        val source = LocalQuestionAdvice.current
        val showNote: @Composable () -> Unit = {
            note?.let { AdviceNote(it, "question-advice", card?.let { c -> { source?.again?.invoke(c); Unit } }) { source?.onSettings?.invoke() } }
        }
        // hd-waiting-speed-1231: the agent's own "(Recommended)" mark is a recommendation now, with no round trip.
        val other = agentPick ?: recommendedOf(choices)
        if (other == null) {
            showNote()
            return
        }
        Column(Modifier.fillMaxWidth().polite()) {
            showNote()
            val display = other.withoutRecommendation()
            if (onSend == null) {
                Text("Agent recommends: ${inertLine(display)}", color = Palette.Muted, fontSize = 13.sp)
            } else {
                Text("Agent recommends: ${inertLine(display)}", color = Palette.Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                SendRecommended(display, !sending, card to other, onSend)
            }
            if (!agentReason.isNullOrBlank()) ScrollableReason(agentReason, "question-agent-reason")
        }
        return
    }
    Column(Modifier.fillMaxWidth().polite()) {
        val display = advice.answers.joinToString(", ") { if (it in choices) it.withoutRecommendation() else it }
        val author = if (advice.fromPicker) "Codex" else "Coordinator"
        Text("$author recommends: ${inertLine(display)}", color = Palette.Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(inertLine(advice.reason), color = Palette.Ink, fontSize = 13.sp)
        val other = agentPick ?: recommendedOf(choices)
        if (other != null && !advice.marks(other)) {
            val option = inertLine(other.withoutRecommendation())
            Text("Agent recommends: $option", color = Palette.Muted, fontSize = 13.sp)
        }
        if (onSend != null) SendRecommended(display, !sending, advice, onSend)
    }
}

/** The asking agent's reason for its own recommendation, whole and scrollable, so a long one never grows the card without end. */
@Composable
internal fun ScrollableReason(text: String, tag: String, most: Int = 6) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxWidth().heightIn(max = with(LocalDensity.current) { (18 * most).sp.toDp() }).scrollMark(scroll).verticalScroll(scroll)) {
        Text(inertLine(text), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().polite().testTag(tag))
    }
}

/** 2.3.4: gives exactly the recommended answer, as a tap on that answer would. One that just came or changed takes no tap for a moment ([identity]). */
@Composable
internal fun SendRecommended(answer: String, enabled: Boolean, identity: Any, onSend: () -> Unit) = Box(Modifier.fillMaxWidth().sameCardTaps(identity)) {
    Button(onClick = onSend, enabled = enabled, shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Palette.Card),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("send-recommended")) {
        Text("Send recommended: ${inertLine(answer)}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The option of [p] that one tap may send for [advice]: named by its words, once, and one that a tap sends by itself. A form with
 * ticks or words to fill in has none, and an answer that also allows what comes later is tapped on its own.
 */
internal fun recommendedOption(p: Prompt, advice: QuestionAdvice?): Choice? {
    if (addsUp(p)) return null
    if (advice == null && (p.terminalReview || p.clipped || p.topOffScreen || p.recoveredClippedApproval || p.unreadQuestion)) return null
    val label = (advice ?: ownRecommendation(p))?.answers?.singleOrNull() ?: return null
    return p.choices.singleOrNull { it.label == label }?.takeUnless {
        it.approvalScope() == ApprovalScope.STANDING || isTypedAnswerChoice(it.label) || cardChoiceBlockedReason(p, it) != null || approveAllAsk(p, it) != null
    }
}
