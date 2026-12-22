package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Prompt

/** How much a card's answer changes: LOW for a look, HIGH for a remove, push, payment or a rule. */
internal enum class Risk { LOW, HIGH }

private val HIGH_RISK = Regex(
    """\b(rm|remove|delete|del|push|force|sudo|drop|transfer|pay|purchase|policy|permission)\b""",
    RegexOption.IGNORE_CASE,
)

/** HIGH when any command, choice label or laid-out block names a remove/delete command, push, force, sudo, drop, transfer, pay, purchase, policy or permission rule. */
internal fun riskOf(prompt: Prompt): Risk {
    val blocks = prompt.parts?.blocks?.joinToString("\n") { it.text } ?: ""
    val text = prompt.question + " " + blocks + " " + prompt.choices.joinToString(" ") { it.label }
    return if (highRisk(text)) Risk.HIGH else Risk.LOW
}

/** The same words in any text, for a request that is no card. */
internal fun highRisk(text: String): Boolean = HIGH_RISK.containsMatchIn(text)
