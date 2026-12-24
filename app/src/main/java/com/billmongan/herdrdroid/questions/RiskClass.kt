package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Prompt

/** How much a card's answer changes: LOW for a look, HIGH for a remove, push, payment or a rule. */
internal enum class Risk { LOW, HIGH }

private val HIGH_RISK = Regex(
    """\b(rm|remove|delete|del|push|force|sudo|drop|transfer|pay|purchase|policy|permission|shutdown|reboot|mkfs|dd|chmod|chown|kill|pkill|scp|ssh|nc|format(?=\s+[a-z]:))\b""",
    RegexOption.IGNORE_CASE,
)

private val DOWNLOAD_TO_SHELL = Regex("""\b(?:curl|wget)\b[^|\n]*\|\s*(?:ba)?sh\b""", RegexOption.IGNORE_CASE)

/** Check the question, all choices and any command blocks before offering a timed answer. */
internal fun riskOf(prompt: Prompt): Risk {
    val blocks = prompt.parts?.blocks?.joinToString("\n") { it.text } ?: ""
    val text = prompt.question + " " + blocks + " " + prompt.choices.joinToString(" ") { listOfNotNull(it.label, it.description).joinToString(" ") }
    return if (highRisk(text)) Risk.HIGH else Risk.LOW
}

/** The same words in any text, for a request that is no card. */
internal fun highRisk(text: String): Boolean = HIGH_RISK.containsMatchIn(text) || DOWNLOAD_TO_SHELL.containsMatchIn(text)
