package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt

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
 * The answers a swipe sends: [allow] is the first choice whose label starts with "Yes" or "Allow",
 * [deny] the first that starts with "Esc", "No" or "Deny". Null when there is no such choice, so
 * the swipe does nothing and the entry's note says why.
 */
internal fun approvalChoices(prompt: Prompt): ApprovalChoices {
    val allow = prompt.choices.firstOrNull {
        it.label.startsWith("Yes", ignoreCase = true) || it.label.startsWith("Allow", ignoreCase = true)
    }
    val deny = prompt.choices.firstOrNull {
        it.label.startsWith("Esc", ignoreCase = true) ||
            it.label.startsWith("No", ignoreCase = true) ||
            it.label.startsWith("Deny", ignoreCase = true)
    }
    return ApprovalChoices(allow, deny)
}
