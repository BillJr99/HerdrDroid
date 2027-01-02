package com.billmongan.herdrdroid.herdr

/**
 * Compare the live Submit page with the answers confirmed for this call, in question order.
 * The caller binds the session and call, then guards the key against this same viewport.
 * Claude's newer layout shows just the tab titles. Older layouts show titles or question text.
 */
internal fun claudeReviewMatches(review: Prompt, ask: StructuredQuestion, answers: Map<Int, List<String>>): Boolean {
    if (!ask.open || ask.steps.isEmpty() || answers.keys != ask.steps.indices.toSet()) return false
    if (!review.claudeAsk || review.terminalReview || review.clipped || review.readingQuestion ||
        review.historyReviewOnly || review.topOffScreen || review.recoveredClaudeAsk || review.logChecking ||
        review.approvalIdentity.isNullOrBlank() || hasUnansweredSubmitQuestions(review)) return false
    if (review.choices.map { it.label } != listOf("Submit answers", "Cancel") || review.selected != "1") return false
    val parts = review.shownParts()
    val tabs = parts.tabs
    if (tabs.size != ask.steps.size + 1 || tabs.singleOrNull { it.current }?.submit != true ||
        !tabs.last().submit || tabs.dropLast(1).any { it.submit || !it.done }) return false
    val titles = tabs.dropLast(1).map { it.title }
    if (titles != ask.steps.map { it.header } || titles.distinct().size != titles.size) return false

    val rows = claudeReviewAnswers(review) ?: return false
    if (rows.size != titles.size) return false
    val plain = review.approvalIdentity.trimStart().startsWith("Ask  ")
    if (plain && parts.details.size != rows.size) return false
    return ask.steps.indices.all { i ->
        val step = ask.steps[i]
        val picks = answers.getValue(i)
        if (picks.isEmpty() || picks.any { it.isBlank() || it == CLAUDE_NOT_ANSWERED || it != claudeAnswerText(it) } ||
            picks.distinct().size != picks.size || !step.multi && picks.size > 1) return false
        val answer = picks.joinToString(", ")
        if (step.multi && !step.unambiguousReview(picks, answer)) return false
        if (plain) parts.details[i] == "${titles[i]}: $answer"
        else rows[i] == "${titles[i]} → $answer" || rows[i] == "${claudeAnswerText(step.question)} → $answer"
    }
}

/** A label containing a comma can look exactly like two checked boxes. Count interpretations up to two. */
private fun StructuredStep.unambiguousReview(picks: List<String>, answer: String): Boolean {
    val labels = options.map { it.label }
    if (labels.distinct().size != labels.size) return false
    val target = "$answer, "
    val ways = mutableMapOf(0 to 1)
    for (label in labels) {
        val part = "$label, "
        for ((at, count) in ways.toMap()) {
            if (target.startsWith(part, at)) {
                val end = at + part.length
                ways[end] = minOf(2, ways.getOrDefault(end, 0) + count)
            }
        }
    }
    val matches = ways[target.length] ?: 0
    return if (picks.all { it in labels }) matches == 1 && labels.filter { it in picks } == picks
    else matches == 0 && picks.size == 1
}
