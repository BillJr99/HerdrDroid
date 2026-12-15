package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.menuKeys

/** The single choice a card marks recommended, or null when there is not exactly one. */
internal data class ApprovalChoices(val allow: Choice?, val deny: Choice?)

/** A prompt whose option labels the model authored, so a "(Recommended)" marker there is not trusted. */
private fun isModelAuthoredQuestion(prompt: Prompt): Boolean =
    prompt.claudeAsk || prompt.recoveredClaudeAsk || prompt.recoveredClippedApproval ||
        prompt.codexQuestion || prompt.codexQueued ||
        prompt.copilotAsk || prompt.grokAsk ||
        prompt.ompAsk != null || prompt.ompForm != null ||
        prompt.openCodeQuestionFrame != null || prompt.openCodeForm ||
        prompt.hermesClarify || prompt.hermesTelegram

/**
 * The choice whose label contains "(Recommended)" (case-insensitive), when a trusted source marks
 * it. Null when none is marked, more than one is, or the prompt is a model-authored question: the
 * marker is the model's own text, so it cannot earn the Recommended one-tap button even when the
 * agent's UI highlights that row. An app-owned card (no parser flag) keeps the marker on its
 * highlighted row.
 *
 * hd2218 L5: only a trusted source earns the button. A model-authored question prompt is never
 * trusted; the app's own cards are separate from this scan.
 */
internal fun recommendedChoice(prompt: Prompt): Choice? {
    val hits = prompt.choices.filter { it.label.contains("(Recommended)", ignoreCase = true) }
    val hit = if (hits.size == 1) hits.single() else return null
    if (isModelAuthoredQuestion(prompt)) return null
    if (prompt.selected != null) return hit.takeIf { prompt.selected == hit.keys }
    return hit
}

/**
 * The answers a swipe sends: [allow] is the first choice whose label starts with "Yes" or
 * "Allow", [deny] the first whose label is exactly "Esc", "No" or "Deny" (case-insensitive),
 * or a choice [menuKeys] says answers with esc ("No, and tell Codex what to do differently
 * (esc)"). A label like "No, cancel" is a normal option, not a deny, so the swipe does
 * nothing when there is no deny row; null when there is no such choice.
 */
internal fun approvalChoices(prompt: Prompt): ApprovalChoices {
    val allow = prompt.choices.firstOrNull {
        it.label.startsWith("Yes", ignoreCase = true) || it.label.startsWith("Allow", ignoreCase = true)
    }
    val denyLabels = setOf("esc", "no", "deny")
    val deny = prompt.choices.firstOrNull {
        it.label.lowercase() in denyLabels || menuKeys(prompt, it)?.contains("esc") == true
    }
    return ApprovalChoices(allow, deny)
}
