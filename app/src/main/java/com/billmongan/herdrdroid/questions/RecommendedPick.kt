package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.menuKeys

/** The single choice a card marks recommended, or null when there is not exactly one. */
internal data class ApprovalChoices(val allow: Choice?, val deny: Choice?)

/**
 * The choice whose label contains "(Recommended)" (case-insensitive). Null when none is marked or
 * more than one is.
 */
internal fun recommendedChoice(prompt: Prompt): Choice? {
    val hits = prompt.choices.filter { it.label.contains("(Recommended)", ignoreCase = true) }
    return if (hits.size == 1) hits.single() else null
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
