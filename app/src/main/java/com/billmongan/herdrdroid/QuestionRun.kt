package com.billmongan.herdrdroid

import androidx.compose.runtime.*
import com.billmongan.herdrdroid.herdr.*

/** The log supplies words only. Never construct a key from the option number in the log. */
internal fun StructuredStep.liveChoices(p: Prompt): List<Choice>? {
    if (p.multi != multi || claudeAnswerText(p.question) != claudeAnswerText(question) ||
        p.clipped || p.terminalReview || p.readingQuestion || p.logChecking) return null
    val rows = p.choices.filterNot { it == p.claudeCheckboxAction || it.keys == "esc" || isTypedAnswerChoice(it.label) }
    val names = rows.map { claudeAnswerText(it.label.replace(Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+"""), "")) }
    return rows.takeIf { names == options.map { o -> claudeAnswerText(o.label) } && names.distinct().size == names.size }
}

/** One record per pane. Only a user tap starts a visit. */
internal class QuestionRun {
    var visits by mutableStateOf(emptyList<Int>())
    var origin = -1
    var expected: StructuredQuestion? = null
    var binding: List<Any?>? = null
    var moving by mutableStateOf(false)
    var notice by mutableStateOf("")

    fun visit(index: Int, at: Int, ask: StructuredQuestion?, identity: List<Any?>) {
        if (visits.isEmpty()) {
            origin = at
            expected = ask
            binding = identity
            notice = ""
        }
        if (visits.lastOrNull() != index) visits = visits + index
    }

    fun stop() {
        notice = "The question or connection changed. Check the live question."
        visits = emptyList()
        moving = false
    }
}

internal data class AnswerVisit(val at: Int, val to: Int, val answer: List<String>? = null,
                               val typed: Boolean = false, val submit: Boolean = false)

/** Only the head may be in flight. The displayed index can be several visits ahead. */
internal class AnswerPlan(val ask: StructuredQuestion, val binding: List<Any?>, at: Int) {
    var drawn by mutableIntStateOf(at)
    var remote = at
    var queue by mutableStateOf(emptyList<AnswerVisit>())
    var sent by mutableStateOf<AnswerVisit?>(null)
    var answers by mutableStateOf(emptyMap<Int, List<String>>())
    var confirmed by mutableStateOf(emptyMap<Int, List<String>>())
    var returned by mutableStateOf("")
    private var advanced: Long? = null

    fun accepts(at: Int, live: StructuredQuestion?, id: List<Any?>) =
        at == remote && ask == live && binding == id && returned.isEmpty()

    fun go(to: Int, now: Long) {
        if (advanced?.let { now - it in 0..50 && to > drawn } == true || to == drawn) return
        queue = queue + AnswerVisit(drawn, to)
        drawn = to
    }

    fun choose(index: Int, row: Int, now: Long) {
        val label = ask.steps[index].options[row].label
        val answer = listOf(label)
        if (answers[index] == answer) return
        answers = answers + (index to answer)
        val last = queue.lastOrNull()
        if (last?.at == index && last !== sent && last.answer != null) queue = queue.dropLast(1)
        else if (drawn != index) queue = queue + AnswerVisit(drawn, index)
        drawn = index + 1
        queue = queue + AnswerVisit(index, drawn, answer)
        advanced = now
    }

    fun start(): AnswerVisit? {
        if (sent != null || returned.isNotEmpty()) return null
        return queue.firstOrNull()?.also { sent = it }
    }

    fun confirm(op: AnswerVisit) {
        check(sent === op)
        remote = op.to
        op.answer?.let { confirmed = confirmed + (op.at to it) }
        queue = queue.drop(1)
        sent = null
    }

    fun fail(reason: String) {
        returned = reason
        sent = null
        queue = emptyList()
        drawn = remote
    }
}
