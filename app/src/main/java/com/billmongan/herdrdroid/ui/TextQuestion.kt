package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Reflow
import com.billmongan.herdrdroid.herdr.Seg
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.composerBoxStart
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.herdr.withoutClaudeStatusNotices
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.thisSession
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 2.2.19 (the user, 2026-12-17: "Question only rendered as text in chat view not as a card"): a question the agent asked
 * in its message, with no dialog on the pane ("Want me to push it?", "Which one?" over a numbered list). [choices]
 * are ordinary messages, never keys: a choice's label and the message it sends. [message] is the whole message.
 */
internal data class TextQuestion(val message: String, val question: String, val choices: List<Choice>) {
    data class Choice(val label: String, val send: String)

    companion object {
        private val NUMBERED = Regex("""^\s{0,3}(?:[-*•]\s+)?\*{0,2}(\d{1,2}|[A-Ha-h])[.)]\*{0,2}\s+(\S.*)$""")
        private val BULLET = Regex("""^\s{0,3}[-*•]\s+(\S.*)$""")
        private val QUOTED = Regex(""""[^"]*"|“[^”]*”|`[^`]*`""")
        /** Not before a small letter ("e.g. the roses") or a bracket ("(yes/no)"). */
        private val SENTENCE_END = Regex("""(?<=[.!?])\s+(?![\p{Ll}(])""")
        private val ASIDE = Regex("""(?<=\?)\s*\([^()]*\)$""")
        /** Asks to pick, so a list next to it holds the answers. */
        private val PICKS = Regex("""\b(?:which|pick|choose|option|options|prefer|would you like|do you want|want me to|should i|shall i|how should)\b""", RegexOption.IGNORE_CASE)
        private val YES_NO = Regex("""^(?:so|then|and|also|or|ok|okay)?,?\s*(?:do you )?(?:want me to|want to|want|should (?:i|we)|shall (?:i|we)|would you like (?:me )?to|ok(?:ay)? (?:to|if)|is (?:that|this|it) ok|can i|may i|ready (?:to|for)|does (?:that|this) (?:look|sound|work)|sounds? good|go ahead|proceed)\b""", RegexOption.IGNORE_CASE)
        /** 2.2.33: any other question that opens with its verb ("Is it fine to ..."), also after a clause ("Once it is dry, should ..."). */
        private val VERB_FIRST = Regex("""^(?:(?!(?:why|what|which|who|whose|when|where|how)\b)[^,:;?]{1,80}[,:;]\s*)?(?!(?:can|could|will|would) you (?!like\b)|do you (?:have|know|remember|recall)\b)""" +
            """(?:is|are|am|was|were|do|does|did|has|have|should|shall|may|can|will|would|could)\b""", RegexOption.IGNORE_CASE)
        /** Asked by the message itself, not of the reader ("Why did it fail?"); 2.2.33: every other question that ends a message is yours. */
        private val EXPLAINS = Regex("""^(?:so |and |but )?(?:why|how come|what (?:changed|happened|went wrong|caused|broke)|who (?:changed|broke))\b""", RegexOption.IGNORE_CASE)
        private val TO_YOU = Regex("""\b(?:you|your|i|me|which)\b""", RegexOption.IGNORE_CASE)
        private val EITHER_OR = Regex("""\bor\b(?!\s+not\b)""", RegexOption.IGNORE_CASE)

        private class Block(val options: List<Choice>?, val text: String)

        /** The question [message] ends with, or null: one in a quote or code, or followed by more text, is not one. */
        fun of(message: String): TextQuestion? {
            val blocks = blocksOf(message)
            val last = blocks.lastOrNull() ?: return null
            if (last.options != null) {
                val lead = blocks.getOrNull(blocks.size - 2)?.takeIf { it.options == null } ?: return null
                val ask = closing(lead.text)
                if (last.options.size !in 2..9 || !PICKS.containsMatchIn(ask) || !(ask.endsWith("?") || ask.endsWith(":"))) return null
                return TextQuestion(message, ask, last.options)
            }
            val ask = closing(last.text)
            if (!ask.endsWith("?") || EXPLAINS.containsMatchIn(ask) && !TO_YOU.containsMatchIn(ask)) return null
            val above = blocks.getOrNull(blocks.size - 2)?.options?.takeIf { it.size in 2..9 }
            val yesNo = (YES_NO.containsMatchIn(ask) || VERB_FIRST.containsMatchIn(ask)) && !EITHER_OR.containsMatchIn(ask)
            val choices = when {
                yesNo -> listOf(Choice("Yes", "Yes"), Choice("No", "No"))
                above != null && PICKS.containsMatchIn(ask) -> above
                else -> emptyList()
            }
            return TextQuestion(message, ask, choices)
        }

        private fun closing(paragraph: String): String =
            paragraph.replace(QUOTED, " ").trimEnd { it !in "?.!:)" && !it.isLetterOrDigit() }.replace(ASIDE, "").split(SENTENCE_END).last().trim().trimStart('*', '_', ' ')

        /** Paragraphs and option lists in order, without fenced code and quoted lines. */
        private fun blocksOf(message: String): List<Block> {
            val out = mutableListOf<Block>()
            val prose = mutableListOf<String>()
            val options = mutableListOf<Choice>()
            fun endProse() { if (prose.isNotEmpty()) out += Block(null, prose.joinToString(" ") { it.trim() }); prose.clear() }
            fun endOptions() { if (options.isNotEmpty()) out += Block(options.toList(), ""); options.clear() }
            var fence = false
            for (line in message.replace("\r", "").lines()) {
                if (line.trimStart().startsWith("```")) { fence = !fence; endProse(); endOptions(); out += Block(null, "code"); continue }
                if (fence) continue
                if (line.trimStart().startsWith(">")) { endProse(); endOptions(); out += Block(null, "quote"); continue }
                val numbered = NUMBERED.matchEntire(line)
                val bullet = if (numbered == null) BULLET.matchEntire(line) else null
                when {
                    line.isBlank() -> endProse()
                    numbered != null || bullet != null -> {
                        endProse()
                        val label = (numbered?.groupValues?.get(2) ?: bullet!!.groupValues[1]).replace("**", "").replace("`", "").trim()
                        val mark = numbered?.groupValues?.get(1)
                        if (mark == "1" || mark.equals("a", true)) endOptions()
                        options += Choice(label, if (mark == null) label else "$mark. $label")
                    }
                    options.isNotEmpty() && line.startsWith("  ") -> Unit // the rest of an option
                    else -> { endOptions(); prose += line }
                }
            }
            endProse()
            endOptions()
            return out
        }

        /** The agent's newest message in its log, when nothing came after it (your reply, a tool call). */
        fun inLog(items: List<Item>): TextQuestion? =
            items.thisSession().dropLastWhile { it is NoteItem || it is ThinkItem }.takeLastWhile { it is TextItem }
                .joinToString("\n\n") { (it as TextItem).text }.takeIf(String::isNotBlank)?.let(::of)

        /** The same from the screen, for an agent with no readable log. */
        fun onScreen(screen: String, agent: String?): TextQuestion? {
            val segs = Reflow.parse(endedMessage(screen, agent), agent == "agy", agent == "grok", agent, false).dropLastWhile { it is Seg.Footer }
            val own = segs.takeLastWhile { it is Seg.Para || it is Seg.Code || it is Seg.Gap }.filterNot { it is Seg.Para && it.detail } // quiet rows ("Worked for 7m")
            // From the newest message's own mark on.
            val last = own.drop(own.indexOfLast { it is Seg.Para && it.indent == 0 && it.mark in MESSAGE_MARKS }.coerceAtLeast(0))
            return last.joinToString("\n") { s ->
                when (s) {
                    // At the margin "•" is Codex's mark on a message, not an option's.
                    is Seg.Para -> when {
                        s.mark?.firstOrNull()?.isLetterOrDigit() == true || s.mark == "-" || s.mark == "*" || s.mark == "•" && s.indent > 0 -> "${s.mark} ${s.text}"
                        s.mark != null -> "\n${s.text}"
                        // 2.2.33: rows with no blank one between them are one paragraph, as in the log: a long word leaves a short row.
                        else -> s.text
                    }
                    is Seg.Gap -> ""
                    else -> "\n```\n```\n"
                }
            }.trim().takeIf(String::isNotBlank)?.let(::of)
        }

        private val MESSAGE_MARKS = setOf("●", "⏺", "•")
        /** Claude's row under a turn that ended ("✻ Baked for 46s · done 3:05 AM · 4 shells still running"); a running turn's has "…". */
        private val TURN_ENDED = Regex("""^\s*[✻✽✶✳✢·*] \p{Lu}\p{L}+ for (?:\d+[dhms]\s?)+(?:· .*)?$""")
        private val SAID_AFTER = Regex("""^\s*[●⏺❯]""")

        /** 2.2.33: [screen] without what Claude draws between a finished message and its box: the turn's end row, a recap, its notices. */
        private fun endedMessage(screen: String, agent: String?): String {
            if (agent != "claude") return screen
            val text = withoutClaudeStatusNotices(screen)
            val box = composerBoxStart(text, agent) ?: return text
            val rows = text.lines()
            val plain = rows.map { stripAnsi(it).trimEnd() }
            val end = (minOf(box, rows.size) - 1 downTo 0).firstOrNull { TURN_ENDED.matches(plain[it]) } ?: return text
            if ((end + 1 until box).any { SAID_AFTER.containsMatchIn(plain[it]) }) return text
            return (rows.take(end) + rows.drop(box)).joinToString("\n")
        }

        /** Letters and digits only: the log's text has marks and line ends that the screen draws otherwise. */
        internal fun key(text: String): String = text.filter { it.isLetterOrDigit() }

        /**
         * 2.2.33: the question on the screen of an agent that is done, when its log ([items]) does not have that message yet
         * (a slow link, a chat shown from its kept copy). Once the log has the words, the log alone says whether they are open.
         */
        fun aheadOfLog(items: List<Item>, screen: String, agent: String?, status: Status?): TextQuestion? {
            if (status != Status.DONE && status != Status.IDLE) return null
            val q = onScreen(screen, agent) ?: return null
            return q.takeUnless { has(items, q) }
        }

        internal fun has(items: List<Item>, q: TextQuestion): Boolean = key(q.question).takeLast(60).let { ask -> items.any { it is TextItem && ask in key(it.text) } }

        /** A dialog on the pane always wins: no reply card next to its card, its raw keys or its rows. */
        fun allowed(card: Prompt?, promptLike: Boolean, rawKeys: Boolean): Boolean = card == null && !promptLike && !rawKeys

        /** A question dialog the agent's log says is still open ("AskUserQuestion", OpenCode's "question"). */
        fun dialogOpenInLog(items: List<Item>, status: Status?): Boolean =
            status != Status.DONE && status != Status.IDLE &&
                (items.thisSession().lastOrNull { it !is NoteItem && it !is ThinkItem } as? ToolItem)
                    ?.let { it.state == ToolState.RUNNING && (it.name == "AskUserQuestion" || it.name == "question") } == true
    }
}

/** How long a message must stay the newest while herdr says "working" (background agents) before its question shows. */
internal const val TEXT_QUESTION_SETTLE_MS = 3_000L

/**
 * The open pane's [TextQuestion], from its log ([items]) or, with none or one that lags, its [screen]. Hidden once replied to or while
 * a message is on its way. [readScreen] reads the pane again before a reply goes out.
 */
@Composable
internal fun PaneTextQuestion(vm: AppViewModel, paneId: String, status: Status?, items: List<Item>?, screen: String, readScreen: suspend () -> Unit) {
    val agent = canonicalAgent(vm.pane(paneId)?.agent.orEmpty())
    val logged = remember(items) { items?.let { TextQuestion.inLog(it) } }
    val drawn = remember(items, screen, agent, status, logged) {
        when {
            items == null -> TextQuestion.onScreen(screen, agent)
            logged == null && vm.paneReadProblem == null -> TextQuestion.aheadOfLog(items, screen, agent, status)
            else -> null
        }
    }
    val q = logged ?: drawn
    val fromLog = logged != null
    var repliedTo by rememberSaveable(paneId) { mutableStateOf<String?>(null) }
    var settled by remember(paneId) { mutableStateOf<String?>(null) }
    LaunchedEffect(q?.message, status == Status.WORKING) {
        if (status == Status.WORKING && settled != q?.message) delay(TEXT_QUESTION_SETTLE_MS)
        settled = q?.message
    }
    if (q == null || q.message != settled || q.message == repliedTo || vm.replyOnItsWay(paneId, items.takeIf { fromLog })) return
    val asked = TextQuestion.key(q.question) // the same from the screen and then from its log, so a half-typed reply stays
    var sending by remember(paneId, asked) { mutableStateOf(false) }
    // 2.2.33: keyed, so that a reply kept while Terminal showed never comes back under another question.
    androidx.compose.runtime.key(asked) { TextQuestionCard(q, sending, said = q.message.takeIf { items != null && !fromLog && !TextQuestion.has(vm.transcriptItems, q) }, onDismiss = { repliedTo = q.message }, onSend = { text ->
        val pane = vm.pane(paneId)
        if (pane != null && !sending) {
            sending = true
            // Twice: a stream that applied a newer entry meanwhile fails the first read, and the second sees it.
            vm.replyToTextQuestion(pane, q, text, log = fromLog, refresh = {
                if (fromLog) vm.hasTranscriptReader(paneId) && (vm.readTranscript(paneId) || vm.readTranscript(paneId))
                else vm.readScreenAnew(readScreen) || vm.readScreenAnew(readScreen)
            }) {
                sending = false
                repliedTo = q.message
            }
        }
    }) }
}

/**
 * A message of yours is on its way to [paneId] that may answer the open question. One sent before the question was asked
 * (2.2.33) is no answer to it: a row the log never matched hid the card of every question for a quarter of an hour.
 * [items]: the log the question is in, or null when it was read from the screen.
 */
private fun AppViewModel.replyOnItsWay(paneId: String, items: List<Item>?): Boolean {
    val asked = items?.lastOrNull { it is TextItem }?.let { transcriptLogTimes[it.key] }?.plus(hostOffsetMs())
    return pendingFor(paneId).any { (_, at) -> asked == null || at >= asked }
}

/**
 * Sends [text] as an ordinary message, once a fresh read ([refresh], false when it didn't work) shows [q] still
 * unanswered on the open pane, and checks that and the app lock again up to the write. When the app can't tell, nothing
 * is sent and the reply waits in the message box it was typed beside. Text already in that box stays there either way.
 * [done] says whether the reply went to the send path.
 */
internal fun AppViewModel.replyToTextQuestion(pane: Pane, q: TextQuestion, text: String, log: Boolean, refresh: suspend () -> Boolean, done: (Boolean) -> Unit) {
    val server = current?.id
    val agent = canonicalAgent(pane.agent.orEmpty())
    fun open(): Boolean = !locked && current?.id == server && (screen as? Screen.Agent)?.paneId == pane.id && when {
        log -> transcriptPane == pane.id && TextQuestion.inLog(transcriptItems)?.message == q.message
        else -> paneTextPane == pane.id && paneReadProblem == null &&
            TextQuestion.onScreen(paneText, agent)?.let { it.question == q.question && it.choices == q.choices } == true
    }
    viewModelScope.launch {
        val bound = AppViewModel.BoundSend(pane, text, admitted = ::open, refusedNote = TEXT_QUESTION_CHANGED)
        val asked = refresh() && bound.admit()
        if (asked) sendMessage(pane, text, bound = bound)
        else {
            bound.state.denied = true
            refuseBound(bound, server)
        }
        done(asked)
    }
}

/** Reads the open pane's screen; true once a read that began after this call is the one shown. */
private suspend fun AppViewModel.readScreenAnew(read: suspend () -> Unit): Boolean {
    val before = paneReadSequence
    read()
    return lastAppliedPaneRead > before && paneReadProblem == null
}

internal const val TEXT_QUESTION_CHANGED = "Not sent: the app couldn't confirm that question is still open. Your reply is in the message box."

/** A light card under the message: its choices and a text box, both sent as an ordinary message. [said]: the message, when the chat lacks it. */
@Composable
internal fun TextQuestionCard(q: TextQuestion, sending: Boolean = false, said: String? = null, onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable(TextQuestion.key(q.question)) { mutableStateOf("") }
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.KeyEdge),
        modifier = Modifier.pressGuarded(TextQuestion.key(q.question), held = true).fillMaxWidth().padding(top = 10.dp).testTag("text-question")) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Reply", color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("text-question-dismiss")) { Text("Hide") }
            }
            said?.let { androidx.compose.foundation.text.selection.SelectionContainer { Text(it, color = Palette.Ink, modifier = Modifier.testTag("text-question-said")) } }
            q.choices.forEachIndexed { i, c ->
                OutlinedButton(enabled = !sending, onClick = { onSend(c.send) }, modifier = Modifier.fillMaxWidth().testTag("text-question-choice-$i")) {
                    Text(c.label, color = Palette.Ink, modifier = Modifier.fillMaxWidth())
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text("Type a reply") },
                    modifier = Modifier.weight(1f).testTag("text-question-text"))
                Button(enabled = text.isNotBlank() && !sending, onClick = { val t = text.trim(); text = ""; onSend(t) },
                    modifier = Modifier.testTag("text-question-send")) { Text("Send") }
            }
        }
    }
}
