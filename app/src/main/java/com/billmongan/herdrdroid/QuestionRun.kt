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
