package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.AnswerLog
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.herdr.withoutInputBox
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
 * The same question means the same words above it too, for a tapped answer: "Which one?" may be about something else by now.
 *
 * The log ([items]) can be older than the screen, so it never supplies an answer or its number. [after] says which of the two
 * was read last. A question that is on the screen is open, whatever a log read before it says. Another question in a log read
 * after it came later, so nothing goes.
 */
internal fun answerNow(q: TextQuestion, pick: TextQuestion.Choice?, text: String, all: Boolean, pane: Pane, screen: String, items: List<Item>?,
    after: Boolean = false): Pair<String?, String> {
    val shown = sanitizeLivePaneText(screen)
    val agent = canonicalAgent(pane.agent.orEmpty())
    if (pane.status == Status.NEEDS_YOU || detectPrompt(shown, blocked = false, agent = pane.agent) != null) return null to ProseQuestions.DIALOG
    val drawn = TextQuestion.onScreen(shown, agent)
    val here = drawn != null && TextQuestion.asksStill(q, drawn, tapped = pick != null)
    val known = items != null && TextQuestion.has(items, q)
    val open = items?.let { TextQuestion.openInLog(it, pane.atPrompt, agent) }
    // A log that does not have the question that the screen ends with is behind it.
    if (!here && drawn?.waits == true || open != null && (known || !here || after) && !TextQuestion.asks(q, open.question, exact = false)) return null to ProseQuestions.CHANGED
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
    val late = !here && (!after || open == null || open.moved || !known)
    if (late && (highRisk(words) || LATE_RISK.containsMatchIn(words))) return null to ProseQuestions.TOO_LATE
    return TextQuestion.named(q, pick.label) to ""
}

/**
 * One answer on its way, held against each screen that is read for it. [log] gives the agent's log: with false as it was read
 * before the screen, with true read once more now. The second one is asked only when the question is not on the screen: what
 * the log said before that screen can't tell an open question that was pushed off it from one the agent has left behind.
 */
internal class AnswerCheck(private val q: TextQuestion, private val pick: TextQuestion.Choice?, private val text: String, private val all: Boolean,
    private val log: suspend (again: Boolean) -> List<Item>?) {
    private var items: List<Item>? = null
    /** What the screen said when the log was read after it, and when that was. */
    private var words: String? = null
    private var at = 0L

    /** [answerNow] over [screen], which was just read. */
    suspend fun over(pane: Pane, screen: String): Pair<String?, String> {
        if (onScreen(pane, screen)) {
            // Your own words under a question that is still there need no log.
            items = if (pick == null && pane.atPrompt) null else log(false)
            words = null
            return answerNow(q, pick, text, all, pane, screen, items)
        }
        // Without the log: the screen alone may refuse it.
        answerNow(q, pick, text, all, pane, screen, null).let { if (it.first == null && it.second != ProseQuestions.TOO_LATE) return it }
        val now = wordsOf(pane, screen)
        val clock = android.os.SystemClock.elapsedRealtime()
        // The first look, the send and the write read the same screen within a moment: one read of the log does for all.
        if (words != now || clock - at > SAME_LOOK_MS) { items = log(true); words = now; at = clock }
        return answerNow(q, pick, text, all, pane, screen, items, after = true)
    }

    /** The same over a screen that came since, with nothing read. [newer]: the log, where the app follows it. */
    fun still(pane: Pane, screen: String, newer: List<Item>? = items): Pair<String?, String> =
        answerNow(q, pick, text, all, pane, screen, newer, after = newer !== items || words != null && words == wordsOf(pane, screen))

    private fun onScreen(pane: Pane, screen: String): Boolean =
        TextQuestion.onScreen(sanitizeLivePaneText(screen), canonicalAgent(pane.agent.orEmpty()))?.let { TextQuestion.asksStill(q, it, tapped = pick != null) } == true

    /** The end of what stands on [screen], without how it is drawn. */
    private fun wordsOf(pane: Pane, screen: String) =
        TextQuestion.key(stripAnsi(withoutInputBox(sanitizeLivePaneText(screen), canonicalAgent(pane.agent.orEmpty())))).takeLast(400)

    private companion object { const val SAME_LOOK_MS = 10_000L }
}

/** With [highRisk], for the words of an answer: "Publishes it", "Yes, delete the old ones". */
private val LATE_RISK = Regex("""\b(?:delet|remov|publish|releas|deploy|merg|pay|paid|buy|purchas|overwrit|wip|eras|reset|send|destroy|destruct|drop|format|purg|revok)\w*""", RegexOption.IGNORE_CASE)

/** One typed answer, including a wait in the send queue. Only a refusal before writing can use [fresh]. */
internal class TypedProseCheck(private val w: ProseWait, private val text: String, private val present: () -> Boolean,
    private val fresh: suspend () -> String, private val log: suspend () -> List<Item>?) {
    private val agent = canonicalAgent(w.pane.agent.orEmpty())
    private var retried = false

    private var verifiedScreen: String? = null

    fun still(screen: String): Boolean {
        if (!present()) return false
        // The log already confirmed this exact progress screen during the current check.
        if (screen == verifiedScreen) return true
        val shown = sanitizeLivePaneText(screen)
        return detectPrompt(shown, blocked = false, agent = w.pane.agent) == null &&
            TextQuestion.onScreen(shown, agent)?.let(w.question::sameAsk) == true
    }

    private suspend fun check(pane: Pane, screen: String): Pair<String?, String> {
        val shown = sanitizeLivePaneText(screen)
        if (!present() || !pane.sameCardOccupant(w.pane)) return null to ProseQuestions.CHANGED
        if (pane.status == Status.NEEDS_YOU || detectPrompt(shown, blocked = false, agent = pane.agent) != null)
            return null to ProseQuestions.DIALOG
        val drawn = TextQuestion.onScreen(shown, agent)
        val here = drawn != null && w.question.sameAsk(drawn)
        if (!here && (drawn?.waits == true || TextQuestion.answeredOnScreen(shown, agent, w.question)))
            return null to ProseQuestions.CHANGED
        if (w.mustShow && !here) return null to ProseQuestions.HIDDEN
        val pinned = w.mark.substringAfter('/').isNotEmpty()
        if (!here || pinned) {
            val items = log() ?: return null to ProseQuestions.CHANGED
            val open = TextQuestion.openInLog(items, pane.atPrompt, agent)
            if (!present() || open == null || !w.question.sameAsk(open.question) ||
                pinned && w.mark != ProseQuestions.markOf(w.question, open.item) ||
                TextQuestion.inLog(items, agent)?.let { it.waits && !w.question.sameAsk(it) } == true)
                return null to ProseQuestions.CHANGED
        }
        verifiedScreen = screen
        return (if (retried || here && pane.atPrompt) text else TextQuestion.named(w.question, text)) to ""
    }

    suspend fun over(pane: Pane, screen: String): Pair<String?, String> {
        verifiedScreen = null
        val result = check(pane, screen)
        if (result.second != ProseQuestions.CHANGED || retried || !present() || !pane.sameCardOccupant(w.pane) ||
            pane.sessionId.isNullOrBlank() || agent.isNullOrBlank() || !AnswerLog.plainAnswer(w.question.message, text)) return result
        retried = true
        return check(pane, fresh())
    }
}
