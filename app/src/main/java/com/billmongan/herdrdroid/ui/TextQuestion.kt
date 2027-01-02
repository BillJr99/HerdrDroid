package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AnswerCheck
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.ProseQuestions
import com.billmongan.herdrdroid.atPrompt
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.sameCardOccupant
import com.billmongan.herdrdroid.herdr.AnswerLog
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Reflow
import com.billmongan.herdrdroid.herdr.Seg
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.composerBoxStart
import com.billmongan.herdrdroid.herdr.redactCommandText
import com.billmongan.herdrdroid.herdr.detectOpenCodePermission
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.isOpenCode
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.herdr.withoutClaudeStatusNotices
import com.billmongan.herdrdroid.herdr.withoutClaudeSurvey
import com.billmongan.herdrdroid.herdr.withoutInputBox
import com.billmongan.herdrdroid.questions.QuestionAdvice
import com.billmongan.herdrdroid.questions.recommendedOf
import com.billmongan.herdrdroid.transcript.ImageItem
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.thisSession
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.billmongan.herdrdroid.BoundSend

/**
 * 2.2.19 (the user, 2026-12-17: "Question only rendered as text in chat view not as a card"): a question the agent asked
 * in its message, with no dialog on the pane ("Want me to push it?", "Which one?" over a numbered list). [choices]
 * are ordinary messages, never keys: a choice's label and the message it sends. [message] is the whole message.
 */
internal data class TextQuestion(val message: String, val question: String, val choices: List<Choice>,
    /** 2.2.33: every question at the end of the message; [question] is the last. */
    val questions: List<String> = listOf(question),
    /** Only other agents have written in this session, so it asks one of them. */
    val forAgent: Boolean = false,
    /** 2.2.33: the label of the answer the message says it recommends, or null. It is only marked, never sent by itself. */
    val recommended: String? = null,
    /** 2.3.5: read from a screen whose first row is in the middle of its paragraph, so there may be more in front of it. */
    val clipped: Boolean = false,
    /** 2.3.24: numbered items from the summary referenced by the question (e.g. "1 through 6", "1 to 3 and 5"). */
    val items: List<NumberedItem> = emptyList(),
    /** 2.3.24: markdown tables before the question, kept readable on the card. */
    val tables: List<String> = emptyList()) {
    fun sameAsk(now: TextQuestion): Boolean = !clipped && !now.clipped && !now.forAgent &&
        questions.size == now.questions.size && questions.zip(now.questions).all { (a, b) -> sameWords(a, b) } &&
        sameChoices(this, now)

    /** [full]: the label with the rows that go on under it in the message. */
    data class Choice(val label: String, val send: String, val full: String = label)

    /** One numbered item referenced by a closing question, selectable with a checkbox. */
    data class NumberedItem(val number: Int, val text: String)

    /** 2.3.5: its list is there from the first answer on: a list whose top is off the screen starts with a later number. */
    val wholeList: Boolean get() = choices.firstOrNull()?.let { it.send == it.label || it.send.startsWith("1.") || it.send.startsWith("a.", true) } == true

    /** 2.2.33: the agent waits for you. "Anything else?" gets its card and nothing more; 2.3.5: "What next?" over its answers waits. */
    val waits: Boolean get() = !forAgent && (questions.any { !COURTESY.containsMatchIn(it) } || choices.size >= 2 && choices != YES_OR_NO)
    /** The first question in one short line, for lists. */
    val words: String get() = (questions.firstOrNull { !COURTESY.containsMatchIn(it) } ?: question).replace("**", "").replace("`", "").let { if (it.length <= WORDS_MAX) it else it.take(WORDS_MAX).trimEnd() + "…" }

    companion object {
        private val NUMBERED = Regex("""^\s{0,3}(?:[-*•]\s+)?\*{0,2}(\d{1,2}|[A-Ha-h])[.)]\*{0,2}\s+(\S.*)$""")
        private val BULLET = Regex("""^\s{0,3}[-*•]\s+(\S.*)$""")
        private val QUOTED = Regex(""""[^"]*"|“[^”]*”|(?<!\w)'[^']*'(?!\w)|‘[^’]*’|`[^`]*`""")
        /** Not before a small letter ("e.g. the roses") or a bracket ("(yes/no)"). */
        private val SENTENCE_END = Regex("""(?<=[.!?])\s+(?![\p{Ll}(])""")
        private val ASIDE = Regex("""(?<=\?)\s*\([^()]*\)$""")
        /** Asks to pick, so a list next to it holds the answers. */
        private val PICKS = Regex("""\b(?:which|pick|choose|option|options|prefer|would you like|do you want|want me to|should i|shall i|how should)\b""", RegexOption.IGNORE_CASE)
        /** 2.3.5: "What next?" right over a list. "What's next:" is a plan and "How do you install it?" an instruction: both stay out. */
        private val NEXT = Regex("""^\**(?:so,? |and |ok(?:ay)?,? )?(?:(?:what|where) (?:next|now)|what (?:should|shall|do) (?:we|i)\b[^?]*\b(?:next|now|first))\?\**$""", RegexOption.IGNORE_CASE)
        private fun picks(ask: String) = PICKS.containsMatchIn(ask) || NEXT.matches(ask)
        private val YES_NO = Regex("""^(?:so|then|and|also|or|ok|okay)?,?\s*(?:do you )?(?:want me to|want to|want|should (?:i|we)|shall (?:i|we)|would you like (?:me )?to|ok(?:ay)? (?:to|if)|is (?:that|this|it) ok|can i|may i|ready (?:to|for)|does (?:that|this) (?:look|sound|work)|sounds? good|go ahead|proceed)\b""", RegexOption.IGNORE_CASE)
        /** 2.2.33: any other question that opens with its verb ("Is it fine to ..."), also after a clause ("Once it is dry, should ..."). */
        private val VERB_FIRST = Regex("""^(?:(?!(?:why|what|which|who|whose|when|where|how)\b)[^,:;?]{1,80}[,:;]\s*)?(?!(?:can|could|will|would) you (?!like\b)|do you (?:have|know|remember|recall)\b)""" +
            """(?:is|are|am|was|were|do|does|did|has|have|should|shall|may|can|will|would|could)\b""", RegexOption.IGNORE_CASE)
        /** Asked by the message itself, not of the reader ("Why did it fail?"); 2.2.33: every other question that ends a message is yours. */
        private val EXPLAINS = Regex("""^(?:so |and |but )?(?:why|how come|what (?:changed|happened|went wrong|caused|broke)|who (?:changed|broke))\b""", RegexOption.IGNORE_CASE)
        private val TO_YOU = Regex("""\b(?:you|your|i|me|which)\b""", RegexOption.IGNORE_CASE)
        private val EITHER_OR = Regex("""\bor\b(?!\s+not\b)""", RegexOption.IGNORE_CASE)

        private class Block(val options: List<Choice>?, val text: String)

        /** What may follow a question without answering it: "I'll wait for your word.", "Either is fine." */
        private val CLOSING = Regex("""^(?:i(?:'ll| will| can| am|'m) (?:wait|hold|stand|leave|start|begin|go|do|ready|waiting|holding|happy|on standby|take)|let me know|just (?:say|tell|let|reply)|tell me|say (?:the word|so|yes|no|which|go)|""" +
            """either|both (?:are|work|would)|no (?:rush|hurry)|happy to|your call|up to you|otherwise|if (?:not|so|yes|you)\b|once you|when you|thanks|thank you|waiting|standing by|holding|nothing (?:is|was|has|will|changes|happens|goes|runs|else)|until (?:then|you)|meanwhile|in the meantime|everything else|the rest|it can wait|that can wait|""" +
            """(?:a|one) (?:yes|no|number|word)|that (?:means|would|takes|costs)|it would|this would|please (?:reply|answer|say|tell|let)|reply|answer|my (?:pick|suggestion|recommendation|vote|advice)|i(?:'d| would) (?:suggest|recommend|go|pick|lean|take)|i (?:recommend|suggest|lean)|the default)""", RegexOption.IGNORE_CASE)
        private const val CLOSING_MAX = 160
        /** Says something, asks nothing. */
        private val RHETORICAL = Regex("""^(?:who knows|why not|right|see|huh|really|so what|and then|how hard can it be)\?$""", RegexOption.IGNORE_CASE)
        /** Good manners at the end of finished work: it can be answered, but nobody waits for it. */
        private val COURTESY = Regex("""^(?:(?:so|and|ok|okay),?\s+)?(?:(?:is there |do you (?:need|want) |want me to do |need |want )?any(?:thing| ?thing) else|(?:does|did) (?:that|this|it) (?:help|make sense|answer|work for you)|make sense|sounds? good|any (?:other |more |further )?(?:questions|comments|thoughts)|""" +
            """what(?:'s| is) next|what next|what (?:would you like|do you want|should i|should we|shall i|can i) (?:me )?(?:to )?(?:do |work on |tackle |look at |help (?:you )?with )?(?:next|today)|(?:how|what) (?:else )?can i (?:help|do for you))\b""", RegexOption.IGNORE_CASE)
        /** A message from one agent to another, never a question to you. */
        private val AGENT_MAIL = Regex("""^\s*\[(?:FROM|TO):[^\]]+]""")
        private val EITHER_LEAD = Regex("""^(?:[^,:;?]{1,80}[,:;]\s*)?(?:(?:so|then|and|ok|okay),?\s+)?(?:should (?:i|we)|shall (?:i|we)|do you want(?: me)?(?: to)?|would you (?:like|prefer|rather)(?: me)?(?: to)?|do you prefer(?: to)?|want me to|which(?: (?:one|do you (?:want|prefer)|should (?:i|we) (?:use|take|pick|keep)))?\s*[:,])\s+(?:either\s+)?""", RegexOption.IGNORE_CASE)
        /** "one or two of them", "more or less": no choice between two answers. */
        private val LOOSE_OR = Regex("""\b(?:one|two|three|\d+|more|once|sooner)\s+or\s+(?:more|two|three|four|\d+|less|another|later|twice)\b|\bor\s+(?:so|something|anything|similar|whatever|any other)\b""", RegexOption.IGNORE_CASE)
        private val ASKS_LIST = Regex("""\b(?:questions?|you|your|answers?|decide|decisions?|need|confirm)\b""", RegexOption.IGNORE_CASE)
        /** hd236 B5: a spinner's working row ("✳ Working… (12s)", "✻ Ebbing…") is the agent at work, never a question. */
        private val WORKING_ROW = Regex("""^\s*[✳✻✽✶✢·*]\s*(?:Working|Ebbing|Baking|Running|Thinking|Crunching)\b""")

        /** hd236 B5: a command echo, a tool's own row or code is never a question, whatever herdr's status says. */
        private fun neverQuestion(message: String): Boolean {
            val lines = message.replace("\r", "").lines().filter { it.isNotBlank() }
            val first = lines.firstOrNull()?.trim() ?: return true
            if (first.startsWith("$ ")) return true
            if (first.startsWith("●") || first.startsWith("⏺")) return true
            return WORKING_ROW.containsMatchIn(lines.lastOrNull()?.trim().orEmpty())
        }

        /** The question [message] ends with, or null: one in a quote or code, or one that more text answers, is not one. */
        fun of(message: String, agent: String? = null): TextQuestion? =
            parseMessage(if (agent == "claude") withoutClaudeSurvey(message) else message, agent)

        private fun parseMessage(message: String, agent: String?): TextQuestion? {
            if (neverQuestion(message)) return null
            val blocks = blocksOf(message).toMutableList()
            // 2.2.33: a short closing line may follow, in the question's own paragraph or under it.
            blocks.lastOrNull()?.takeIf { it.options == null && blocks.size > 1 && closes(sentencesOf(it.text)) }?.let { closing ->
                // "Reply yes to push it." under a report with no question is itself the ask.
                val above = blocks[blocks.size - 2]
                if (above.options != null || '?' in above.text || sentencesOf(closing.text).none { REPLY_WORD.containsMatchIn(it.text) }) blocks.removeAt(blocks.lastIndex)
            }
            val last = blocks.lastOrNull() ?: return null
            // The label may stand on its own line, above the question or the list of them.
            blocks.getOrNull(blocks.size - 2)?.takeIf { it.options == null && it.text.trimEnd(' ', '*', '_').endsWith(":") }?.let {
                val label = sentencesOf(it.text).lastOrNull()?.said.orEmpty()
                if (forSomeoneElse(label, last.options?.joinToString(" ") { o -> o.label } ?: last.text)) return null
            }
            if (last.options != null) {
                val lead = blocks.getOrNull(blocks.size - 2)?.takeIf { it.options == null }
                // OpenCode bullets are notes. Keep a direct question above them for a typed reply.
                if (isOpenCode(agent) && last.options.any { it.send == it.label }) {
                    val paragraph = lead?.text ?: return null
                    if (AGENT_MAIL.containsMatchIn(paragraph)) return null
                    val ask = sentencesOf(paragraph).lastOrNull() ?: return null
                    return if (ask.said.endsWith("?")) TextQuestion(message, ask.text, emptyList()) else null
                }
                // 2.2.33: a numbered list of decisions, each a question, with or without words after it.
                if (last.options.size in 2..9 && last.options.all { o -> sentencesOf(o.label).any { it.said.endsWith("?") } }) {
                    if (lead == null || AGENT_MAIL.containsMatchIn(lead.text) || !ASKS_LIST.containsMatchIn(lead.text)) return null
                    return TextQuestion(message, last.options.last().label, emptyList(), last.options.map { it.send })
                }
                val ask = lead?.let { sentencesOf(it.text).lastOrNull() } ?: return null
                // 2.2.33: "Ways forward:" over "A: ...", "B: ..."; a bullet after them without a letter is no answer.
                val ways = OPTIONS_HEAD.matches(ask.said)
                val options = last.options.filter { LETTERED.containsMatchIn(it.label) }.takeIf { ways && it.size >= 2 } ?: last.options
                if (options.size !in 2..9 || AGENT_MAIL.containsMatchIn(lead.text) || GIVEN_AWAY.containsMatchIn(ask.said) ||
                    !(ways || picks(ask.said)) || !(ask.said.endsWith("?") || ask.said.endsWith(":") || ways)) return null
                return TextQuestion(message, ask.text, options)
            }
            if (AGENT_MAIL.containsMatchIn(last.text)) return null
            val all = sentencesOf(last.text)
            val end = all.indexOfLast { it.said.endsWith("?") }
            if (end < 0 || end < all.lastIndex && !closes(all.drop(end + 1))) return replyWord(message, all)
            val asked = all.take(end + 1).takeLastWhile { it.said.endsWith("?") && !isTalk(it.said) }
            val ask = asked.lastOrNull() ?: return null
            val above = blocks.getOrNull(blocks.size - 2)?.options?.takeIf { it.size in 2..9 }
            val headBeforeColon = ask.said.substringBefore(':', "")
            val yesNoHead = ':' in ask.said && YES_NO.containsMatchIn(headBeforeColon) && !EITHER_OR.containsMatchIn(headBeforeColon)
            val yesNo = yesNoHead || (YES_NO.containsMatchIn(ask.said) || VERB_FIRST.containsMatchIn(ask.said)) && !EITHER_OR.containsMatchIn(ask.said)
            // The same question twice in one message is one question.
            val questions = (earlier(blocks.dropLast(1)) + asked.map { it.text }).distinct()
            // 2.2.33: a list above answers the question only when the words point at it, or it is numbered and they offer no "or".
            // What was done stands above "What next?", so [NEXT] does not count here.
            val listed = above != null && PICKS.containsMatchIn(ask.said) &&
                (REFERS.containsMatchIn(ask.said) || above.first().send != above.first().label && !EITHER_OR.containsMatchIn(ask.said))
            val choices = when {
                // One tap can't answer two questions.
                questions.size > 1 -> emptyList()
                yesNo -> YES_OR_NO
                listed -> above!!
                else -> eitherOr(ask)
            }
            val intro = when {
                blocks.getOrNull(blocks.size - 2)?.options == null -> blocks.getOrNull(blocks.size - 2)?.text.orEmpty()
                else -> blocks.getOrNull(blocks.size - 3)?.takeIf { it.options == null }?.text.orEmpty()
            }
            val pickedItems = if (questions.size == 1) itemsFor(message, ask.text) else emptyList()
            val tables = if (questions.size == 1) tablesOf(message) else emptyList()
            return TextQuestion(message, ask.text, choices, questions,
                recommended = if (choices == YES_OR_NO) recommendation(intro, ask.said) ?: recommendation(last.text, ask.said) else null,
                items = pickedItems, tables = tables)
        }

        /** 2.2.33: questions in their own paragraphs right before the last one, oldest first. */
        private fun earlier(before: List<Block>): List<String> {
            val found = ArrayDeque<String>()
            for (block in before.asReversed()) {
                if (block.options != null || AGENT_MAIL.containsMatchIn(block.text)) break
                val all = sentencesOf(block.text)
                if (all.size == 1 && STILL_OPEN.containsMatchIn(all[0].said)) continue
                val asked = all.takeWhile { it.said.endsWith("?") && !isTalk(it.said) }
                val rest = all.drop(asked.size)
                if (asked.isEmpty() || !(VERB_FIRST.containsMatchIn(asked[0].said) || YES_NO.containsMatchIn(asked[0].said)) ||
                    rest.size > 2 || !rest.all { CONSEQUENCE.containsMatchIn(it.said) }) break
                found.addAll(0, asked.map { it.text })
            }
            return found
        }

        /** 2.2.33: "Yes" or "No" when a sentence before the question says plainly which one the message recommends. */
        private fun recommendation(before: String, ask: String): String? = sentencesOf(before).firstNotNullOfOrNull { s ->
            val word = RECOMMENDS.find(s.said.replace("*", "").replace('’', '\''))?.groupValues?.get(1)?.lowercase() ?: return@firstNotNullOfOrNull null
            when (word) {
                "yes", "no" -> word.replaceFirstChar { it.uppercase() }
                // "I recommend approving it." answers only a question about approving.
                else -> "Yes".takeIf { Regex("\\b" + word.removeSuffix("ing") + "e?\\b", RegexOption.IGNORE_CASE).containsMatchIn(ask) }
            }
        }
        private val RECOMMENDS = Regex("""^(?:i recommend (?:saying )?|i(?:'d| would) say |my recommendation is |recommended: )(yes|no|approving|allowing|merging|pushing)(?: (?:it|this|that|(?:to|on|for) [^?.!:]{1,60}))?[.!:]?$""", RegexOption.IGNORE_CASE)

        private val NUMBER_SPAN = Regex(
            """(?<![.\d:/-])#?(\d{1,2})\s*(?:through|thru|to|[-\u2013])\s*#?(\d{1,2})(?![.\d/%-]|:(?=\d)|(?:\s*(?:dp|px|sp|ms|sec|min|hr|gb|mb|kb)\b))((?:\s*(?:,\s*(?:and\s+)?|\band\s+)#?\d{1,2}(?![.\d/%-]|:(?=\d)))*)""",
            RegexOption.IGNORE_CASE,
        )
        private val NUMBER_LIST = Regex(
            """(?<![.\d:/-])#?(\d{1,2})(?![.\d/%-]|:(?=\d))((?:\s*,\s*#?\d{1,2}(?![.\d/%-]|:(?=\d)))*\s*(?:,\s*and|\band)\s+#?(\d{1,2})(?![.\d/%-]|:(?=\d)))""",
            RegexOption.IGNORE_CASE,
        )
        private val SMALL_INT = Regex("""#?(\d{1,2})""")
        private val NUMERIC_LINE = Regex("""^\s{0,3}(?:[-*•]\s+)?\*{0,2}(\d{1,2})[.)]\*{0,2}\s+(\S.*)$""")
        private val TABLE_SEP = Regex("""^\s*\|?(?:\s*:?-{2,}:?\s*\|)+\s*:?-{2,}:?\s*\|?\s*$""")

        /** Numbers named by a closing question ("1 through 6", "1 to 3 and 5", "1, 2, and 5"), in ascending order. */
        internal fun referencedNumbers(text: String): List<Int> {
            val out = LinkedHashSet<Int>()
            for (m in NUMBER_SPAN.findAll(text)) {
                val a = m.groupValues[1].toIntOrNull() ?: continue
                val b = m.groupValues[2].toIntOrNull() ?: continue
                if (a in 1..30 && b in (a + 1)..30) {
                    for (n in a..b) out += n
                    for (extra in SMALL_INT.findAll(m.groupValues[3])) {
                        extra.groupValues[1].toIntOrNull()?.takeIf { it in 1..30 }?.let { out += it }
                    }
                }
            }
            if (out.isEmpty()) {
                for (m in NUMBER_LIST.findAll(text)) {
                    val nums = SMALL_INT.findAll(m.value).mapNotNull { it.groupValues[1].toIntOrNull() }.filter { it in 1..30 }.toList()
                    if (nums.size >= 2) out.addAll(nums)
                }
            }
            return out.sorted()
        }

        /** All numbered items in [message], outside fenced code and blockquotes. */
        private fun numberedItemsOf(message: String): List<NumberedItem> {
            val out = mutableListOf<NumberedItem>()
            var fence = false
            var inItem = false
            for (line in message.replace("\r", "").lines()) {
                val trimmed = line.trimStart()
                if (trimmed.startsWith("```")) { fence = !fence; inItem = false; continue }
                if (fence || trimmed.startsWith(">")) { inItem = false; continue }
                val m = NUMERIC_LINE.matchEntire(line)
                when {
                    m != null -> {
                        val num = m.groupValues[1].toIntOrNull() ?: continue
                        val body = m.groupValues[2].replace("**", "").replace("`", "").trim()
                        out += NumberedItem(num, body)
                        inItem = true
                    }
                    inItem && line.startsWith("  ") && line.isNotBlank() -> {
                        val last = out.last()
                        out[out.lastIndex] = last.copy(text = last.text + " " + line.replace("**", "").replace("`", "").trim())
                    }
                    else -> inItem = false
                }
            }
            return out
        }

        /** Numbered items from [message] matching the numbers named in [question]. */
        internal fun itemsFor(message: String, question: String): List<NumberedItem> {
            val refs = referencedNumbers(question)
            if (refs.isEmpty()) return emptyList()
            val byNum = LinkedHashMap<Int, NumberedItem>()
            for (item in numberedItemsOf(message)) byNum[item.number] = item
            return refs.mapNotNull { byNum[it] }
        }

        /** Markdown pipe tables in [message] outside fenced code blocks. */
        internal fun tablesOf(message: String): List<String> {
            val out = mutableListOf<String>()
            val cur = mutableListOf<String>()
            var fence = false
            fun flush() {
                if (cur.size >= 3 && cur.any { TABLE_SEP.matches(it) }) out += cur.joinToString("\n")
                cur.clear()
            }
            for (line in message.replace("\r", "").lines()) {
                val t = line.trim()
                if (t.startsWith("```")) { fence = !fence; flush(); continue }
                if (fence) continue
                if (t.startsWith("|") && t.count { it == '|' } >= 2) cur += t else flush()
            }
            flush()
            return out
        }

        /** Plain-text reply stating which numbered items are yes and which are no. */
        internal fun itemReply(items: List<NumberedItem>, ticked: Set<Int>): String {
            val yes = items.filter { it.number in ticked }.map { it.number }
            val no = items.filter { it.number !in ticked }.map { it.number }
            return when {
                yes.isEmpty() -> "No to ${formatNumbers(no)}."
                no.isEmpty() -> "Yes to ${formatNumbers(yes)}."
                else -> "Yes to ${formatNumbers(yes)}; no to ${formatNumbers(no)}."
            }
        }

        private fun formatNumbers(nums: List<Int>): String = when (nums.size) {
            0 -> ""
            1 -> nums[0].toString()
            2 -> "${nums[0]} and ${nums[1]}"
            else -> if (nums.last() - nums.first() + 1 == nums.size) "${nums.first()} through ${nums.last()}"
                else nums.dropLast(1).joinToString(", ") + ", and ${nums.last()}"
        }

        /** 2.2.33: "Reply yes to push it.": no question mark, but it waits for that word. */
        private fun replyWord(message: String, all: List<Sentence>): TextQuestion? {
            val at = all.indexOfLast { REPLY_WORD.containsMatchIn(it.text) }
            if (at < 0 || at < all.lastIndex && !closes(all.drop(at + 1))) return null
            val word = REPLY_WORD.find(all[at].text)!!.groupValues[1]
            return TextQuestion(message, all[at].text, listOf(Choice(word, word)))
        }

        /** 2.2.33: the Yes and No of one question among several, or none. */
        fun choicesFor(question: String): List<Choice> {
            val said = sentencesOf(question.replace("**", "").replace(MARK, "")).firstOrNull { it.said.endsWith("?") }?.said ?: return emptyList()
            return if ((YES_NO.containsMatchIn(said) || VERB_FIRST.containsMatchIn(said)) && !EITHER_OR.containsMatchIn(said)) YES_OR_NO else emptyList()
        }

        /** 2.2.33: one message for several answers; each names its question, and an unanswered one is left out. */
        fun reply(questions: List<String>, answers: List<String>): String = questions.indices.filter { answers.getOrNull(it)?.isNotBlank() == true }.joinToString("\n") { i ->
            val q = questions[i].replace("**", "").replace("`", "").replace(MARK, "")
            "${i + 1}. ${if (q.length <= QUOTE_MAX) q else q.take(QUOTE_MAX).trimEnd() + "…"} ${answers[i].trim()}"
        }

        private val YES_OR_NO = listOf(Choice("Yes", "Yes"), Choice("No", "No"))
        private val MARK = Regex("""^(?:\d{1,2}|[A-Ha-h])[.)]\s+""")
        private const val QUOTE_MAX = 80
        private val LETTERED = Regex("""^[A-H]:""")
        private val OPTIONS_HEAD = Regex("""^\**(?:your |the )?(?:options|choices|ways forward)\**:?\**$""", RegexOption.IGNORE_CASE)
        /** "I've given the gardener two options:" tells you what someone else is to pick. */
        private val GIVEN_AWAY = Regex("""^i(?:'ve| have|’ve)? (?:given|gave|offered|sent)\b(?! you\b)""", RegexOption.IGNORE_CASE)
        /** Words that point at a list: "which", "one of these". */
        private val REFERS = Regex("""\b(?:which|pick|choose|options?|these|those|prefer)\b""", RegexOption.IGNORE_CASE)
        private val STILL_OPEN = Regex("""\b(?:still|also) (?:open|waiting)\b|\bis open\b""", RegexOption.IGNORE_CASE)
        private val CONSEQUENCE = Regex("""^(?:that (?:means|would|takes|costs)|this (?:means|would)|it (?:would|costs|takes)|i(?:'d| would)|i recommend|if (?:yes|so|not)\b)""", RegexOption.IGNORE_CASE)
        private val REPLY_WORD = Regex("""^(?:[^.?!]{0,80}, then |(?:once|when) [^,]{1,60}, )?(?:just )?(?:reply|write|say|type|send|answer)(?: with)? ["“'*]{0,2}(yes|go|ok|approved?|resume|continue)["”'*]{0,2}(?=$|[\s.,!])""", RegexOption.IGNORE_CASE)

        /** The login names on the user's own servers: a question for one of them is the user's. */
        @Volatile internal var readers: Set<String> = emptySet()
        /** 2.3.7 (the user: "It thought this was a question for me"): "The question for Ana:" names who is asked. */
        private val FOR_NAME = Regex("""^[*_]*(?:[Tt]he |[Mm]y |[Aa] |[Oo]ne |[Aa]nother |[Oo]ur |[Oo]pen |[Ll]ast |[Nn]ext |[Ff]irst |[Ss]econd |[Oo]nly |[Mm]ain )*[Qq]uestions? (?:is )?(?:for|to) (\p{Lu}[\p{L}'’-]+)(?: \p{Lu}[\p{L}'’-]+)?[*_]*:""")
        private val NO_NAME = Regex("""^(?:You|Your|Me|The|This|That|(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day|Today|Tomorrow|Later|Now)$""")
        /** The agent asks for a decision on its own work, whatever the label says. */
        private val ASKS_LEAVE = Regex("""\b(?:should i|shall i|may i|can i|want me to|like me to)\b""", RegexOption.IGNORE_CASE)
        private fun forSomeoneElse(label: String, ask: String = label): Boolean {
            val name = FOR_NAME.find(label)?.groupValues?.get(1)?.takeUnless(NO_NAME::matches)?.lowercase() ?: return false
            return !ASKS_LEAVE.containsMatchIn(ask) && readers.none { it.startsWith(name) || it.length >= 3 && name.startsWith(it) }
        }

        private val SELF_CHECK = Regex("""^let me (?:probe|check|verify|test|inspect)(?: (?:directly|first|again))?\s*:\s*""", RegexOption.IGNORE_CASE)
        private fun isTalk(ask: String) = forSomeoneElse(ask) || RHETORICAL.matches(ask) ||
            EXPLAINS.containsMatchIn(ask) && !TO_YOU.containsMatchIn(ask) ||
            SELF_CHECK.find(ask)?.let {
                val probe = ask.substring(it.range.last + 1)
                !TO_YOU.containsMatchIn(probe) && !YES_NO.containsMatchIn(probe) && !picks(probe) &&
                    !EITHER_OR.containsMatchIn(probe) && !probe.contains(Regex("""\bwe\b""", RegexOption.IGNORE_CASE))
            } == true

        private fun closes(after: List<Sentence>) =
            after.size in 1..2 && after.sumOf { it.text.length } <= CLOSING_MAX && after.all { CLOSING.containsMatchIn(it.said.replace('’', '\'')) && !it.said.endsWith("?") && !it.said.endsWith(":") }

        /** The two answers of "Should I push now or wait?", or none when the words don't name them clearly. */
        private fun eitherOr(ask: Sentence): List<Choice> {
            val lead = EITHER_LEAD.find(ask.said)?.value ?: return emptyList()
            if (LOOSE_OR.containsMatchIn(ask.said)) return emptyList()
            val said = ask.said.drop(lead.length).trimEnd('?')
            val text = ask.text.drop(lead.length).trimEnd('?')
            val cuts = OR.findAll(said).map { it.range }.toList().let { ors ->
                when {
                    ors.size != 1 -> return emptyList()
                    // "red, green, or blue": every comma parts two answers. Any other comma belongs to one.
                    said[ors[0].first] == ',' && ',' in said.take(ors[0].first) -> COMMA.findAll(said.take(ors[0].first)).map { it.range }.toList() + ors
                    else -> ors
                }
            }
            val parts = (listOf(-1) + cuts.map { it.last }).zip(cuts.map { it.first } + said.length) { from, to -> text.substring(from + 1, to).trim().trim('*', '_', '`') }
            if (parts.size > 4 || parts.any { it.length !in 1..EITHER_MAX || NO_ANSWER.containsMatchIn(it) }) return emptyList()
            return parts.map { p -> p.replaceFirstChar { it.uppercase() }.let { Choice(it, it) } }
        }
        private val OR = Regex("""(?:,\s*|\s+)or\s+""", RegexOption.IGNORE_CASE)
        private val COMMA = Regex(""",\s+""")
        private const val EITHER_MAX = 48
        /** "Do you want it red or blue?": "it red" is no answer. */
        private val NO_ANSWER = Regex("""^(?:it|them|this|that|me|us|these|those)\b""", RegexOption.IGNORE_CASE)

        /** One sentence as written, and [said], of the same length, with quoted words blanked. */
        private class Sentence(val text: String, val said: String)

        private fun sentencesOf(paragraph: String): List<Sentence> {
            val said = QUOTED.replace(paragraph) { "\uE000".repeat(it.value.length) }.trimEnd { it !in "?.!:)" && !it.isLetterOrDigit() }.replace(ASIDE, "")
            val cuts = SENTENCE_END.findAll(said).map { it.range }.toList()
            return (listOf(-1) + cuts.map { it.last }).zip(cuts.map { it.first } + said.length) { from, to ->
                val first = (from + 1 until to).firstOrNull { said[it] !in " *_" } ?: to
                Sentence(paragraph.substring(first, to), said.substring(first, to))
            }.filter { it.said.isNotBlank() }
        }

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
                    // The rest of an option.
                    options.isNotEmpty() && line.startsWith("  ") -> options[options.lastIndex] = options.last().let { it.copy(full = it.full + " " + line.trim()) }
                    else -> { endOptions(); prose += line }
                }
            }
            endProse()
            endOptions()
            return out
        }

        /** Fill in numbered items or tables from an earlier message in the same session when a later turn repeats the question. */
        private fun enrichFromLog(q: TextQuestion, log: List<Item>, beforeIndex: Int): TextQuestion {
            val needItems = q.items.isEmpty() && referencedNumbers(q.question).isNotEmpty()
            val needTables = q.tables.isEmpty() && needItems
            if (!needItems && !needTables) return q
            var items = q.items
            var tables = q.tables
            for (i in (beforeIndex - 1) downTo 0) {
                val text = (log[i] as? TextItem)?.text ?: continue
                if (items.isEmpty()) items = itemsFor(text, q.question)
                if (tables.isEmpty() && items.isNotEmpty()) tables = tablesOf(text)
                if (items.isNotEmpty()) break
            }
            return if (items === q.items && tables === q.tables) q else q.copy(items = items, tables = tables)
        }

        /** The agent's newest message in its log, when nothing came after it (your reply, a tool call). */
        fun inLog(items: List<Item>, agent: String? = null): TextQuestion? =
            items.thisSession().dropLastWhile { it is NoteItem || it is ThinkItem }.let { log ->
                messageAt(log, log.lastIndex).takeIf(String::isNotBlank)?.let { of(it, agent) }
                    ?.let { enrichFromLog(it, log, log.lastIndex) }
                    ?.copy(forAgent = agentsOnly(items))
            }

        /** The whole message whose last text is at [end]: the texts right before it belong to it, up to one that ended a turn. */
        private fun messageAt(log: List<Item>, end: Int): String {
            var from = end + 1
            while (from > 0 && (log[from - 1] as? TextItem)?.let { from - 1 == end || !it.ends } == true) from--
            return log.subList(from, end + 1).joinToString("\n\n") { (it as TextItem).text }
        }

        private val CONTINUED = Regex("""^\s*This session is being continued from a previous conversation\b""")

        /** Other agents have written in this session, as far as [items] go, and you have not. */
        internal fun agentsOnly(items: List<Item>): Boolean = items.thisSession().let { log ->
            log.any { it is UserItem && AGENT_MAIL.containsMatchIn(it.text) } &&
                log.none(::saidByYou) &&
                log.none { it is UserItem && CONTINUED.containsMatchIn(it.text) }
        }

        /** A message you wrote: no agent's mail, no notice, no "!" command. */
        internal fun saidByYou(item: Item): Boolean = item is ImageItem && item.user ||
            item is UserItem && !item.sending && !item.text.startsWith("! ") && !BangCommands.cameByItself(item.text)

        /** [item]: the log's name for the message. [moved]: the agent has said or done something since. */
        internal class Open(val question: TextQuestion, val item: String, val moved: Boolean)

        /**
         * 2.3.0: the newest question in the log that waits for you: asked at the end of a turn, after your last message.
         * Another agent's message, a notice or more work does not answer it. [over]: the agent is at its prompt.
         */
        internal fun openInLog(items: List<Item>, over: Boolean, agent: String? = null): Open? {
            if (agentsOnly(items)) return null
            val raw = items.thisSession().let { it.drop(it.indexOfLast(::saidByYou) + 1) }
            // Thinking never splits a message; a note does.
            val log = raw.filterNot { it is ThinkItem }
            for (end in log.indices.reversed()) {
                val text = log[end] as? TextItem ?: continue
                val at = raw.indexOfFirst { it === text }
                // The border after this text: the next item that is not a note.
                val next = (at + 1..raw.lastIndex).firstOrNull { raw[it] !is NoteItem }?.let { raw[it] }
                if (!(text.ends || next is UserItem || next == null && over)) continue
                val q = of(messageAt(log, end), agent)?.let { enrichFromLog(it, log, end) } ?: continue
                if (q.waits) return Open(q, text.key, moved = next != null || !over)
            }
            return null
        }

        /** The same from the screen, for an agent with no readable log. */
        fun onScreen(screen: String, agent: String?): TextQuestion? {
            if (isOpenCode(agent) && detectOpenCodePermission(screen, stripAnsi(screen)) != null) return null
            val segs = Reflow.parse(endedMessage(screen, agent), agent == "agy", agent == "grok", agent, false).dropLastWhile { it is Seg.Footer }
            val own = segs.takeLastWhile { it is Seg.Para || it is Seg.Code || it is Seg.Gap || it is Seg.Rule }.filterNot { it is Seg.Para && it.detail } // quiet rows ("Worked for 7m")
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
                    is Seg.Gap, is Seg.Rule -> ""
                    else -> "\n```\n```\n"
                }
            }.trim().takeIf(String::isNotBlank)?.let { of(it, agent) }?.let { q ->
                val typed = stripAnsi(withoutInputBox(screen, agent)).lines().filter { SAID_BY_YOU.containsMatchIn(it) }
                val top = stripAnsi(withoutInputBox(screen, agent)).lineSequence().first().trim()
                val reminder = STILL_OPEN.containsMatchIn(q.message) || referencedNumbers(q.question).isNotEmpty()
                q.copy(forAgent = !reminder && typed.isNotEmpty() && typed.all { MAIL_BY_YOU.containsMatchIn(it) },
                    clipped = key(top).isNotEmpty() && top.take(1) !in MESSAGE_MARKS && key(paragraphOf(q)).startsWith(key(top)))
            }
        }

        /** The row under the last place the agent asks [q], or 0 when none of [rows] has it. */
        private fun lastAskRow(rows: List<String>, q: TextQuestion): Int {
            val ask = key(q.question).takeLast(40)
            val said = StringBuilder()
            var after = 0
            var yours = false
            rows.forEachIndexed { i, row ->
                // Your own message may quote the question.
                yours = SAID_BY_YOU.containsMatchIn(row) || yours && row.isNotBlank()
                if (yours) return@forEachIndexed
                val from = said.length
                said.append(key(row))
                if (said.indexOf(ask, maxOf(0, from - ask.length + 1)) >= 0) after = i + 1
            }
            return after
        }

        /** 2.3.0: whether [screen] shows a message of yours under [q], or anywhere when [q] has left the screen. */
        internal fun answeredOnScreen(screen: String, agent: String?, q: TextQuestion): Boolean {
            val rows = stripAnsi(withoutInputBox(screen, agent)).lines()
            val after = lastAskRow(rows, q)
            return rows.drop(after).any { SAID_BY_YOU.containsMatchIn(it) && !NOT_AN_ANSWER.containsMatchIn(it) }
        }

        private fun namedHead(q: TextQuestion): String {
            if (q.questions.size <= 1) {
                val ask = redactCommandText(q.question.replace("**", "").replace("`", "").replace('"', '\'')).trim()
                val shown = if (ask.length <= NAMED_MAX) ask else ask.take(NAMED_MAX).trimEnd() + "…"
                return "Answer to your question \"" + shown + "\": "
            }
            val first = redactCommandText(q.questions.first().replace("**", "").replace("`", "").replace('"', '\'')).trim()
            val shown = if (first.length <= NAMED_MAX) first else first.take(NAMED_MAX).trimEnd() + "…"
            return "Answers to your earlier questions (first: \"" + shown + "\"):\n"
        }

        /** 2.3.0: the answer to a question the agent has moved on from, which has to say what it answers. */
        internal fun named(q: TextQuestion, answer: String): String = namedHead(q) + answer
        private const val NAMED_MAX = 140

        private val MESSAGE_MARKS = setOf("●", "⏺", "•")
        private val BACKGROUND_END = Regex("""^\s*[●⏺] Background command ".*" (?:completed|failed|was stopped|was killed)\b""")
        /** Claude's row under a turn that ended ("✻ Baked for 46s · done 3:05 AM · 4 shells still running"); a running turn's has "…". */
        private val TURN_ENDED = Regex("""^\s*[✻✽✶✳✢·*] \p{Lu}\p{L}+ for (?:\d+[dhms]\s?)+(?:· .*)?$""")
        private val SAID_BY_YOU = Regex("""^\s{0,3}(?:[┃│▌]\s*)?[❯›>]\s+\S""")
        private val MAIL_BY_YOU = Regex("""^\s{0,3}(?:[┃│▌]\s*)?[❯›>]\s+\[(?:FROM|TO):""")
        /** Another agent's message, a notice, a hook message, a slash or "!" command. */
        private val NOT_AN_ANSWER = Regex("""^\s{0,3}(?:[┃│▌]\s*)?[❯›>]\s+(?:\[(?:FROM|TO|SYSTEM NOTIFICATION|budget notice)\b|HerdrDroid notice, for|Answer this first, before you go on with your work|From the user's HerdrDroid app,|Recommend only\. Never|(?:Stop|SubagentStop|SessionStart|UserPromptSubmit|PreToolUse|PostToolUse|PreCompact) hook\b|<[a-z]+-|[/!])""")
        private const val WORDS_MAX = 90
        private val SAID_AFTER = Regex("""^\s*[●⏺❯]""")

        /** 2.2.33: [screen] without what Claude draws between a finished message and its box: the turn's end row, a recap, its notices. */
        private fun endedMessage(screen: String, agent: String?): String {
            if (agent != "claude") return withoutInputBox(screen, agent)
            // 2.2.33: the end of a background command is a notice, not the agent's newest words.
            val text = withoutClaudeStatusNotices(withoutClaudeSurvey(screen)).lines().filterNot { BACKGROUND_END.containsMatchIn(stripAnsi(it)) }.joinToString("\n")
            val box = composerBoxStart(text, agent) ?: return text
            val rows = text.lines()
            val plain = rows.map { stripAnsi(it).trimEnd() }
            val end = (minOf(box, rows.size) - 1 downTo 0).firstOrNull { TURN_ENDED.matches(plain[it]) } ?: return text
            if ((end + 1 until box).any { SAID_AFTER.containsMatchIn(plain[it]) }) return text
            return (rows.take(end) + rows.drop(box)).joinToString("\n")
        }

        /** [text] as the screen and the log both have it: no spaces, link addresses or marks at the edge of a word. What is left has to be the same: "prod_backup" is not "prodbackup". */
        private fun evened(text: String): String = MARKS.replace(ESCAPED.replace(LINK.replace(text, "$1"), "$1"), "").filterNot(Char::isWhitespace)
        private val LINK = Regex("""\[([^\]]+)]\([^)\s]+\)""")
        private val ESCAPED = Regex("""\\([*_~`])""")
        private val MARKS = Regex("""(?<![\p{L}\p{N}*_~`])[*_~`]+(?=\S)|(?<=\S)[*_~`]+(?![\p{L}\p{N}*_~`])""")

        /** 2.3.5: the same answer, as far as its words go. */
        internal fun sameWords(a: String, b: String): Boolean {
            if (differentDestinations(a, b)) return false
            if (evened(a) == evened(b)) return true
            // A rendered link may print its URL after its label. Compare the full URL too.
            fun expanded(text: String) = LINK.replace(text) { it.groupValues[1] + it.value.substringAfter(']') }
            return evened(expanded(a)) == evened(expanded(b))
        }

        /**
         * Whether [now], the question at the end of a screen or a log, is [q]. The start of a long message can be above the
         * screen, so it may show fewer questions, and never more. [exact]: punctuation counts too.
         */
        internal fun asks(q: TextQuestion, now: TextQuestion, exact: Boolean): Boolean = now.questions.size <= q.questions.size &&
            (now.questions zip q.questions.takeLast(now.questions.size)).plus(now.question to q.question).all { (a, b) ->
                // A heading and the line under it are one paragraph, and only the log has the marks of the heading.
                val x = if (exact) evened(LINE_START.replace(a, "")) else key(a)
                val y = if (exact) evened(LINE_START.replace(b, "")) else key(b)
                // The same words, or the end of a long question whose start one of the two does not show.
                // For a tapped answer more words in front are a change, unless the card itself was read from a cut screen.
                x == y || exact && sameWords(LINE_START.replace(a, ""), LINE_START.replace(b, "")) ||
                    minOf(x.length, y.length) >= 40 && (y.endsWith(x) || x.endsWith(y) && (!exact || q.clipped))
            }

        /** 2.3.5: [now], from a fresh screen, still asks [q]. For a [tapped] answer it also has to be about the same thing. */
        internal fun asksStill(q: TextQuestion, now: TextQuestion, tapped: Boolean): Boolean = asks(q, now, exact = tapped) && (!tapped || sameParagraph(q, now))

        /**
         * The paragraph that asks on [now] stands in the message of [q], whole or without its start, which may be above the screen.
         * It may have more in front when the card itself was read from such a cut screen, and (2.3.24) when the agent asks the
         * very same again under a few words that name nothing harmful: "One question is still open. Would you like ...?"
         * Words in front that could do harm were not on the card, cut or not, so its tap does not go.
         * A short one ("Should I proceed?") does not say what it is about, so words in front can make it another question.
         */
        private fun sameParagraph(q: TextQuestion, now: TextQuestion): Boolean {
            if (differentDestinations(paragraphOf(q), paragraphOf(now))) return false
            val fresh = plain(paragraphOf(now), q)
            val asked = plain(paragraphOf(q), q)
            return fresh in plain(q.message, q) || fresh.endsWith(asked) &&
                (q.clipped || asked.length >= 40 && aboutOf(q) == null) && !com.billmongan.herdrdroid.couldHarm(aboutOf(now).orEmpty())
        }
        /** [text] of the message of [q], from the log or a screen, without what only one of the two draws. The log has a link as [text](address), and Codex draws the address after the text. */
        private fun plain(text: String, q: TextQuestion): String = evened(LINE_START.replace(text, "")).filterNot { it in DRAWN }
            .let { if (LINK.containsMatchIn(q.message)) ADDRESS.replace(it, "") else it }
        /** What a heading, a quote or an item of a list starts with, and the lines and brackets that only the log or only the screen has. */
        private val LINE_START = Regex("""(?m)^\s*(?:[-*+•●⏺]|#+|>+)\s+""")
        private const val DRAWN = "|│┃<>\\"
        private val ADDRESS = Regex("""\(https?://[^)]*\)""")

        // A renderer can omit addresses. When both readings show them, they must agree in order.
        private fun differentDestinations(a: String, b: String): Boolean {
            if ("(http" !in a || "(http" !in b) return false
            val first = ADDRESS.findAll(a).map { it.value }.toList()
            val second = ADDRESS.findAll(b).map { it.value }.toList()
            return first.isNotEmpty() && second.isNotEmpty() && first != second
        }

        /** 2.3.5: you wrote after the message that asks [q]. */
        internal fun answeredInLog(items: List<Item>, q: TextQuestion): Boolean =
            items.drop(items.indexOfLast { it is TextItem && asksIn(it.text, q) } + 1).any(::saidByYou)

        /** 2.3.24: [text] is the answer that names [q] in front ([named]), which is what the app sends for a card. */
        internal fun namesIt(q: TextQuestion, text: String): Boolean = text.startsWith(namedHead(q))

        /**
         * 2.3.24: [screen] shows your answer to [q], under the last place it is asked: the one that names it, or [sent],
         * the very words that are about to go, right under the question (a send that arrived and was not confirmed).
         * Any other message of yours leaves the card.
         */
        internal fun ownAnswerOnScreen(screen: String, agent: String?, q: TextQuestion, sent: List<String> = emptyList()): Boolean {
            val rows = stripAnsi(withoutInputBox(screen, agent)).lines()
            val head = lastAskRow(rows, q)
            val under = rows.drop(head)
            if (key(named(q, "")) in key(under.joinToString(""))) return true
            if (head == 0 || sent.isEmpty()) return false
            val first = under.firstOrNull { SAID_AFTER.containsMatchIn(it) || SAID_BY_YOU.containsMatchIn(it) } ?: return false
            return SAID_BY_YOU.containsMatchIn(first) && first.trimStart(' ', '┃', '│', '▌', '❯', '›', '>').trim() in sent
        }

        /** 2.3.24: you answered [q] in the log after its last asking: with the answer that names it, or [sent], what its card sent. */
        internal fun ownAnswerInLog(items: List<Item>, q: TextQuestion, sent: String? = null): Boolean {
            val named = key(named(q, ""))
            val asked = items.indexOfLast { it is TextItem && asksIn(it.text, q) }
            return items.drop(maxOf(asked, -1) + 1).any { it is UserItem && saidByYou(it) && (named in key(it.text) || sent != null && it.text.trim() == sent.trim()) }
        }

        /** 2.3.5: [now] has the paragraph of [q], or only the end of it. */
        internal fun showsPartOf(q: TextQuestion, now: TextQuestion): Boolean = evened(paragraphOf(q)).endsWith(evened(paragraphOf(now)))

        /** 2.3.5: the paragraph that asks [q], whole: what "Should I proceed?" is about stands before it. */
        internal fun paragraphOf(q: TextQuestion): String = blocksOf(q.message).lastOrNull { it.options == null && asksIn(it.text, q) }?.text ?: q.question

        /** What the paragraph of [q] says before it asks, or null: nothing, or several questions that say it themselves. */
        internal fun aboutOf(q: TextQuestion): String? = if (q.questions.size > 1) null else
            paragraphOf(q).substringBefore(q.question, "").replace("**", "").replace("`", "").trim().takeIf(String::isNotEmpty)

        internal fun sameChoices(a: TextQuestion, b: TextQuestion): Boolean = a.choices.map { evened(it.send) to evened(it.full) } == b.choices.map { evened(it.send) to evened(it.full) }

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

        internal fun has(items: List<Item>, q: TextQuestion): Boolean = items.any { it is TextItem && asksIn(it.text, q) }
        private fun asksIn(text: String, q: TextQuestion): Boolean = key(q.question).takeLast(60) in key(text)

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
internal fun PaneTextQuestion(vm: AppViewModel, paneId: String, status: Status?, items: List<Item>?, screen: String,
    waiting: com.billmongan.herdrdroid.ProseWait? = null, readScreen: suspend () -> Unit) {
    val agent = canonicalAgent(vm.pane(paneId)?.agent.orEmpty())
    // hd236 B4: herdr still names the session the pane was in before a restart, so the log's last
    // sentence belongs to a session the running process no longer writes. It is never a question.
    val staleSession = vm.liveSession(paneId)?.herdrStale == true
    val logged = remember(items, agent, staleSession) { if (staleSession) null else items?.let { TextQuestion.inLog(it, agent) } }
    val drawn = remember(items, screen, agent, status, logged) {
        when {
            items == null -> TextQuestion.onScreen(screen, agent)
            logged == null && vm.paneReadProblem == null -> TextQuestion.aheadOfLog(items, screen, agent, status)
            else -> null
        }
    }
    val q = logged ?: drawn
    val fromLog = logged != null
    val item = items?.takeIf { fromLog }?.lastOrNull { it is TextItem }?.key
    val server = vm.current?.id.orEmpty()
    // The lists take it from here, as the log has the whole message.
    LaunchedEffect(q?.message, items, status) {
        val p = vm.pane(paneId)?.takeIf { status != null }?.copy(status = status!!) ?: return@LaunchedEffect
        when {
            drawn != null -> if (p.atPrompt) vm.prose.note(server, p, drawn, null)
            items != null -> vm.prose.logged(server, p, items, vm.transcriptLogTimes, vm.hostOffsetMs())
            else -> vm.prose.read(server, p, screen)
        }
    }
    var repliedTo by rememberSaveable(server, paneId, vm.pane(paneId)?.sessionId, item) { mutableStateOf<String?>(null) }
    var settled by remember(paneId) { mutableStateOf<String?>(null) }
    LaunchedEffect(q?.message, status == Status.WORKING) {
        if (status == Status.WORKING && settled != q?.message) delay(TEXT_QUESTION_SETTLE_MS)
        settled = q?.message
    }
    // 2.3.7 (the user: "Try to avoid disappearing and re-rendering just to add the recommendation"): the words of the card shown last.
    // An agent that is asked for its recommendation starts a turn and often repeats its question at the end of it. Its card stays through both.
    var shown by remember(paneId) { mutableStateOf<String?>(null) }
    val again = q != null && TextQuestion.key(q.question) == shown
    // 2.3.24: an older question is the open card of this pane's line ([waiting]); the newest one waits behind it.
    val older = waiting != null && q != null && TextQuestion.key(waiting.question.question) != TextQuestion.key(q.question)
    val ready = q != null && !older && (q.message == settled || again)
    // 2.3.0: the agent went on, and what it asked before still waits.
    val before = if (ready) null else if (older) waiting else vm.pane(paneId)?.let { p -> vm.prose.of(server, p.copy(status = status ?: p.status)) }?.takeIf { w ->
        // Waiting on you can read a finished turn before Chat refills its log after compaction.
        // A local reply to this very message wins while the shared reader catches up.
        if (q != null) TextQuestion.key(w.question.question) == shown
        // 2.3.24 (the user: "That question card disappeared when I sent my other message"): only its own answer ends it.
        else !staleSession && !vm.prose.answeredIn(items, server, paneId, w.question)
    }
    if (vm.prose.checking(server, paneId)) return
    if (ready && (q!!.message == repliedTo || vm.prose.dismissed(server, paneId, q, item) || vm.prose.repliedTo(server, paneId, q, item) || vm.replyOnItsWay(paneId, q, items.takeIf { fromLog }))) return
    val card = (if (ready) q else before?.question) ?: return
    val kept = before ?: vm.pane(paneId)?.let { vm.prose.of(server, it) }
        ?.takeIf { it.draft.isNotBlank() && card.sameAsk(it.question) }
    val asked = TextQuestion.key(card.question) // the same from the screen and then from its log, so a half-typed reply stays
    var sending by remember(paneId, asked) { mutableStateOf(false) }
    // 2.2.33: keyed, so that a reply kept while Terminal showed never comes back under another question.
    fun reply(text: String, pick: TextQuestion.Choice?) {
        val pane = vm.pane(paneId)
        if (q != null && pane != null && !sending) {
            sending = true
            shown = null
            // Twice: a stream that applied a newer entry meanwhile fails the first read, and the second sees it.
            suspend fun anew() = vm.readScreenAnew(readScreen) || vm.readScreenAnew(readScreen)
            vm.replyToTextQuestion(pane, q, text, log = fromLog, pick = pick, questionItem = item, refresh = {
                if (fromLog) (vm.hasTranscriptReader(paneId) && (vm.readTranscript(paneId) || vm.readTranscript(paneId)))
                    // The log may be behind the screen. Where the screen can't be read, the log decides alone.
                    .also { if (it && pick != null) vm.readScreenAnew(readScreen) }
                else anew()
            }) {
                sending = false
                // 2.3.5: a tap that sent nothing leaves the card, which has what is asked now.
                if (it) repliedTo = q.message
                else if (repliedTo == q.message) repliedTo = null
                // The list's row and the waiting mark go with the card, and come back with it.
                if (it) vm.prose.answered(server, paneId, q, item, text) else if (pick != null) vm.prose.unanswered(server, paneId, q, item)
            }
        }
    }
    androidx.compose.runtime.SideEffect { if (!sending) shown = asked }
    // One call for both, so that the card on the screen and a half-typed reply in it stay the same ones.
    androidx.compose.runtime.key(asked) {
        TextQuestionCard(card, sending && before == null,
            draft = kept?.draft.orEmpty(),
            said = if (before != null) listOfNotNull(vm.prose.failed(before), before.movedOn(System.currentTimeMillis())).joinToString("\n").ifEmpty { null }
                else card.message.takeIf { items != null && !fromLog && !TextQuestion.has(vm.transcriptItems, card) },
            onDismiss = { if (before != null) vm.prose.dismiss(before) else vm.prose.dismiss(server, paneId, card, item) },
            onPick = { if (before != null) vm.prose.answer(before, it.send, it) else reply(it.send, it) },
            onSend = { if (before != null) vm.prose.answer(before, it) else reply(it, null) })
    }
}

/**
 * A message of yours is on its way to [paneId] that answers [q] by its name (2.3.24: any other leaves the card). One sent before the question was asked
 * (2.2.33) is no answer to it: a row the log never matched hid the card of every question for a quarter of an hour.
 * [items]: the log the question is in, or null when it was read from the screen.
 */
private fun AppViewModel.replyOnItsWay(paneId: String, q: TextQuestion, items: List<Item>?): Boolean {
    val asked = items?.lastOrNull { it is TextItem }?.let { transcriptLogTimes[it.key] }?.plus(hostOffsetMs())
    return pendingFor(paneId).any { (text, at) -> (asked == null || at >= asked) && TextQuestion.namesIt(q, text) }
}

/**
 * Sends [text] as an ordinary message, once a fresh read ([refresh], false when it didn't work) shows [q] still
 * unanswered on the open pane, and checks that and the app lock again up to the write. When the app can't tell, nothing
 * is sent and the reply waits in the message box it was typed beside. Text already in that box stays there either way.
 * [done] says whether the reply went to the send path.
 *
 * 2.3.5, [pick], for one tap on an answer: [answerNow] decides on the screen that the send itself reads, also after a wait.
 * When it lets nothing go, the message box gets nothing either: the card shows what is asked now, and one short line says so.
 * [done] is then told twice: true when the send began, and false once nothing went.
 */
internal fun AppViewModel.replyToTextQuestion(pane: Pane, q: TextQuestion, text: String, log: Boolean, pick: TextQuestion.Choice? = null,
    questionItem: String? = null, refresh: suspend () -> Boolean, done: (Boolean) -> Unit) {
    val server = current?.id
    val agent = canonicalAgent(pane.agent.orEmpty())
    fun here(): Boolean = !locked && current?.id == server && (screen as? Screen.Agent)?.paneId == pane.id &&
        if (log) transcriptPane == pane.id else paneTextPane == pane.id && paneReadProblem == null
    if (pick != null) {
        viewModelScope.launch {
            val read = refresh() && here()
            var no = ""
            val check = AnswerCheck(q, pick, text, all = false) { again -> if (log && (!again || readTranscript(pane.id))) transcriptItems else null }
            // What the send read, what goes over it, and which read of the open pane was the newest then.
            var seen: Triple<String, String, Long>? = null
            var changed = false
            val bound = BoundSend(pane, text, refusedNote = TEXT_QUESTION_CHANGED,
                atScreen = { screen, p ->
                    val read = lastAppliedPaneRead
                    check.over(p, screen).also { no = it.second }.first.also { if (it == null) changed = true else seen = Triple(screen, it, read) }
                },
                admitted = {
                    // The log or a newer screen may say otherwise by the time it is written.
                    here() && seen?.let { (screen, out, at) ->
                        val newer = lastAppliedPaneRead > at && paneTextPane == pane.id && paneReadProblem == null
                        val now = check.still(pane(pane.id) ?: pane, if (newer) paneText else screen, if (log) transcriptItems else null)
                        no = now.second
                        (now.first == out).also { changed = !it }
                    } != false
                },
                onDenied = {
                    if (changed) { flashNote(if (no.isEmpty() || no == ProseQuestions.CHANGED) TEXT_QUESTION_NEW else if (no == ProseQuestions.TOO_LATE) TEXT_QUESTION_LATE else "Not sent: $no."); done(false) }
                    changed
                })
            if (read) sendMessage(pane, text, bound = bound) else { bound.state.denied = true; refuseBound(bound, server) }
            done(read)
        }
        return
    }
    val visit = answerVisit
    val chat = paneVisit
    // A progress message can arrive between composing the card and tapping Send.
    val item = if (log) questionItem ?: transcriptItems.lastOrNull { it is TextItem }?.key else null
    fun present() = here() && visit == answerVisit && chat == paneVisit &&
        liveSession(pane.id)?.herdrStale != true && pane(pane.id)?.sameCardOccupant(pane) == true
    val canRetry = !pane.sessionId.isNullOrBlank() && !agent.isNullOrBlank() && AnswerLog.plainAnswer(q.message, text)
    var retried = false
    fun open(allowProgress: Boolean = retried): Boolean {
        if (!present()) return false
        if (!log) return TextQuestion.onScreen(paneText, agent)?.let(q::sameAsk) == true
        val latest = TextQuestion.inLog(transcriptItems, agent)
        if (latest != null) {
            // 2.3.24: the same question asked again, alone or under a lead-in, after an advice notice or a "!" line,
            // is the same question: only the message's name in the log changed. Another question still does not match.
            if (q.sameAsk(latest)) return true
            return !retried && transcriptItems.lastOrNull { it is TextItem }?.key == item &&
                latest.message == q.message && !latest.forAgent
        }
        if (!allowProgress) return false
        val current = TextQuestion.openInLog(transcriptItems, pane(pane.id)?.atPrompt == true, agent)
        return current != null && current.item == item && q.sameAsk(current.question)
    }
    suspend fun retry(): Boolean {
        if (retried || !canRetry || !present()) return false
        retried = true
        return refresh() && open()
    }
    if (prose.checking(server.orEmpty(), pane.id)) return
    viewModelScope.launch {
        prose.checkChat(server.orEmpty(), pane.id) {
            // A queued row can outlive its first read. Only the pre-write check can spend the second look.
            var checkedScreen = false
            val bound = BoundSend(pane, text, refusedNote = TEXT_QUESTION_CHANGED,
                admitted = { open(allowProgress = retried || !checkedScreen && canRetry) },
                atScreen = { screen, now ->
                    checkedScreen = true
                    val shown = sanitizeLivePaneText(screen)
                    val drawn = TextQuestion.onScreen(shown, agent)
                    val other = if (log && drawn?.waits != true) TextQuestion.ownAnswerOnScreen(shown, agent, q, listOf(text))
                        else drawn == null || !q.sameAsk(drawn)
                    if (other || now.status == Status.NEEDS_YOU || detectPrompt(shown, blocked = false, agent = now.agent) != null) null
                    else if (open() || retry()) text else null
                })
            val asked = refresh() && (open() || retry())
            if (asked) sendMessage(pane, text, bound = bound, delivered = { prose.received(server.orEmpty(), pane, q, item) })
            else {
                bound.state.denied = true
                refuseBound(bound, server)
            }
            done(asked)
        }
    }
}

/** Reads the open pane's screen; true once a read that began after this call is the one shown. */
private suspend fun AppViewModel.readScreenAnew(read: suspend () -> Unit): Boolean {
    val before = paneReadSequence
    read()
    return lastAppliedPaneRead > before && paneReadProblem == null
}

internal const val TEXT_QUESTION_NEW = "That question changed, so nothing was sent. The card shows what is asked now."
/** 2.3.5: in the chat itself. */
internal const val TEXT_QUESTION_LATE = "Not sent: the agent has gone on, and this answer could do harm. Write it in the message box if you still want it."
internal const val TEXT_QUESTION_CHANGED = "Not sent: the app couldn't confirm that question is still open. Your reply is in the message box."

/** 2.2.33: the question card under the message, looking like the other question cards. [said]: the message, when the chat lacks it. */
@Composable
internal fun TextQuestionCard(q: TextQuestion, sending: Boolean = false, said: String? = null, draft: String = "", onSend: (String) -> Unit, onDismiss: () -> Unit,
    onPick: (TextQuestion.Choice) -> Unit = { onSend(it.send) }) {
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Orange),
        modifier = Modifier.pressGuarded(TextQuestion.key(q.question), held = true).fillMaxWidth().padding(top = 10.dp).testTag("text-question")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { AnswerTitle() }
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("text-question-dismiss")) { Text("Dismiss") }
            }
            said?.let { androidx.compose.foundation.text.selection.SelectionContainer { Text(it, color = Palette.Ink, modifier = Modifier.testTag("text-question-said")) } }
            val advice = LocalQuestionAdvice.current?.prose(q)
            ProseAnswer(q, sending, onSend, onPick, advice, draft)
            QuestionAdviceLines(advice, q.choices.map { it.label }, q.recommended, { LocalQuestionAdvice.current?.note(q) }, card = q,
                onSend = recommendedReply(q, advice, onSend, onPick), sending = sending)
        }
    }
}

/** What one tap sends for [advice] to a question in a message: what its button sends, or the words themselves. */
private fun recommendedReply(q: TextQuestion, advice: QuestionAdvice?, onSend: (String) -> Unit, onPick: (TextQuestion.Choice) -> Unit): (() -> Unit)? {
    if (q.questions.size != 1) return null
    if (advice == null) {
        // Only a marked button can send the agent's pick. Never turn a sentence into a reply.
        if (q.clipped || q.forAgent || q.recommended != null || q.items.isNotEmpty()) return null
        val label = recommendedOf(q.choices.map { it.label }) ?: return null
        return q.choices.singleOrNull { it.label == label }?.let { c -> { onPick(c) } }
    }
    val answer = advice.answers.singleOrNull() ?: return null
    return q.choices.singleOrNull { it.label == answer }?.let { c -> { onPick(c) } } ?: { onSend(answer) }
}

/** The title of an ordinary question card. */
@Composable
private fun AnswerTitle() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = Palette.OrangeInk, modifier = Modifier.size(18.dp))
        Text("Your answer", color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** The questions, their buttons and boxes: one code for the chat's card and the Waiting on you list's. [onPick]: a tap on one of its answers; [onSend]: words typed here. */
@Composable
private fun ProseAnswer(q: TextQuestion, sending: Boolean, onSend: (String) -> Unit, onPick: (TextQuestion.Choice) -> Unit, advice: QuestionAdvice?, draft: String = "") {
    var text by rememberSaveable(TextQuestion.key(q.question), draft) { mutableStateOf(draft) }
    // Several questions have an answer each, sent as one reply.
    val several = q.questions.size > 1
    var answers by rememberSaveable(TextQuestion.key(q.questions.joinToString(""))) { mutableStateOf(List(q.questions.size) { "" }.toTypedArray()) }
    fun answer(i: Int, a: String) { answers = answers.copyOf().also { it[i] = a } }
    @Composable
    fun asked(question: String) = Text(question.replace("**", "").replace("`", ""), color = Palette.Ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (several) {
            Column(Modifier.testTag("text-question-title"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                q.questions.forEachIndexed { i, question -> key(i) {
                    asked(question)
                    TextQuestion.choicesFor(question).takeIf { it.isNotEmpty() }?.let { choices ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            choices.forEach { c -> key(c.label) {
                                val tag = Modifier.testTag("text-question-$i-${c.label.lowercase()}").semantics { selected = answers[i] == c.send }
                                if (answers[i] == c.send) Button(enabled = !sending, onClick = { answer(i, "") }, modifier = tag) { Text(c.label) }
                                else OutlinedButton(enabled = !sending, onClick = { answer(i, c.send) }, modifier = tag) { Text(c.label, color = Palette.Ink) }
                            } }
                        }
                    }
                    OutlinedTextField(value = answers[i], onValueChange = { answer(i, it) }, placeholder = { Text("Answer ${i + 1}") },
                        modifier = Modifier.fillMaxWidth().testTag("text-question-answer-$i"))
                } }
            }
            Button(enabled = answers.any { it.isNotBlank() } && !sending, onClick = { onSend(TextQuestion.reply(q.questions, answers.toList())) },
                modifier = Modifier.testTag("text-question-send")) { Text("Send answers") }
        } else {
            q.tables.forEachIndexed { i, table ->
                Surface(shape = RoundedCornerShape(10.dp), color = Palette.Ground, border = BorderStroke(1.dp, Palette.Line), modifier = Modifier.fillMaxWidth().testTag("text-question-table-$i")) {
                    Text(
                        table,
                        color = Palette.Ink,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                    )
                }
            }
            Box(Modifier.testTag("text-question-title")) { asked(q.question) }
            if (q.items.isNotEmpty()) {
                var ticked by rememberSaveable(TextQuestion.key(q.question)) { mutableStateOf(intArrayOf()) }
                Column(Modifier.fillMaxWidth().testTag("text-question-items"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    q.items.forEach { item ->
                        key(item.number) {
                            val checked = item.number in ticked
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !sending) {
                                        ticked = if (checked) ticked.filterNot { it == item.number }.toIntArray()
                                            else (ticked.toSet() + item.number).toIntArray()
                                    }
                                    .testTag("text-question-item-${item.number}"),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !sending,
                                    onCheckedChange = { on ->
                                        ticked = if (on) (ticked.toSet() + item.number).toIntArray()
                                            else ticked.filterNot { it == item.number }.toIntArray()
                                    },
                                    modifier = Modifier.testTag("text-question-item-box-${item.number}"),
                                )
                                Text(
                                    "${item.number}. ${item.text}",
                                    color = Palette.Ink,
                                    fontSize = 13.5.sp,
                                    modifier = Modifier.weight(1f).padding(top = 10.dp),
                                )
                            }
                        }
                    }
                    Button(
                        enabled = ticked.isNotEmpty() && !sending,
                        onClick = { onSend(TextQuestion.itemReply(q.items, ticked.toSet())) },
                        modifier = Modifier.testTag("text-question-send-items"),
                    ) { Text("Send selection") }
                }
            }
            q.choices.forEachIndexed { i, c ->
                OutlinedButton(enabled = !sending, onClick = { onPick(c) }, modifier = Modifier.fillMaxWidth().testTag("text-question-choice-$i")
                    .adviceMark(advice, c.label, RoundedCornerShape(50))) {
                    Column(Modifier.fillMaxWidth()) {
                        val source = LocalQuestionAdvice.current != null
                        val option = if (source) c.label.withoutRecommendation() else c.label
                        AdviceLabeled(advice.marks(c.label), c.label == q.recommended || option != c.label) {
                            Text(if (!source && c.label == q.recommended) "$option (recommended)" else option, color = Palette.Ink)
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, placeholder = { Text("Type an answer") },
                    modifier = Modifier.weight(1f).testTag("text-question-text"))
                Button(enabled = text.isNotBlank() && !sending, onClick = { val t = text.trim(); text = ""; onSend(t) },
                    modifier = Modifier.testTag("text-question-send")) { Text("Send") }
            }
        }
    }
}

/** An agent's row in a list: done, and its message asks you something. Orange like a menu question, never red. */
@Composable
internal fun ProseLine(line: String) {
    Text(line, color = Palette.OrangeInk, fontSize = 12.5.sp, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.testTag("prose-line"))
}

/** The question in "Waiting on you", answered in place. [failed]: why the last answer did not go. */
@Composable
internal fun ProseCard(w: com.billmongan.herdrdroid.ProseWait, now: Long, onOpen: () -> Unit, onDismiss: () -> Unit,
    onSend: (String) -> Unit, failed: String? = null, onPick: (TextQuestion.Choice) -> Unit = { onSend(it.send) }) {
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).sameCardTaps(w.key).testTag("prose-card")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WaitingHead(w.pane.tabName, w.serverLabel, w.since, now, onOpen)
            AnswerTitle()
            // 2.3.5: it stays once it was there. With an agent that starts and stops, it moved the cards each time.
            var went by rememberSaveable(w.mark) { mutableStateOf(false) }
            if (w.moved && !went) went = true
            w.copy(moved = went).movedOn(now)?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("prose-moved")) }
            failed?.let { androidx.compose.foundation.text.selection.SelectionContainer { Text(it, color = Palette.OrangeInk, fontSize = 12.5.sp, modifier = Modifier.testTag("prose-failed")) } }
            val advice = LocalQuestionAdvice.current?.prose(w.question)
            // 2.3.5: "Should I proceed?" says nothing without the words before it.
            TextQuestion.aboutOf(w.question)?.let { Text(it, color = Palette.Ink, fontSize = 13.5.sp, modifier = Modifier.testTag("prose-about")) }
            androidx.compose.runtime.key(TextQuestion.key(w.question.question)) { ProseAnswer(w.question, false, onSend, onPick, advice, w.draft) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpen, modifier = Modifier.testTag("prose-open")) { Text("Open chat") }
                OutlinedButton(onClick = onDismiss, modifier = Modifier.testTag("prose-dismiss")) { Text("Dismiss") }
            }
            QuestionAdviceLines(advice, w.question.choices.map { it.label }, w.question.recommended, { LocalQuestionAdvice.current?.note(w.question) }, card = w.question,
                onSend = recommendedReply(w.question, advice, onSend, onPick))
        }
    }
}
