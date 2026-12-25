package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.questions.highRisk
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.ui.TextQuestion

/**
 * 2.3.5: the one rule for an answer to a question that an agent asked in its message. It says what may be typed over
 * [screen], which the send has just read, or null and why nothing may go. [pick] is the answer that was tapped; without it
 * [text] is what you wrote. [all]: one tap that answers several questions.
 *
 * 1. The answer stands under the same question, once: it goes with the number it has there.
 * 2. The question and its whole list are there, and the answer is not, or twice: nothing.
 * 3. The question is there without its whole list, or nothing is open any more: never a number. The words go, with the
 *    question they answer; with [all] nothing goes. Late words that could do harm don't go either. An open question is never
 *    late: it ends the screen, or the log ends with it while the agent is at its prompt (a long message pushed it off the screen).
 * 4. Another question or a dialog is open, on the screen or in the log: nothing.
 *
 * The log ([items]) can be older than the screen, so it never supplies an answer or its number.
 */
internal fun answerNow(q: TextQuestion, pick: TextQuestion.Choice?, text: String, all: Boolean, pane: Pane, screen: String, items: List<Item>?): Pair<String?, String> {
    val shown = sanitizeLivePaneText(screen)
    val agent = canonicalAgent(pane.agent.orEmpty())
    if (pane.status == Status.NEEDS_YOU || detectPrompt(shown, blocked = false, agent = pane.agent) != null) return null to ProseQuestions.DIALOG
    val drawn = TextQuestion.onScreen(shown, agent)
    val here = drawn != null && TextQuestion.asks(q, drawn, exact = pick != null)
    val known = items != null && TextQuestion.has(items, q)
    val open = items?.let { TextQuestion.openInLog(it, pane.atPrompt) }
    // A log that does not have the question that the screen ends with is behind it.
    if (!here && drawn?.waits == true || open != null && (known || !here) && !TextQuestion.asks(q, open.question, exact = false)) return null to ProseQuestions.CHANGED
    if (here && pick == null && pane.atPrompt) return text to ""
    if (here && pick != null) {
        val found = drawn!!.choices.filter { TextQuestion.sameWords(it.full, pick.full) }
        if (found.size == 1) return found[0].send to ""
        if (found.isNotEmpty() || drawn.wholeList) return null to ProseQuestions.CHANGED
    }
    if (all) return null to ProseQuestions.HIDDEN
    if (!here && (TextQuestion.answeredOnScreen(shown, agent, q) || known && TextQuestion.answeredInLog(items!!, q))) return null to ProseQuestions.CHANGED
    if (pick == null) return TextQuestion.named(q, text) to ""
    val words = TextQuestion.paragraphOf(q) + " " + pick.full
    // An open one in the log is this one: any other was refused above, unless the log does not have it yet.
    val late = !here && (open == null || open.moved || !known)
    if (late && (highRisk(words) || LATE_RISK.containsMatchIn(words))) return null to ProseQuestions.TOO_LATE
    return TextQuestion.named(q, pick.label) to ""
}

/** With [highRisk], for the words of an answer: "Publishes it", "Yes, delete the old ones". */
private val LATE_RISK = Regex("""\b(?:delet|remov|publish|releas|deploy|merg|pay|paid|buy|purchas|overwrit|wip|eras|reset|send|destroy|destruct|drop|format|purg|revok)\w*""", RegexOption.IGNORE_CASE)
