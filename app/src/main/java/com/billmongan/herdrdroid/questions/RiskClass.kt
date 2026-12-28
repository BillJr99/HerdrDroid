package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Prompt

/** How much a card's answer changes: LOW for a look, HIGH for a remove, push, payment or a rule. */
internal enum class Risk { LOW, HIGH }

private val HIGH_RISK = Regex(
    """\b(rm|remove|delete|del|push|force|sudo|drop|transfer|pay|purchase|policy|permission|shutdown|reboot|mkfs|dd|chmod|chown|kill|pkill|killall|shred|truncate|unlink|scp|ssh|nc|format(?=\s+[a-z]:))\b""",
    RegexOption.IGNORE_CASE,
)

/** A program that runs what it is given, also with a path, env or a version: `| env python3.12 -`. */
private const val INTERPRETER = """(?:sudo\s+|env\s+(?:\S+=\S*\s+)*)?(?:[\w./~-]*/)?(?:env\s+)?(?:(?:ba|z|da|fi|k)?sh|python[\d.]*|perl|node|ruby|php)\b"""

/** What changes or takes away work without one of the words above. A dry run (`git clean -n`) is a look. */
private val HIGH_RISK_COMMANDS = listOf(
    """\bgit\b[^\n;&|]*?\sclean\b(?![^\n;&|]*\s(?:-[a-z]*n[a-z]*\b|--dry-run))""",
    """\bgit\b[^\n;&|]*?\sreset\b[^\n;&|]*--hard\b""",
    """\bgit\b[^\n;&|]*?\scheckout\b[^\n;&|]*?\s(?:--|\.)(?=\s|$)""",
    """\bgit\b[^\n;&|]*?\srestore\s+[-.\w/~*"']""",
    """\bsystemctl\b[^\n;&|]*?\s(?:stop|disable|mask)\b""",
    """\bdocker\b[^\n;&|]*?\sprune\b""",
    """\b(?:curl|wget)\b[^\n;]*\|\s*$INTERPRETER""",
    """$INTERPRETER[^\n;|]*(?:<\(|\$\(|`)\s*(?:curl|wget)\b""",
    """>\s*/dev/(?:sd|hd|vd|xvd|nvme|mmcblk|disk)\w*""",
).map { Regex(it, RegexOption.IGNORE_CASE) }

/** Check the question, all choices and any command blocks before offering a timed answer. */
internal fun riskOf(prompt: Prompt): Risk {
    val blocks = prompt.parts?.blocks?.joinToString("\n") { it.text } ?: ""
    val text = prompt.question + " " + blocks + " " + prompt.choices.joinToString(" ") { listOfNotNull(it.label, it.description).joinToString(" ") }
    return if (highRisk(text)) Risk.HIGH else Risk.LOW
}

/** The same words in any text, for a request that is no card. */
internal fun highRisk(text: String): Boolean = HIGH_RISK.containsMatchIn(text) || HIGH_RISK_COMMANDS.any { it.containsMatchIn(text) }
