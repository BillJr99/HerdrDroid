package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.menuKeys

/** The single choice a card marks recommended, or null when there is not exactly one. */
internal data class ApprovalChoices(val allow: Choice?, val deny: Choice?)

/**
 * The choice whose label contains "(Recommended)" (case-insensitive), when the row the agent's own
 * UI highlights is that choice. Null when none is marked, more than one is, or the marked row is not
 * the highlighted one. With no highlight, only an app-owned card is trusted: a marker in a parsed
 * question's option label is model-authored text, and a parser's proven frame says nothing about the
 * trustworthiness of that label (hd2218 L5). This is the shared picker's rule too: a parsed prompt whose
 * highlight was not captured gets no pick here at all, so take-all and a timed default fall through.
 */
internal fun recommendedChoice(prompt: Prompt): Choice? {
    val hits = prompt.choices.filter { it.label.contains("(Recommended)", ignoreCase = true) }
    val hit = if (hits.size == 1) hits.single() else return null
    if (prompt.selected != null) return hit.takeIf { prompt.selected == hit.keys }
    return hit.takeIf { prompt.appOwned }
}

/**
 * hd2218 L5: the notification's Recommended one-tap button. The marker is model-authored text, so
 * only an app-owned card ([Prompt.appOwned]) earns it; a parsed agent prompt never does, whatever
 * its flags or highlight, so a new parser flag cannot silently earn the button.
 */
internal fun notificationRecommendedChoice(prompt: Prompt): Choice? =
    if (prompt.appOwned) recommendedChoice(prompt) else null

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
