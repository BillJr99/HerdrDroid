package com.billmongan.herdrdroid.transcript

import com.billmongan.herdrdroid.herdr.Prompt
import org.json.JSONArray
import org.json.JSONObject

/*
 * Question history in the chat (1.3.0, the user: "when I get asked a question by an agent the question
 * text and the proposed answers and my actual answer should remain as text in the input output
 * window as part of the chat history doesn't have to be in an orange card or anything like that
 * but it should still be there so I can scroll through and persist it").
 *
 * Every question card the app shows (any agent: Claude, including its multi-question dialog,
 * Codex, Grok, including its radio cards and the privacy banner, Copilot, Antigravity, Kiro, Vibe)
 * is recorded as a [QuestionItem]: the question laid out the way 1.2.9 lays it out (no box or
 * marker characters), the options offered, and the answer. The answer is the option picked or the
 * text typed in the app; a question that goes away without an answer from the app is kept and
 * marked "answered elsewhere" (the agent went back to work) or "dismissed" (it did not). Nothing is
 * made up: an answer is only shown when the app sent it, the agent's own log recorded it, or the
 * agent's review screen showed it.
 *
 * The records live per pane in the phone's sealed chat store (see [ChatStore.saveQuestions]), not
 * in the reader's items, so a fresh read of the agent's log never drops them. [withQuestions] puts
 * them into the chat in order: each one after the log item that was newest when the question
 * appeared. Claude's own AskUserQuestion calls in its log are shown as the same kind of item, and a
 * recorded question that matches one is merged into it, so a question appears once.
 */

/** Where a question stands. */
enum class QState { OPEN, ANSWERED, ELSEWHERE, DISMISSED }

/** One question: for Claude's multi-question dialog, one per step ([title] is the step's name). */
data class QPart(
    val title: String? = null,
    val question: String = "",
    val details: List<String> = emptyList(),
    val command: String? = null,
    val options: List<String> = emptyList(),
    val answer: String? = null,
    /** 2.2.13: each option's description as the tool call gave it, in step with [options]; empty when not known (a card seen on screen). */
    val descriptions: List<String?> = emptyList(),
)

/** A saved screen in a screen-view pane's history (1.4.3). */
data class ScreenSnapshot(val key: String, val text: String, val at: Long)

data class QuestionItem(
    override val key: String,
    val parts: List<QPart>,
    val state: QState = QState.OPEN,
    /** The agent that asked ("Claude"), for the label. */
    val agent: String? = null,
    /** The key of the log item that was newest when the question appeared; null when there was none. */
    val after: String? = null,
    /** When it was first seen, and when it was settled (milliseconds). */
    val at: Long = 0L,
    val doneAt: Long = 0L,
    /** What closed a multi-question dialog ("Submit answers", "Cancel"), when the app sent it. */
    val action: String? = null,
    /** The dialog it came from, for telling a new question from the same one seen again. */
    val sig: String = "",
    /** The answer as the agent's log recorded it, when it couldn't be split into one per question. */
    val recorded: String? = null,
    /**
     * The screen just before the question, for panes shown as a screen (Antigravity, and any agent
     * whose log the app can't read) (1.4.3, the user): kept with the question, so the screen view becomes
     * a history of snapshots with each question between them. Only the part not already in the
     * snapshot before it, at most [SNAPSHOT_LINES] lines.
     */
    val screen: String? = null,
    /**
     * 2.1.4: a /btw side question and its answer, read off Claude's /btw panel before it closed
     * (the exchange is not in Claude's log). [parts] holds one part: the question ("/btw …") and the
     * answer as Markdown. [action] notes an answer the panel didn't show in full.
     */
    val btw: Boolean = false,
) : Item

object QuestionLog {
    /** Questions kept per pane, newest last. */
    const val MAX_QUESTIONS = 100
    /** The most lines a screen snapshot keeps (1.4.3). */
    const val SNAPSHOT_LINES = 60

    /**
     * The screen above question [p] (its card cut off), less what the earlier snapshots already hold:
     * the longest run of their last lines found at the top of this one is dropped, so scrolling output
     * is not repeated. Null when nothing new is left. At most [SNAPSHOT_LINES] lines, the newest.
     */
    fun snapshot(screen: String, p: Prompt, earlier: List<String>): String? {
        var lines = screen.lines().map { it.trimEnd() }
        lines = cutCard(lines, p)
        lines = lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        // Drop what the snapshot before already shows: the lines up to where its last lines appear
        // here as one block (1.4.3, from review: matching single lines dropped new ones that repeated
        // old text, and kept old ones the window had lost).
        val prev = earlier.lastOrNull()?.lines()?.map { it.trimEnd() }?.filter { it.isNotBlank() }.orEmpty()
        lines = lines.drop(afterBlock(lines, prev))
        val kept = lines.takeLast(SNAPSHOT_LINES).joinToString("\n")
        // Characters too, so one long line can't push older questions out of the history.
        return (if (kept.length > SNAPSHOT_CHARS) kept.takeLast(SNAPSHOT_CHARS) else kept).ifBlank { null }
    }

    /** The most characters a screen snapshot keeps (1.4.3, from review). */
    const val SNAPSHOT_CHARS = 4_000

    /**
     * The screen without the question's card (1.4.3, from review): from the question's first line, or
     * failing that from the first option, down. A wrapped question is found by its first words;
     * a match is looked for only near the bottom, where the card is.
     */
    private fun cutCard(lines: List<String>, p: Prompt): List<String> {
        val from = maxOf(0, lines.size - 40)
        val head = p.question.trim().lineSequence().firstOrNull()?.trim()?.take(30).orEmpty()
        val q = if (head.length >= 4) (lines.size - 1 downTo from).firstOrNull { lines[it].contains(head) } else null
        if (q != null) return lines.take(q)
        val opt = p.choices.firstOrNull()?.label?.trim()?.take(30).orEmpty()
        val o = if (opt.length >= 2) (lines.size - 1 downTo from).firstOrNull { lines[it].contains(opt) } else null
        val qn = p.question.filterNot(Char::isWhitespace)
        if (o != null) {
            // The question's own lines sit just above its options: only lines that are part of its
            // text are cut with it (from review: walking to a blank line could empty the snapshot).
            var k = o
            while (k > 0 && lines[k - 1].isNotBlank() && lines[k - 1].filterNot(Char::isWhitespace).let { it.length >= 3 && qn.contains(it) }) k--
            return lines.take(k)
        }
        // Neither found: drop the trailing lines that are the card's options.
        val labels = p.choices.map { it.label.trim().take(30) }.filter { it.length >= 2 }
        var end = lines.size
        while (end > 0 && (lines[end - 1].isBlank() || labels.any { lines[end - 1].contains(it) })) end--
        return lines.take(end)
    }

    /**
     * Where the new part of [lines] starts: just after the last place the final lines of [prev]
     * (up to five, as one block) appear; 0 when they don't appear, so nothing is dropped.
     */
    fun afterBlock(lines: List<String>, prev: List<String>): Int {
        if (prev.isEmpty() || lines.isEmpty()) return 0
        // The first place the block appears (a prompt printed again later is new output), and at
        // least two lines, unless the snapshot had only one (from review).
        val body = lines.withIndex().filter { it.value.isNotBlank() }
        for (n in minOf(5, prev.size) downTo minOf(2, prev.size)) {
            val tail = prev.takeLast(n)
            for (s in 0..body.size - n) {
                if ((0 until n).all { body[s + it].value == tail[it] }) return body[s + n - 1].index + 1
            }
        }
        return 0
    }

    /**
     * The live screen under the saved history (1.4.3, from review): only what comes after the last
     * snapshot's final lines, so lines already shown above a question are not shown again below it.
     */
    fun liveTail(screen: String, questions: List<QuestionItem>): String {
        val last = questions.sortedBy { it.at }.lastOrNull { it.screen != null }?.screen ?: return screen
        val lines = screen.lines()
        val prev = last.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val cut = afterBlock(lines.map { it.trimEnd() }, prev)
        return if (cut <= 0) screen else lines.drop(cut).joinToString("\n")
    }

    /**
     * What the screen view shows above the live screen, oldest first (1.4.3): each question's
     * snapshot (the screen just before it), then the question. Anything newer is below it, and the
     * live screen comes last.
     */
    fun screenHistory(questions: List<QuestionItem>): List<Any> = questions.sortedBy { it.at }.flatMap { q ->
        listOfNotNull(q.screen?.let { ScreenSnapshot(q.key + ":screen", it, q.at) }, q)
    }
    /** Where Muse's lines under a command begin, in a joined paragraph (1.4.8). */
    // Only at the end, after the script (from Grok's review): a "Stage 1/2" inside a question stays.
    private val TRAILER = Regex("""\s*\bStage\s+\d+\s*/\s*\d+\s*(?:Current argv:.*)?$|\s*\bCurrent argv:.*$""")

    /** Muse Code's "Stage 1/2" under a command it asks about stage by stage (1.4.8). */
    private val STAGE = Regex("""\bStage\s+(\d+)\s*/\s*(\d+)\b""")

    /**
     * Whether two signatures are one card (1.4.8): the same, or one read with its command and one
     * without it (a read too short for a tall card) at the same Muse stage with the same options.
     */
    fun sameCard(a: String, b: String): Boolean {
        if (a == b) return true
        // A command card read once with its heading and once without (the heading scrolled off).
        if (a.startsWith("c:") && b.startsWith("c:")) {
            val ha = a.substringAfterLast("|h=", ""); val hb = b.substringAfterLast("|h=", "")
            if (a.substringBeforeLast("|h=") == b.substringBeforeLast("|h=") && (ha.isEmpty() || hb.isEmpty())) return true
        }
        // One read with the command and one that missed its "$" line (a tall card, a short read): the
        // same stage and options, and the short read's first line is part of that command (from Grok's review).
        val ta = a.substringAfter("|st=", "").substringBeforeLast("|h="); val tb = b.substringAfter("|st=", "").substringBeforeLast("|h=")
        if (ta.isEmpty() || ta != tb) return false
        val (c, q) = when {
            a.startsWith("c:") && b.startsWith("q:") -> a to b
            a.startsWith("q:") && b.startsWith("c:") -> b to a
            else -> return false
        }
        val shown = q.removePrefix("q:").substringBefore("|st=").take(30)
        return shown.length >= 8 && c.removePrefix("c:").substringBefore("|st=").contains(shown)
    }

    /** A question seen again this soon after it was settled is the same one (the screen redrew), not a new one. */
    const val SAME_WINDOW_MS = 30_000L

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** A checkbox card's own options, unticked and without the typed answer: neither makes it another question (2.3.6). */
    private fun signedOptions(p: Prompt): List<String> {
        val labels = p.choices.map { it.label }
        if (p.claudeCheckboxAction == null) return labels
        val own = labels.filterNot(::isAgentRow).map(::unticked)
        return if (labels.any { norm(unticked(it)).startsWith("typesomething") }) own else own.dropLast(1)
    }

    /** What tells one dialog from another: its steps for Claude's multi-question dialog, else its question and options. */
    fun signature(p: Prompt): String {
        val parts = p.shownParts()
        val steps = parts.tabs.filter { !it.submit }
        if (steps.size >= 2) return "steps:" + steps.joinToString("|") { norm(it.title) }
        val options = signedOptions(p).joinToString("|", transform = ::norm)
        // Muse's "Stage 1/2": the next stage of a command asks with the same heading and options (1.4.8).
        val stage = STAGE.find((parts.details + p.question).joinToString(" "))?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }.orEmpty()
        val tail = "|st=$stage|op=$options"
        // A card about a command is told by its whole command (1.4.8, the user: Muse's card seemed to be two
        // questions): a tall card's heading can scroll off the read window and come back.
        val cmd = parts.blocks.filter { it.kind == com.billmongan.herdrdroid.herdr.QKind.COMMAND }.joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
        // The heading goes last, as a question only ("?"), so a read that missed it still matches (see [sameCard]).
        if (cmd != null) return "c:" + norm(cmd).take(4000) + tail + "|h=" + norm(parts.heading?.takeIf { it.trimEnd().endsWith("?") }.orEmpty()).take(80)
        // Muse's "Stage 1/2" and "Current argv" lines join the script's last line on a short read; they are
        // left out, so what is signed is only the part of the command shown (from Grok's review).
        val shown = (parts.heading ?: p.question).let { h -> TRAILER.find(h)?.let { h.substring(0, it.range.first) } ?: h }
        return "q:" + norm(shown) + tail
    }

    /** The parts a prompt shows now: the current step filled in, the other steps by name only. */
    private fun partsOf(p: Prompt, old: List<QPart>): List<QPart> {
        val qp = p.shownParts()
        val steps = qp.tabs.filter { !it.submit }
        val here = QPart(
            title = null,
            question = qp.heading ?: p.question.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
            details = qp.details,
            command = qp.command,
            options = p.choices.map { it.label },
        )
        if (steps.size < 2) return listOf(here.copy(answer = old.firstOrNull()?.answer))
        val reviewing = qp.tabs.any { it.submit && it.current }
        // The review step lists "Step: answer" lines: answers given in the terminal, read off the screen.
        // They name each step by its title or by its question ("Close listing 537?: Close it").
        val shown = if (reviewing) qp.details.mapNotNull { d -> d.split(": ", limit = 2).takeIf { it.size == 2 }?.let { norm(it[0]) to it[1].trim() } }.toMap() else emptyMap()
        return steps.map { t ->
            val prev = old.firstOrNull { it.title == t.title }
            val base = if (t.current && !reviewing) here.copy(title = t.title) else (prev ?: QPart(title = t.title))
            val fromScreen = shown[norm(t.title)] ?: prev?.question?.let { shown[norm(it)] }
            base.copy(title = t.title, answer = prev?.answer ?: fromScreen?.takeIf { it.isNotBlank() })
        }
    }

    /** Keep older answers in chat when a new turn asks the same question. */
    fun coveredByCard(item: Item, prompt: Prompt?, latest: QuestionItem?): Boolean =
        item is QuestionItem && (item.state == QState.OPEN ||
            item.state == QState.ANSWERED && latest != null && prompt != null &&
                (item.key == latest.key || item.at > 0 && item.at == latest.at && item.doneAt == latest.doneAt) &&
                sameCard(latest.sig, signature(prompt)))

    /** The log after a question card was seen on screen. */
    fun seen(log: List<QuestionItem>, p: Prompt, agent: String?, anchor: String?, now: Long, screen: String? = null): List<QuestionItem> {
        val sig = signature(p)
        val last = log.lastOrNull()
        if (last != null && sameCard(last.sig, sig) && (last.state == QState.OPEN || now - last.doneAt < SAME_WINDOW_MS)) {
            if (last.state == QState.ANSWERED) {
                // A redraw cannot undo a receipt. A later turn needs its own blank answer.
                if (anchor == last.after) return log
            } else {
                val upd = last.copy(parts = partsOf(p, last.parts), state = QState.OPEN, doneAt = 0L, sig = if (sig.startsWith("c:")) sig else last.sig)
                return if (upd == last) log else log.dropLast(1) + upd
            }
        }
        // A different question while one is still open: the open one went without an answer from here.
        val settled = if (last != null && last.state == QState.OPEN) log.dropLast(1) + settle(last, working = true, now) else log
        val item = QuestionItem(key = "q:$now:${sig.hashCode().toUInt().toString(16)}", parts = partsOf(p, emptyList()),
            agent = agent, after = anchor, at = now, sig = sig,
            screen = screen?.let { snapshot(it, p, settled.mapNotNull { q -> q.screen }) })
        return (settled + item).takeLast(MAX_QUESTIONS)
    }

    private fun settle(q: QuestionItem, working: Boolean, now: Long): QuestionItem {
        val answered = q.parts.any { it.answer != null } || q.action != null
        return q.copy(state = when {
            answered -> QState.ANSWERED
            working -> QState.ELSEWHERE
            else -> QState.DISMISSED
        }, doneAt = now)
    }

    /**
     * The log once the open question is gone from the screen: answered when the app sent an answer;
     * otherwise "answered elsewhere" if the agent went back to work ([working]), else "dismissed".
     */
    fun gone(log: List<QuestionItem>, working: Boolean, now: Long): List<QuestionItem> {
        val last = log.lastOrNull() ?: return log
        if (last.state != QState.OPEN) return log
        return log.dropLast(1) + settle(last, working, now)
    }

    /**
     * The log after the app answered [p] with [answer] (an option's label, typed text, or a key).
     * On Claude's review step the answer closes the dialog ([QuestionItem.action]).
     */
    fun answered(log: List<QuestionItem>, p: Prompt?, answer: String): List<QuestionItem> {
        val i = log.indexOfLast { it.state == QState.OPEN && (p == null || sameCard(it.sig, signature(p))) }
        if (i < 0) {
            val last = log.lastOrNull() ?: return log
            if (p == null || last.state != QState.ANSWERED || !sameCard(last.sig, signature(p))) return log
            // A confirmed answer can arrive after the screen has already settled.
            return gone(answered(log.dropLast(1) + last.copy(state = QState.OPEN), p, answer), true, last.doneAt)
        }
        val q = log[i]
        val qp = p?.shownParts()
        val current = qp?.tabs?.firstOrNull { it.current }
        val upd = when {
            current?.submit == true -> q.copy(action = answer)
            current != null && q.parts.size >= 2 -> q.copy(parts = q.parts.map { if (it.title == current.title) it.copy(answer = toggled(p, it.answer, answer)) else it })
            else -> q.copy(parts = q.parts.mapIndexed { n, it -> if (n == q.parts.lastIndex) it.copy(answer = toggled(p, it.answer, answer)) else it })
        }
        return log.toMutableList().also { it[i] = upd }
    }

    /**
     * 2.2.19: a checkbox row the app toggled adds its label to the part's answer, or takes it out when it was there
     * ("A, B" then B gives "A"), in Claude's own form; before, each toggle replaced the answer, so only the last
     * box ticked was recorded. Any other answer replaces the old one.
     */
    private fun toggled(p: Prompt?, old: String?, answer: String): String? {
        if (p?.multi != true || !com.billmongan.herdrdroid.herdr.isCheckbox(answer)) return answer
        val label = answer.trim().replace(CHECKBOX_MARK, "")
        val picked = old?.split(", ")?.filter { it.isNotBlank() }.orEmpty()
        val next = if (label in picked) picked - label else picked + label
        return next.joinToString(", ").ifEmpty { null }
    }
    private val CHECKBOX_MARK = Regex("""^\[[ xX✓✔]\]\s+|^[☐☒✔✓☑◉○●◯]\s+""")

    // ---- Claude's AskUserQuestion calls in its log ----------------------------------------------

    private val ANSWER_PAIR = Regex(""""([^"]+)"\s*=\s*"([^"]*)"""")

    /**
     * Claude's AskUserQuestion tool call as a question item, with the answers its result recorded; null if it isn't one.
     * 2.2.13 (the user: OpenCode's question "doesn't render in chat view"): OpenCode's own "question" tool has the same
     * input ({"questions":[{question, header, options:[{label, description}]}]}) and records its answers the same
     * way ("User has answered your questions: "Q"="A""), so it is the same kind of item, named for OpenCode.
     */
    fun fromTool(t: ToolItem): QuestionItem? {
        val agent = when (t.name) { "AskUserQuestion" -> "Claude"; "question" -> "OpenCode"; else -> return null }
        val qs = runCatching { JSONObject(t.input ?: return null).optJSONArray("questions") }.getOrNull() ?: return null
        val asked = (0 until qs.length()).mapNotNull { qs.optJSONObject(it) }
        val answers = recordedAnswers(t.out.orEmpty(), asked.map { it.optString("question") })
        val parts = asked.map { q ->
            val opts = q.optJSONArray("options")
            val text = q.optString("question")
            // Each option's label with its description (2.2.13, codex rereview 1e499d33: kept, to match screen rows exactly).
            val rows = (0 until (opts?.length() ?: 0)).mapNotNull { i ->
                when (val option = opts?.opt(i)) {
                    is String -> option.takeIf { it.isNotBlank() }?.let { it to null }
                    is JSONObject -> option.optString("label").takeIf { it.isNotBlank() }?.let {
                        it to option.optString("description").ifBlank { null }
                    }
                    else -> null
                }
            }
            QPart(
                title = q.optString("header").ifBlank { null },
                question = text,
                options = rows.map { it.first },
                answer = answers[norm(text)]?.ifBlank { null },
                descriptions = rows.map { it.second },
            )
        }
        if (parts.isEmpty()) return null
        val raw = if (parts.none { it.answer != null }) t.out?.trim()?.take(400)?.ifBlank { null } else null
        val state = when (t.state) {
            ToolState.RUNNING -> QState.OPEN
            ToolState.ERROR -> QState.DISMISSED
            ToolState.OK -> if (parts.any { it.answer != null } || raw != null) QState.ANSWERED else QState.ELSEWHERE
        }
        return QuestionItem(key = "ask:" + t.key, parts = parts, state = state, agent = agent, recorded = if (t.state == ToolState.OK) raw else null)
    }

    /**
     * 2.2.19 (the user, 2026-12-17: the 4-question menu's answers did not show in chat history): the answers in Claude's
     * tool result, keyed by [norm] of each question. The result quotes every question and answer as it was given
     * ("Q1"="A1", "Q2"="A2"), without escaping, so a question with its own quotes ("Keep the hold") broke the plain
     * pair pattern: its answer was lost. The questions are known from the call, so each answer is read from right
     * after its own quoted question up to the next quoted question (or the last quote); [ANSWER_PAIR] is kept for
     * questions the result does not quote word for word. A question with no answer (an untouched multi-select)
     * is simply absent from the result.
     */
    internal fun recordedAnswers(out: String, questions: List<String>): Map<String, String> {
        val found = questions.filter { it.isNotBlank() }.distinct().mapNotNull { q ->
            val head = "\"$q\"="
            out.indexOf(head).takeIf { it >= 0 }?.let { Triple(q, it, it + head.length) }
        }.sortedBy { it.second }
        val exact = found.mapIndexed { i, (q, _, from) ->
            val until = found.getOrNull(i + 1)?.second?.let { next -> out.lastIndexOf('"', next - 1) }
                ?: out.lastIndexOf('"')
            val body = if (until > from) out.substring(from, until) else ""
            // [until] is the answer's closing quote (the one before ", " and the next question), so only its
            // opening quote is left to drop.
            norm(q) to body.removePrefix("\"")
        }.toMap()
        val loose = ANSWER_PAIR.findAll(out).associate { norm(it.groupValues[1]) to it.groupValues[2] }
        return loose + exact
    }

    /**
     * 2.2.19: the options an answer picked. A single answer is one option's label; a multi-select answer joins the
     * picked labels with ", " in the order they were ticked ("A, B, C"), so it never equals one label and no option
     * was highlighted. Labels may themselves hold ", ", so the answer is matched label by label from the start;
     * the empty set when it is not made of the part's labels (a typed answer).
     */
    fun picks(p: QPart): Set<String> {
        val a = p.answer?.trim()?.takeIf { it.isNotEmpty() } ?: return emptySet()
        val labels = p.options.filter { it.isNotBlank() }
        if (a in labels) return setOf(a)
        fun from(i: Int): List<String>? {
            if (i == a.length) return emptyList()
            for (l in labels.sortedByDescending { it.length }) {
                if (!a.startsWith(l, i)) continue
                val end = i + l.length
                val rest = when {
                    end == a.length -> emptyList()
                    a.startsWith(", ", end) -> from(end + 2)
                    else -> null
                } ?: continue
                return listOf(l) + rest
            }
            return null
        }
        return from(0)?.toSet().orEmpty()
    }

    /**
     * 2.2.19: "Not answered" under a step of an answered multi-question dialog that got no answer (Claude leaves an
     * untouched multi-select out of its result, as its review step says "Not answered"), so every step shows
     * where it stands; null otherwise.
     */
    fun noAnswerNote(q: QuestionItem, p: QPart): String? =
        com.billmongan.herdrdroid.herdr.CLAUDE_NOT_ANSWERED.takeIf { q.state == QState.ANSWERED && q.parts.size >= 2 && p.answer.isNullOrBlank() && q.recorded == null }

    /**
     * The same question (1.3.2, from a code review: any shared step title, a contained string or
     * equal Yes/No options merged different questions): the same full set of question texts, or the same full
     * set of step titles; the same options only where one side has no question text. Either an [exactQuestion]
     * or a [partialQuestion]; [withQuestions] merges a partial one only when it is the only candidate.
     */
    internal fun sameQuestion(a: QuestionItem, b: QuestionItem): Boolean = exactQuestion(a, b) || partialQuestion(a, b)

    /**
     * The rule before 2.2.13: the same full set of texts, the same step titles with no text on one side, or the same
     * options there. Codex rereview 2f3312e9: with the same texts, every part whose options both sides list must list
     * the same ones, so a card for one call is never given to another call that asks the same words with other options.
     */
    internal fun exactQuestion(a: QuestionItem, b: QuestionItem): Boolean = exactQuestion(a, b, allowAliases = true)

    private fun exactQuestion(a: QuestionItem, b: QuestionItem, allowAliases: Boolean): Boolean {
        val qa = a.parts.map { norm(it.question) }.filter { it.isNotEmpty() }
        val qb = b.parts.map { norm(it.question) }.filter { it.isNotEmpty() }
        if (qa.isNotEmpty() && qb.isNotEmpty()) return qa.toSet() == qb.toSet() && optionsAgree(a, b, allowAliases)
        val ta = a.parts.mapNotNull { it.title?.let(::norm) }.toSet()
        val tb = b.parts.mapNotNull { it.title?.let(::norm) }.toSet()
        if (ta.size >= 2 && ta == tb) return optionsAgree(a, b, allowAliases)
        return opts(a).any { x -> opts(b).any { y -> x == y } }
    }

    /** Each part of [a] and its counterpart in [b] (same title, else same text) list the same options wherever both list two or more. */
    private fun optionsAgree(a: QuestionItem, b: QuestionItem, allowAliases: Boolean): Boolean = a.parts.all { p ->
        val other = b.parts.firstOrNull { p.title != null && it.title != null && norm(it.title) == norm(p.title) }
            ?: b.parts.firstOrNull { norm(it.question).isNotEmpty() && norm(it.question) == norm(p.question) }
            ?: return@all true
        !confirmable(p, other) || sameOptions(p, other, allowAliases)
    }

    /** Both parts list two or more options of their own. */
    private fun confirmable(x: QPart, y: QPart) = partOpts(x).size >= 2 && partOpts(y).size >= 2

    /**
     * The same options, exactly (codex rereview 1e499d33: no prefix matching, "Run"/"Skip" is not "Runner"/"Skipper").
     * Labels compare with case and spacing ignored. A card read from the screen joins an option's description to its
     * label ("SQLite file"); when one side came from the tool call, its labels and descriptions are known, so each screen
     * row must be one of its labels exactly or that label followed by its own description.
     */
    private fun sameOptions(x: QPart, y: QPart, allowAliases: Boolean = true): Boolean {
        val known = when {
            x.descriptions.isNotEmpty() -> x
            y.descriptions.isNotEmpty() -> y
            else -> null
        }
        if (known == null) return partOpts(x) == partOpts(y)
        val shown = if (known === x) y else x
        val indices = known.options.indices.filter { !isAgentRow(known.options[it]) }
        val labels = indices.associateBy { space(known.options[it]) }
        if (labels.size != indices.size) return false
        val aliases = if (!allowAliases) emptyMap() else indices.mapNotNull { i ->
            val description = known.descriptions.getOrNull(i)?.let(::space)?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val alias = "${space(known.options[i])} $description"
            if (alias in labels) null else alias to i
        }.groupBy({ it.first }, { it.second })
        // 2.3.6: a checkbox row's tick is not part of its label, and a typed answer stands where "Type something" was.
        val own = shown.options.filter { !isAgentRow(it) }
        val typed = allowAliases && own.size == indices.size + 1 && own.all { CHECKBOX_MARK.containsMatchIn(it.trim()) } &&
            shown.options.none { norm(unticked(it)).startsWith("typesomething") }
        val rows = (if (typed) own.dropLast(1) else own).map(::unticked)
        if (rows.size != indices.size) return false
        val used = HashSet<Int>()
        for (row in rows) {
            val text = space(row)
            val hit = labels[text] ?: aliases[text]?.singleOrNull() ?: return false
            if (!used.add(hit)) return false
        }
        return true
    }

    /** Text with case and runs of spaces ignored, for comparing option labels. */
    private fun space(s: String) = s.trim().replace(Regex("\\s+"), " ").lowercase()

    /**
     * A row the agent adds below the options ("Type something.", "Chat about this"). 2.3.6 (the user: a Claude chat "shows
     * questions and answers twice"): Claude Code now writes "Type something else"; it counted as an option of the screen's
     * question that the log's call did not have, so the two never paired and both showed.
     */
    private fun isAgentRow(label: String) = norm(unticked(label)).let { it.isEmpty() || it in AGENT_ROWS }
    private fun unticked(label: String) = label.trim().replace(CHECKBOX_MARK, "")
    private val AGENT_ROWS = setOf("typesomething", "typesomethingelse", "chataboutthis")

    /**
     * 2.2.13 (the user: "still doesn't parse some questions in chat view"): a card seen on screen ([partsOf]) keeps
     * only part of the text, so the chat showed the same question twice. Its question is the heading
     * [questionParts] picked (the first paragraph with a question, which may be the last one) or the first
     * line, and in a multi-question dialog only the current step has text and options (the others only a title).
     *
     * Codex review 7e0d3ba9 (a short shared heading joined different questions): a part matches only when its
     * options agree wherever both sides list them, and its text is the other's whole first line or a run inside
     * it. Without options on both sides to confirm it, the shorter text needs [MIN_CONTAINED] letters and digits.
     * The same step titles (two or more) match when every step with text on both sides matches so.
     */
    internal fun partialQuestion(a: QuestionItem, b: QuestionItem): Boolean {
        fun lead(s: String) = norm(s.lines().firstOrNull { it.isNotBlank() }.orEmpty())
        fun partMatches(x: QPart, y: QPart): Boolean {
            val confirmed = confirmable(x, y)
            if (confirmed && !sameOptions(x, y)) return false
            val nx = norm(x.question); val ny = norm(y.question)
            if (nx.isEmpty() || ny.isEmpty()) return confirmed || nx == ny
            if (nx == ny) return true
            val (short, long) = if (nx.length <= ny.length) nx to ny else ny to nx
            val textAgrees = nx == lead(y.question) || ny == lead(x.question) || short in long
            return textAgrees && (confirmed || short.length >= MIN_CONTAINED)
        }
        val ta = a.parts.mapNotNull { it.title?.let(::norm) }.toSet()
        val tb = b.parts.mapNotNull { it.title?.let(::norm) }.toSet()
        if (ta.size >= 2 && ta == tb) {
            return a.parts.all { p ->
                val title = p.title ?: return@all true
                val other = b.parts.firstOrNull { it.title != null && norm(it.title) == norm(title) } ?: return@all false
                (norm(p.question).isEmpty() && partOpts(p).isEmpty()) || (norm(other.question).isEmpty() && partOpts(other).isEmpty()) ||
                    partMatches(p, other)
            }
        }
        val pa = a.parts.filter { norm(it.question).isNotEmpty() }
        val pb = b.parts.filter { norm(it.question).isNotEmpty() }
        if (pa.isEmpty() || pb.isEmpty() || pa.size != pb.size) return false
        return pa.all { x -> pb.any { partMatches(x, it) } } && pb.all { y -> pa.any { partMatches(it, y) } }
    }

    /** A part's own options, without the rows an agent adds ("Type something.", "Chat about this"). */
    private fun partOpts(p: QPart) = p.options.filterNot(::isAgentRow).map { norm(unticked(it)) }.toSet()
    private fun opts(q: QuestionItem) = q.parts.map { p -> partOpts(p) }.filter { it.size >= 2 }

    /** Letters and digits a card's text needs to match as part of the log's text when no options confirm it. */
    private const val MIN_CONTAINED = 40

    /** A log question merged with the recorded one: the log's text, and each answer from whichever has it. */
    private fun merge(log: QuestionItem, mine: QuestionItem): QuestionItem {
        val parts = log.parts.map { p ->
            val po = partOpts(p)
            val m = mine.parts.firstOrNull { (p.title != null && it.title == p.title) || norm(it.question) == norm(p.question) }
                ?: mine.parts.firstOrNull { po.size >= 2 && partOpts(it) == po }
                ?: mine.parts.singleOrNull()?.takeIf { log.parts.size == 1 }
            p.copy(answer = p.answer ?: m?.answer, details = p.details.ifEmpty { m?.details.orEmpty() }, command = p.command ?: m?.command)
        }
        val state = when {
            parts.any { it.answer != null } || mine.action != null || log.recorded != null -> QState.ANSWERED
            log.state == QState.OPEN -> mine.state
            else -> log.state
        }
        return log.copy(parts = parts, state = state, action = mine.action, at = mine.at, doneAt = mine.doneAt)
    }

    /**
     * The chat with its questions in place: Claude's AskUserQuestion calls become question items
     * (merged with a matching recorded question), and each other recorded question follows the log
     * item it was asked after. One whose item isn't in the chat (fallen out of the window, or a pane
     * with no log) goes at the end, oldest first.
     */
    /**
     * The chat with each recorded question placed where it happened (1.4.3, the user: answered questions
     * sat at the bottom, under newer messages). Claude's AskUserQuestion is merged into its tool call.
     * Every other question goes after the last item whose time ([times], the computer's clock) is at
     * or before the question's ([QuestionItem.at] on the phone's clock, less [hostOffsetMs], the phone
     * clock minus the computer's), and never before its anchor ([QuestionItem.after], the newest item
     * when it appeared). Items without a time take the time of the item before them. A question
     * older than every loaded item (the chat shows only its newest part) goes to the top. Without any
     * times (Grok's log has none), the anchor alone decides; a question with neither goes last, in
     * time order, as before.
     */
    fun withQuestions(items: List<Item>, questions: List<QuestionItem>, times: Map<String, Long> = emptyMap(), hostOffsetMs: Long = 0L,
                      /** When the app first saw each item (computer clock): one seen after a question was answered always goes below it. */
                      seen: Map<String, Long> = emptyMap()): List<Item> {
        if (questions.isEmpty() && items.none { it is ToolItem && (it.name == "AskUserQuestion" || it.name == "question") }) return items
        val left = questions.toMutableList()
        // Pair each AskUserQuestion in the log with its recorded question first, so a recorded one
        // is never also placed after its anchor (which comes before the tool call in the chat).
        // 2.2.13 (codex review 7e0d3ba9): an exact match first, for every call; then a partial one only when it
        // is unambiguous both ways: the call's single candidate, and a record no other call could take. Otherwise
        // the record stays apart, so an answer is never carried to a different call.
        // speed-bcdf1f8e00: only a question tool can parse into a question; every other call is
        // skipped by name instead of being handed to fromTool on each invocation.
        val calls = items.mapNotNull { item ->
            (item as? ToolItem)?.takeIf { it.name == "AskUserQuestion" || it.name == "question" }
                ?.let(::fromTool)?.let { item.key to it }
        }
        val paired = HashMap<String, QuestionItem>()
        val exact = calls.associate { (key, asked) -> key to questions.filter { exactQuestion(asked, it) } }
        val exactCounts = exact.values.flatten().groupingBy { it }.eachCount()
        for ((key, asked) in calls) {
            val hits = exact.getValue(key)
            val m = hits.singleOrNull()?.takeIf { exactCounts[it] == 1 } ?: continue
            // Description aliases are weaker evidence than literal labels. A different call with a
            // compatible partial match can own this record, even if only this call matches the full text.
            if (!exactQuestion(asked, m, allowAliases = false) && calls.any { (otherKey, other) ->
                otherKey != key && partialQuestion(other, m)
            }) continue
            left.remove(m)
            paired[key] = m
        }
        // A repeated question has several exact matches. Pair only when every call has exactly
        // one record after it and before the next identical call, on the computer's clock.
        for ((hits, group) in calls.groupBy { exact.getValue(it.first) }) {
            if (group.size < 2 || hits.size != group.size || hits.any { exactCounts[it] != group.size }) continue
            if (group.any { (key, asked) -> key !in times || hits.any { !exactQuestion(asked, it, allowAliases = false) } }) continue
            val starts = group.map { times.getValue(it.first) }
            if (starts.zipWithNext().any { (a, b) -> a >= b }) continue
            val byCall = hits.groupBy { record -> starts.indexOfLast { it <= record.at - hostOffsetMs } }
            if (!group.indices.all { byCall[it]?.size == 1 }) continue
            group.forEachIndexed { i, (key, _) ->
                val record = byCall.getValue(i).single()
                paired[key] = record
                left.remove(record)
            }
        }
        // Unresolved calls with exact hits still count as competing partial claimants.
        val open = calls.filter { it.first !in paired }
        val partial = open.associate { (key, asked) ->
            key to left.filter { it !in exactCounts && partialQuestion(asked, it) }
        }
        val partialCounts = partial.values.flatten().groupingBy { it }.eachCount()
        for ((key, hits) in partial) {
            if (exact.getValue(key).isNotEmpty()) continue
            val m = hits.singleOrNull()?.takeIf { partialCounts[it] == 1 } ?: continue
            left.remove(m)
            paired[key] = m
        }
        val asks = HashMap<String, QuestionItem>()
        for ((key, asked) in calls) asks[key] = paired[key]?.let { merge(asked, it) } ?: asked
        // Each item's time, carried forward over items that have none. Items before the first known
        // time (history read in bulk from a log without times) count as older than any question.
        val eff = LongArray(items.size)
        var last = Long.MIN_VALUE + 1
        items.forEachIndexed { i, it -> times[it.key]?.let { t -> if (t > last) last = t }; eff[i] = last }
        val timed = items.any { times[it.key] != null }
        val index = HashMap<String, Int>(items.size * 2).also { m -> items.forEachIndexed { i, it -> m[it.key] = i } }
        // Where each question goes: after item [pos], -1 for before every item.
        val at = HashMap<Int, MutableList<QuestionItem>>()
        for (q in left) {
            val anchor = q.after?.let { index[it] } ?: -1
            val pos = when {
                timed -> {
                    val qt = q.at - hostOffsetMs
                    var t = -1
                    for (i in eff.indices) if (eff[i] != Long.MIN_VALUE && eff[i] <= qt) t = i
                    // Inside the untimed history (no real time at or before the question), the anchor
                    // decides when there is one; the end of that history only for a question without
                    // one (1.4.3, from review).
                    if (t >= 0 && eff[t] == Long.MIN_VALUE + 1 && anchor >= 0) anchor else maxOf(t, anchor)
                }
                anchor >= 0 -> anchor
                else -> items.size - 1
            }
            // Never below an item the app first saw after the question was settled (answered, or
            // gone): that message is newer than the answer, whatever its log time says (1.4.3, the user).
            val settled = if (q.doneAt > 0) q.doneAt - hostOffsetMs else Long.MAX_VALUE
            val firstAfter = items.indices.firstOrNull { i -> seen[items[i].key]?.let { it > settled } == true } ?: items.size
            at.getOrPut(maxOf(anchor, minOf(pos, firstAfter - 1))) { mutableListOf() } += q
        }
        val out = ArrayList<Item>(items.size + questions.size)
        at[-1]?.let { out += it.sortedBy { q -> q.at } }
        items.forEachIndexed { i, it ->
            val ask = asks[it.key]
            // Step titles identify a single tabbed dialog. Independent questions have no step titles.
            if (ask != null && ask.parts.size > 1 && ask.parts.all { part -> part.title == null }) {
                ask.parts.forEachIndexed { n, part ->
                    out += ask.copy(key = "${ask.key}:$n", parts = listOf(part))
                }
            } else out += ask ?: it
            at[i]?.let { out += it.sortedBy { q -> q.at } }
        }
        return out
    }

    // ---- On the phone ---------------------------------------------------------------------------

    fun toJson(q: QuestionItem): JSONObject = JSONObject().put("k", q.key).put("state", q.state.name).putOpt("agent", q.agent)
        .putOpt("after", q.after).put("at", q.at).put("doneAt", q.doneAt).putOpt("action", q.action).put("sig", q.sig)
        .putOpt("recorded", q.recorded).putOpt("screen", q.screen).put("btw", q.btw)
        .put("parts", JSONArray(q.parts.map { p ->
            JSONObject().putOpt("title", p.title).put("q", p.question).put("details", JSONArray(p.details)).putOpt("cmd", p.command)
                .put("options", JSONArray(p.options)).putOpt("answer", p.answer)
                .apply { if (p.descriptions.isNotEmpty()) put("descs", JSONArray(p.descriptions.map { it ?: JSONObject.NULL })) }
        }))

    private fun JSONObject.s(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }

    fun fromJson(o: JSONObject): QuestionItem = QuestionItem(
        key = o.getString("k"),
        parts = o.getJSONArray("parts").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { p ->
                QPart(p.s("title"), p.optString("q"), p.optJSONArray("details").strings(), p.s("cmd"), p.optJSONArray("options").strings(), p.s("answer"),
                    p.optJSONArray("descs")?.let { d -> (0 until d.length()).map { if (d.isNull(it)) null else d.optString(it) } }.orEmpty())
            }
        },
        state = runCatching { QState.valueOf(o.optString("state")) }.getOrDefault(QState.DISMISSED),
        agent = o.s("agent"), after = o.s("after"), at = o.optLong("at"), doneAt = o.optLong("doneAt"),
        action = o.s("action"), sig = o.optString("sig"), recorded = o.s("recorded"), screen = o.s("screen"),
        btw = o.optBoolean("btw"),
    )

    /**
     * The log with a /btw exchange added (2.1.4). The same question seen again within ten minutes
     * replaces its record when the answer read now is at least as long (a later read saw more).
     */
    fun btw(log: List<QuestionItem>, question: String, answer: String, partial: Boolean, anchor: String?, now: Long): List<QuestionItem> {
        val sig = "btw:" + question.filterNot(Char::isWhitespace).hashCode().toUInt().toString(16)
        val i = log.indexOfLast { it.btw && it.sig == sig && now - it.at < 10 * 60_000L }
        val note = if (partial) "The panel showed only part of the answer; the rest is in Terminal." else null
        if (i >= 0) {
            val old = log[i]
            if ((old.parts.firstOrNull()?.answer?.length ?: 0) > answer.length) return log
            val upd = old.copy(parts = listOf(QPart(question = "/btw $question", answer = answer)), action = note, doneAt = now)
            return if (upd == old) log else log.toMutableList().also { it[i] = upd }
        }
        val item = QuestionItem(key = "btw:$now:${sig.substringAfter(':')}", parts = listOf(QPart(question = "/btw $question", answer = answer)),
            state = QState.ANSWERED, agent = "Claude", after = anchor, at = now, doneAt = now, action = note, sig = sig, btw = true)
        return (log + item).takeLast(MAX_QUESTIONS)
    }

    /** The kept questions as JSON: the newest [MAX_QUESTIONS] within [ChatCodec.MAX_CHARS]. */
    fun encode(qs: List<QuestionItem>): String {
        val keep = ArrayList<JSONObject>()
        var chars = 0
        for (q in qs.asReversed()) {
            val j = toJson(q)
            val n = j.toString().length
            if (keep.size >= MAX_QUESTIONS || (chars + n > ChatCodec.MAX_CHARS && keep.isNotEmpty())) break
            keep += j
            chars += n
        }
        keep.reverse()
        return JSONObject().put("v", 1).put("questions", JSONArray(keep)).toString()
    }

    fun decode(s: String): List<QuestionItem>? = runCatching {
        val o = JSONObject(s)
        if (o.optInt("v") != 1) return null
        val a = o.getJSONArray("questions")
        (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
    }.getOrNull()

    /** The question as plain text, for copying, sharing and the Markdown export. */
    fun plain(q: QuestionItem): String = buildString {
        append(label(q)).append('\n')
        for (p in q.parts) {
            append('\n')
            p.title?.let { append(it).append('\n') }
            if (p.question.isNotBlank()) append(p.question).append('\n')
            p.details.forEach { append(it).append('\n') }
            p.command?.let { append("    ").append(it).append('\n') }
            if (p.options.isNotEmpty()) p.options.forEach { append("- ").append(it).append('\n') }
            p.answer?.let { append(if (q.btw) "\n" else "Your answer: ").append(it).append('\n') }
            noAnswerNote(q, p)?.let { append(it).append('\n') }
        }
        q.action?.let { append("\nThen: ").append(it).append('\n') }
        q.recorded?.let { append("\nRecorded answer: ").append(it).append('\n') }
    }.trimEnd()

    /** "Question from Claude, answered", "..., answered elsewhere", "..., dismissed", "..., waiting for you". */
    fun label(q: QuestionItem): String {
        if (q.btw) return "Side question (btw) to ${q.agent ?: "the agent"}"
        val who = q.agent?.let { "Question from $it" } ?: "Question"
        val n = q.parts.size
        val what = if (n >= 2) "$who ($n questions)" else who
        return what + ", " + when (q.state) {
            QState.OPEN -> "waiting for you"
            QState.ANSWERED -> "answered"
            QState.ELSEWHERE -> "answered elsewhere"
            QState.DISMISSED -> "dismissed"
        }
    }
}
