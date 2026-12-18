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
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Reflow
import com.billmongan.herdrdroid.herdr.Seg
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.delay

/**
 * 2.2.19 (Bill, 2026-12-17: "Question only rendered as text in chat view not as a card"): a question the agent asked
 * in its message, with no dialog on the pane ("Want me to push it?", "Which one?" over a numbered list). [choices]
 * are ordinary messages, never keys: a choice's label and the message it sends. [message] is the whole message.
 */
internal data class TextQuestion(val message: String, val question: String, val choices: List<Choice>) {
    data class Choice(val label: String, val send: String)

    companion object {
        private val NUMBERED = Regex("""^\s{0,3}(?:[-*•]\s+)?\*{0,2}(\d{1,2}|[A-Ha-h])[.)]\*{0,2}\s+(\S.*)$""")
        private val BULLET = Regex("""^\s{0,3}[-*•]\s+(\S.*)$""")
        private val QUOTED = Regex(""""[^"]*"|“[^”]*”|`[^`]*`""")
        private val SENTENCE_END = Regex("""(?<=[.!?])\s+""")
        /** Asks to pick, so a list next to it holds the answers. */
        private val PICKS = Regex("""\b(?:which|pick|choose|option|options|prefer|would you like|do you want|want me to|should i|shall i|how should)\b""", RegexOption.IGNORE_CASE)
        private val YES_NO = Regex("""^(?:so|then|and|also|or|ok|okay)?,?\s*(?:do you )?(?:want me to|want to|want|should (?:i|we)|shall (?:i|we)|would you like (?:me )?to|ok(?:ay)? (?:to|if)|is (?:that|this|it) ok|can i|may i|ready (?:to|for)|does (?:that|this) (?:look|sound|work)|sounds? good|go ahead|proceed)\b""", RegexOption.IGNORE_CASE)
        /** Put to the reader, unlike "Why did it fail?" in an explanation. */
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
            if (!ask.endsWith("?") || !TO_YOU.containsMatchIn(ask) && !YES_NO.containsMatchIn(ask)) return null
            val above = blocks.getOrNull(blocks.size - 2)?.options?.takeIf { it.size in 2..9 }
            val yesNo = YES_NO.containsMatchIn(ask) && !EITHER_OR.containsMatchIn(ask)
            val choices = when {
                yesNo -> listOf(Choice("Yes", "Yes"), Choice("No", "No"))
                above != null && PICKS.containsMatchIn(ask) -> above
                else -> emptyList()
            }
            return TextQuestion(message, ask, choices)
        }

        private fun closing(paragraph: String): String =
            paragraph.replace(QUOTED, " ").trim().trimEnd('*', '_', ' ').split(SENTENCE_END).last().trim().trimStart('*', '_', ' ')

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
            items.dropLastWhile { it is NoteItem || it is ThinkItem }.takeLastWhile { it is TextItem }
                .joinToString("\n\n") { (it as TextItem).text }.takeIf(String::isNotBlank)?.let(::of)

        /** The same from the screen, for an agent with no readable log. */
        fun onScreen(screen: String, agent: String?): TextQuestion? {
            val segs = Reflow.parse(screen, agent == "agy", agent == "grok", agent, false).dropLastWhile { it is Seg.Footer }
            val own = segs.takeLastWhile { it is Seg.Para || it is Seg.Code || it is Seg.Gap }.filterNot { it is Seg.Para && it.detail } // quiet rows ("Worked for 7m")
            return own.joinToString("\n") { s ->
                when (s) {
                    // At the margin "•" is Codex's mark on a message, not an option's.
                    is Seg.Para -> if (s.mark?.firstOrNull()?.isLetterOrDigit() == true || s.mark == "-" || s.mark == "*" || s.mark == "•" && s.indent > 0)
                        "${s.mark} ${s.text}" else "\n${s.text}\n"
                    is Seg.Gap -> ""
                    else -> "\n```\n```\n"
                }
            }.takeIf(String::isNotBlank)?.let(::of)
        }

        /** A dialog on the pane always wins: no reply card next to its card, its raw keys or its rows. */
        fun allowed(card: Prompt?, promptLike: Boolean, rawKeys: Boolean): Boolean = card == null && !promptLike && !rawKeys

        /** A question dialog the agent's log says is still open ("AskUserQuestion", OpenCode's "question"). */
        fun dialogOpenInLog(items: List<Item>, status: Status?): Boolean =
            status != Status.DONE && status != Status.IDLE &&
                (items.lastOrNull { it !is NoteItem && it !is ThinkItem } as? ToolItem)
                    ?.let { it.state == ToolState.RUNNING && (it.name == "AskUserQuestion" || it.name == "question") } == true
    }
}

/** How long a message must stay the newest while herdr says "working" (background agents) before its question shows. */
internal const val TEXT_QUESTION_SETTLE_MS = 3_000L

/**
 * The open pane's [TextQuestion], from its log ([items]) or, with none, its [screen]. Hidden once replied to or while
 * a message is on its way. [send] says whether the message was taken.
 */
@Composable
internal fun PaneTextQuestion(vm: AppViewModel, paneId: String, status: Status?, items: List<Item>?, screen: String, send: (String) -> Boolean) {
    val agent = canonicalAgent(vm.pane(paneId)?.agent.orEmpty())
    val q = remember(items, if (items == null) screen else "", agent) {
        if (items != null) TextQuestion.inLog(items) else TextQuestion.onScreen(screen, agent)
    }
    var repliedTo by rememberSaveable(paneId) { mutableStateOf<String?>(null) }
    var settled by remember(paneId) { mutableStateOf<String?>(null) }
    LaunchedEffect(q?.message, status == Status.WORKING) {
        if (status == Status.WORKING && settled != q?.message) delay(TEXT_QUESTION_SETTLE_MS)
        settled = q?.message
    }
    if (q == null || q.message != settled || q.message == repliedTo || vm.pendingFor(paneId).isNotEmpty()) return
    TextQuestionCard(q, onSend = { if (send(it)) repliedTo = q.message }, onDismiss = { repliedTo = q.message })
}

/** A light card under the message: its choices and a text box, both sent as an ordinary message. */
@Composable
internal fun TextQuestionCard(q: TextQuestion, onSend: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable(q.message) { mutableStateOf("") }
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.KeyEdge),
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag("text-question")) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Reply", color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("text-question-dismiss")) { Text("Hide") }
            }
            q.choices.forEachIndexed { i, c ->
                OutlinedButton(onClick = { onSend(c.send) }, modifier = Modifier.fillMaxWidth().testTag("text-question-choice-$i")) {
                    Text(c.label, color = Palette.Ink, modifier = Modifier.fillMaxWidth())
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text("Type a reply") },
                    modifier = Modifier.weight(1f).testTag("text-question-text"))
                Button(enabled = text.isNotBlank(), onClick = { val t = text.trim(); text = ""; onSend(t) },
                    modifier = Modifier.testTag("text-question-send")) { Text("Send") }
            }
        }
    }
}
