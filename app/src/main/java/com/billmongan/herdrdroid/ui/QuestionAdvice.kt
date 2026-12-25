package com.billmongan.herdrdroid.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
import com.billmongan.herdrdroid.questions.ADVICE_OFF
import com.billmongan.herdrdroid.questions.ADVICE_UNSURE
import com.billmongan.herdrdroid.questions.QuestionAdvice
import com.billmongan.herdrdroid.questions.inertLine
import com.billmongan.herdrdroid.questions.onCard
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.questions.questionNote
import com.billmongan.herdrdroid.questions.recommendedOf

/** A waiting list can show several servers. Read advice only for the pane that owns this card. */
internal class QuestionAdviceSource(
    private val prompt: (Prompt) -> QuestionAdvice?, private val text: (TextQuestion) -> QuestionAdvice?,
    private val promptNote: (Prompt) -> String? = { null }, private val textNote: (TextQuestion) -> String? = { null },
    val onSettings: () -> Unit = {},
) {
    fun note(p: Prompt) = promptNote(p)
    fun note(q: TextQuestion) = textNote(q)

    @Composable fun menu(p: Prompt) = atRest(p, prompt(p))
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
                { p -> onCard(vm.questionNote(it, paneId, p)) }, { q -> onCard(vm.questionNote(it, paneId, q)) }, { vm.openAdviceSettings() })
        }
    }
    CompositionLocalProvider(LocalQuestionAdvice provides source, content = content)
}

/** Draw on the existing edge. The native highlight, ticks, text width and tap target all stay put. */
internal fun Modifier.adviceMark(advice: QuestionAdvice?, label: String, shape: Shape = RoundedCornerShape(14.dp)): Modifier =
    if (advice == null || advice.answers.none { it == label || it == label.replace(CHECKBOX_LABEL, "") }) this
    // The words are drawn over the outline, so late advice adds no height and moves no button.
    else drawWithContent { drawContent(); coordinatorBadge() }.border(3.dp, Palette.Green, shape).semantics { contentDescription = "Coordinator recommends ${inertLine(label.replace(CHECKBOX_LABEL, ""))}" }

private fun DrawScope.coordinatorBadge() {
    val words = "Coordinator recommends"
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.Card.toArgb(); textSize = 10.sp.toPx(); typeface = Typeface.DEFAULT_BOLD }
    val pad = 6.dp.toPx()
    val height = paint.textSize + 4.dp.toPx()
    val width = paint.measureText(words) + 2 * pad
    val left = size.width - width - 16.dp.toPx()
    drawRoundRect(Palette.Green, Offset(left, -height / 2), Size(width, height), CornerRadius(height / 2))
    drawContext.canvas.nativeCanvas.drawText(words, left + pad, -(paint.ascent() + paint.descent()) / 2, paint)
}

private val SETTING_NOTES = setOf(ADVICE_OFF, ADVICE_BUSY, ADVICE_UNSURE)

/** Why there is no advice (yet). Where the setting is the reason, a tap opens it. */
@Composable
internal fun AdviceNote(text: String, tag: String, onSettings: () -> Unit) = Text(text, color = if (text in SETTING_NOTES) Palette.Blue else Palette.Muted, fontSize = 13.sp,
    modifier = (if (text in SETTING_NOTES) Modifier.clickable(role = Role.Button, onClick = onSettings).heightIn(min = 48.dp).wrapContentHeight() else Modifier).polite().testTag(tag))

/** After the controls, so a late reply does not push them down. */
@Composable
internal fun QuestionAdviceLines(advice: QuestionAdvice?, choices: List<String>, agentPick: String? = null, note: String? = null, onSend: (() -> Unit)? = null, sending: Boolean = false) {
    if (advice == null) {
        val source = LocalQuestionAdvice.current
        note?.let { AdviceNote(it, "question-advice") { source?.onSettings?.invoke() } }
        return
    }
    Column(Modifier.fillMaxWidth().polite()) {
        Text("Coordinator recommends: ${inertLine(advice.answer)}", color = Palette.Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(inertLine(advice.reason), color = Palette.Ink, fontSize = 13.sp)
        val other = agentPick ?: recommendedOf(choices)
        if (other != null && advice.answers != listOf(other)) {
            val option = inertLine(other.replace("(Recommended)", "", ignoreCase = true))
            Text("Agent recommends: $option", color = Palette.Muted, fontSize = 13.sp)
        }
        if (onSend != null) SendRecommended(advice.answer, !sending, advice, onSend)
    }
}

/** 2.3.4: gives exactly the recommended answer, as a tap on that answer would. One that just came or changed takes no tap for a moment ([identity]). */
@Composable
internal fun SendRecommended(answer: String, enabled: Boolean, identity: Any, onSend: () -> Unit) = Box(Modifier.fillMaxWidth().sameCardTaps(identity)) {
    Button(onClick = onSend, enabled = enabled, shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Palette.Card),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("send-recommended")) {
        Text("Send recommended: ${inertLine(answer)}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The option of [p] that one tap may send for [advice]: named by its words, once, and one that a tap sends by itself. A form with
 * ticks or words to fill in has none, and an answer that also allows what comes later is tapped on its own.
 */
internal fun recommendedOption(p: Prompt, advice: QuestionAdvice?): Choice? {
    val label = advice?.answers?.singleOrNull() ?: return null
    if (addsUp(p)) return null
    return p.choices.singleOrNull { it.label == label }?.takeUnless {
        it.approvalScope() == ApprovalScope.STANDING || isTypedAnswerChoice(it.label) || cardChoiceBlockedReason(p, it) != null || approveAllAsk(p, it) != null
    }
}
