package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.menuKeys

/** The allow and deny answers of an alert, as [approvalChoices] picks them: [allow] and [deny], each null when there is none. */
internal data class ApprovalChoices(val allow: Choice?, val deny: Choice?)

/**
 * The shared picker's recommended choice (take-all and a timed default): the one choice whose label contains
 * "(Recommended)" (case-insensitive), or null when none or more than one does. The marker alone is model-authored
 * text, so it needs a second, trusted signal:
 * - When the agent's own UI highlight was captured ([Prompt.selected]), the marked choice must be the highlighted
 *   row. This holds for a parsed agent prompt too: the highlight comes from the terminal, not from the label.
 *   A highlight the parser only assumed ([Prompt.selectedAssumed]) was not captured and counts as none.
 * - When no highlight was captured, only an app-owned card ([Prompt.appOwned]) is trusted. A parsed prompt gets no
 *   pick, whatever its parser proved about the frame (hd2218 L5), so take-all and a timed default fall through.
 * The notification's one-tap button is stricter: see [notificationRecommendedChoice].
 */
internal fun recommendedChoice(prompt: Prompt): Choice? {
    val hits = prompt.choices.filter { it.label.contains("(Recommended)", ignoreCase = true) }
    val hit = if (hits.size == 1) hits.single() else return null
    if (prompt.selected != null && !prompt.selectedAssumed) return hit.takeIf { prompt.selected == hit.keys }
    return hit.takeIf { prompt.appOwned }
}

/**
 * 2.2.33: the one of [choices] to mark on a form that the app draws from a plain list and sends only with its own button.
 * It is the app's own card, so [recommendedChoice] needs no highlight.
 */
internal fun recommendedOf(choices: List<String>): String? =
    recommendedChoice(Prompt("", choices.map { Choice(it, it, false) }, appOwned = true))?.label

/**
 * hd2218 L5: the notification's Recommended one-tap button, which can be tapped from the lock screen. Only an
 * app-owned card ([Prompt.appOwned]) earns it; a parsed agent prompt never does, even with a captured highlight
 * that [recommendedChoice] would accept, so a new parser flag cannot silently earn the button. An app-owned card
 * must then pass [recommendedChoice] as well: one marked choice, matching the highlight when there is one.
 */
internal fun notificationRecommendedChoice(prompt: Prompt): Choice? =
    if (prompt.appOwned) recommendedChoice(prompt) else null

/**
 * The answers an alert offers: [allow] is the first choice whose label starts with "Yes" or
 * "Allow", [deny] the first whose label is exactly "Esc", "No" or "Deny" (case-insensitive),
 * or a choice [menuKeys] says answers with esc ("No, and tell Codex what to do differently
 * (esc)"). A label like "No, cancel" is a normal option, not a deny, so the alert does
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
