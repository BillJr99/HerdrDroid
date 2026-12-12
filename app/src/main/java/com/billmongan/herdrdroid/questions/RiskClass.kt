package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Prompt

/** How much a card's answer changes: LOW for a look, HIGH for a remove, push, payment or a rule. */
internal enum class Risk { LOW, HIGH }

private val HIGH_RISK = Regex(
    """\b(rm|remove|delete|del|push|force|sudo|drop|transfer|pay|purchase|policy|permission)\b""",
    RegexOption.IGNORE_CASE,
)

/** HIGH when any command or choice label names a remove/delete command, push, force, sudo, drop, transfer, pay, purchase, policy or permission rule. */
internal fun riskOf(prompt: Prompt): Risk {
    val text = prompt.question + " " + prompt.choices.joinToString(" ") { it.label }
    return if (HIGH_RISK.containsMatchIn(text)) Risk.HIGH else Risk.LOW
}
