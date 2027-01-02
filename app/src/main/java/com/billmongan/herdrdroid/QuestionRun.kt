package com.billmongan.herdrdroid

import androidx.compose.runtime.*
import com.billmongan.herdrdroid.herdr.*

/** The log supplies words only. Never construct a key from the option number in the log. */
internal fun StructuredStep.liveChoices(p: Prompt): List<Choice>? {
    if (p.multi != multi || claudeAnswerText(p.question) != claudeAnswerText(question) ||
        p.clipped || p.terminalReview || p.readingQuestion || p.logChecking) return null
    val rows = p.choices.filterNot { it == p.claudeCheckboxAction || it.keys == "esc" || isTypedAnswerChoice(it.label) }
    val names = rows.map { claudeAnswerText(it.label.replace(Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+"""), "")) }
    val labels = options.map { claudeAnswerText(it.label) }
    if (names.size != labels.size || labels.distinct().size != labels.size) return null
    // A revisited single choice gets one extra tick. A tick in the logged label is literal.
    val changed = names.indices.filter { names[it] != labels[it] }
    if (changed.isEmpty()) return rows
    val i = changed.singleOrNull() ?: return null
    return rows.takeIf { !multi && names[i] == labels[i] + " ✔" }
}

/** One record per pane. Only a user tap starts a visit. */
internal class QuestionRun {
    var plan by mutableStateOf<AnswerPlan?>(null)
    var saved by mutableStateOf("")
    var driving by mutableStateOf(false)
    val owns get() = driving || plan?.queue?.isNotEmpty() == true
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
        notice = "Could not verify the next step. Check the pane."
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
        val last = queue.lastOrNull()
        queue = if (last != null && last !== sent && last.at == drawn && last.to == drawn &&
            last.answer != null && to == drawn + 1) queue.dropLast(1) + last.copy(to = to)
            else queue + AnswerVisit(drawn, to)
        drawn = to
    }

    fun choose(index: Int, row: Int, now: Long) {
        val label = ask.steps[index].options[row].label
        val answer = listOf(label)
        if (answers[index] == answer && (confirmed[index] == answer || queue.any { it.at == index && it.answer == answer })) {
            // A deliberate return to this tab can advance without sending the choice twice.
            if (drawn == index) {
                advanced = null
                go(index + 1, now)
                advanced = now
            }
            return
        }
        typed = typed - index
        answers = answers + (index to answer)
        val last = queue.lastOrNull()
        if (last?.at == index && last !== sent && last.answer != null) queue = queue.dropLast(1)
        else if (drawn != index) queue = queue + AnswerVisit(drawn, index)
        drawn = index + 1
        queue = queue + AnswerVisit(index, drawn, answer)
        advanced = now
    }

    val submitting get() = queue.any { it.submit }
    var finished by mutableStateOf(false)
    var typed = emptySet<Int>()

    fun checks(index: Int, selected: List<String>) {
        val last = queue.lastOrNull()
        if (last != null && last !== sent && last.at == index && last.to == index) queue = queue.dropLast(1)
        typed = typed - index
        answers = answers + (index to selected)
        queue = queue + AnswerVisit(index, index, selected)
    }

    fun type(index: Int, text: String) {
        if (text.isBlank() || index != drawn) return
        typed = typed + index
        answers = answers + (index to listOf(text))
        drawn++
        queue = queue + AnswerVisit(index, drawn, listOf(text), typed = true)
    }

    /** Reconcile only visible ticks. An unconfirmed answer stays in answers until the user edits it. */
    fun syncChecks(p: Prompt) {
        val step = ask.steps.getOrNull(remote)?.takeIf { it.multi } ?: return
        val ticks = step.visibleTicks(p) ?: return
        if (ticks.size != step.options.size) return
        val selected = step.options.mapIndexedNotNull { i, option -> option.label.takeIf { ticks[i+1] == true } }
        confirmed = confirmed + (remote to selected)
    }

    fun restore(index: Int): Boolean {
        if (returned.isEmpty()) return false
        if (index == ask.steps.size && ask.steps.indices.all { !answers[it].isNullOrEmpty() }) {
            // Recheck the review without pressing a key. Only submit() may enqueue Enter.
            remote = index
            drawn = index
            returned = ""
            confirmed = emptyMap()
            queue = listOf(AnswerVisit(index, index))
            return true
        }
        if (index !in ask.steps.indices) return false
        val answer = answers[index] ?: return false
        remote = index
        drawn = if (ask.steps[index].multi && index !in typed) index else index + 1
        returned = ""
        queue = listOf(AnswerVisit(index, drawn, answer, typed = index in typed))
        return true
    }

    fun submit() {
        if (!submitting && !finished && drawn == ask.steps.size && ask.steps.indices.all { !answers[it].isNullOrEmpty() })
            queue = queue + AnswerVisit(drawn, drawn, submit = true)
    }

    fun words() = answers.toSortedMap().entries.joinToString("\n") { (i, values) ->
        ask.steps[i].question + " " + values.joinToString(", ")
    }

    fun start(): AnswerVisit? {
        if (sent != null || returned.isNotEmpty()) return null
        return queue.firstOrNull()?.also { sent = it }
    }

    fun confirm(op: AnswerVisit) {
        check(sent === op)
        if (op.submit) finished = true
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

/** Hidden rows have no known value. Never infer an unchecked box from missing text. */
internal fun StructuredStep.visibleTicks(p: Prompt): Map<Int, Boolean>? {
    val rows = liveChoices(p) ?: return null
    val visible = p.tickState().ticks
    return rows.mapIndexedNotNull { i, row -> visible[row.keys]?.let { i + 1 to it } }.toMap()
}

internal fun StructuredStep.changes(before: List<String>, wanted: List<String>) =
    options.mapIndexedNotNull { i, option ->
        val checked = option.label in wanted
        if (checked == (option.label in before)) null else i + 1 to checked
    }.toMap()
