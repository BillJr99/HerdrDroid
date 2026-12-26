package com.billmongan.herdrdroid.herdr

/**
 * hd236: the four-option box whose command stays cut even after Show full command. A real card
 * with the text Hermes shows, Deny and Allow once; the two standing approvals stay withheld
 * with the reason on the card. Allow once asks once more on the card's confirmation.
 */
internal fun hermesCutApprovalCard(
    body: List<String>,
    shownCommand: List<String>,
    optionRows: List<MatchResult>,
    focus: MatchResult,
    truncated: Int,
): Prompt {
    val heading = body.first().trim()
    val deny = optionRows.single { it.groupValues[3].trim() == "Deny" }
    val once = optionRows.single { it.groupValues[3].trim() == "Allow once" }
    val blocks = listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.COMMAND, (shownCommand + body[truncated].trim()).joinToString("\n"))) +
        QBlock(QKind.TEXT, HERMES_CUT_APPROVAL_NOTE) +
        QBlock(QKind.TEXT, HERMES_CUT_WITHHELD_NOTE)
    // The identity skips the option rows: the marker moves with the highlight, so a card
    // whose identity kept them would stop fitting after any move. Heading, command and cut
    // line still tell a changed command or box from this one; the send rechecks the command too.
    val identity = (listOf(heading) + shownCommand.map { it.trim() } + body[truncated].trim()).joinToString("\n")
    return Prompt(
        question = (listOf(heading) + shownCommand.map { it.trim() } + body[truncated].trim()).joinToString(" "),
        choices = listOf(
            Choice("Deny", deny.groupValues[2], false),
            Choice("Allow once", once.groupValues[2], false),
        ),
        selected = focus.groupValues[2],
        parts = QuestionParts(emptyList(), blocks),
        approvalIdentity = identity,
        hermesCutApproval = true,
    )
}

/** hd236: the four-option box whose command stays cut: no Show full command row, no reason text. */
internal val HERMES_CUT_APPROVAL_LABELS =
    listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny")

/** The card's plain note on a Hermes approval whose command stays cut ([hermesCutApprovalCard]). */
internal const val HERMES_CUT_APPROVAL_NOTE = "Hermes shows only the first part of this command."

/** Why the two standing approvals are missing from a cut-command card ([hermesCutApprovalCard]). */
internal const val HERMES_CUT_WITHHELD_NOTE =
    "Allow for this session and Add to permanent allowlist are withheld while the command is cut."

/** The card's note on a Hermes approval whose command is cut ([detectHermesCommandPreview]). */
internal const val HERMES_CUT_COMMAND_NOTE =
    "The command is cut. The app is showing the whole command; Allow once, Always and Deny come with it."

/**
 * hd236 (the user, 2026-12-26: Hermes "has a question it can't render and won't let me answer"):
 * after Show full command Hermes may STILL cut the command. The box then has four options, no
 * Show full command row, no reason text, and this cut line instead of the one above.
 */
private val HERMES_TRUNCATED_COMMAND =
    Regex("""^[.…]+\s*\(command truncated\b.*for full text\)$""", RegexOption.IGNORE_CASE)

/** One option row of Hermes's Dangerous Command panel: "❯ 1. Allow once", "  4. Deny". */
private val HERMES_APPROVAL_OPTION = Regex("""^\s*(❯\s+)?([1-9])\.\s+(.+)$""")

/** The option lists Hermes draws on its Dangerous Command panel: five rows (v0.23.6), or three (captures/hd2215/hermes/20-approval-try). */
private val HERMES_APPROVAL_LABELS = setOf(
    listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny", "Show full command"),
    listOf("Allow once", "Deny", "Show full command"),
    HERMES_CUT_APPROVAL_LABELS,
)

internal fun detectHermesCommandPreview(text: String): Prompt? {
    val lines = text.lines().takeLast(80)
    val footer = lines.indexOfLast { HERMES_APPROVAL_FOOTER.matches(it.trim()) }
    if (footer < 0) return null
    val bottom = (footer - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    if (!lines[bottom].trimStart().startsWith("╰")) return null
    val top = (bottom - 1 downTo 0).firstOrNull { lines[it].trimStart().startsWith("╭") } ?: return null
    val rows = lines.subList(top + 1, bottom).map { it.trim() }
    if (rows.any { !it.startsWith("│") || !it.endsWith("│") }) return null
    val body = rows.map { it.removePrefix("│").removeSuffix("│").trimEnd().removePrefix(" ") }
    if (!HERMES_COMMAND_HEADING.matches(body.firstOrNull()?.trim().orEmpty())) return null
    val hidden = body.indexOfFirst { HERMES_HIDDEN_COMMAND.matches(it.trim()) }
    val truncated = body.indexOfFirst { HERMES_TRUNCATED_COMMAND.matches(it.trim()) }
    if (hidden < 1 && truncated < 1) return null
    val cutAt = if (hidden >= 1) hidden else truncated
    val hasShowRow = body.drop(cutAt + 1).any { HERMES_SHOW_COMMAND.matches(it.trim()) }
    val shownCommand = body.subList(1, cutAt).dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    val preview = terminalCommandReview(shownCommand.joinToString("\n"))
    val optionRows = body.drop(cutAt + 1).mapNotNull { row -> HERMES_APPROVAL_OPTION.matchEntire(row) }
    val focus = optionRows.singleOrNull { it.groupValues[1].isNotEmpty() } ?: return preview
    val labels = optionRows.map { it.groupValues[3].trim() }
    // Nothing but the empty input may stand below the footer: an old box higher up with
    // output under it is not a live card. This stands above every option branch, as on main.
    if (lines.drop(footer + 1).filter { it.isNotBlank() }.let { tail ->
            tail.size > 1 || tail.any { !HERMES_EMPTY_INPUT.matches(it.trim()) }
        }) return null
    // hd236: the four-option box whose command stays cut even after Show full command. A real card
    // with the text Hermes shows. Staleness is enforced later: the identity comparison before
    // every send.
    if (truncated >= 1 && !hasShowRow) {
        if (optionRows.map { it.groupValues[2] } == (1..labels.size).map { "$it" } && labels == HERMES_CUT_APPROVAL_LABELS) {
            return hermesCutApprovalCard(body, shownCommand, optionRows, focus, truncated)
        }
        return preview
    }
    if (optionRows.map { it.groupValues[2] } != (1..labels.size).map { "$it" } || labels !in HERMES_APPROVAL_LABELS) return preview
    // 2.2.15 (the user, 2026-12-04: "For hermes sometimes it just says show full command as a button"): the card offers
    // every option the panel does, Allow once first; Show full command is one of them, never the only one. The
    // cut command is shown as Hermes shows it, its "… (choose Show full command)" row included.
    val reason = body.drop(body.indexOfLast { HERMES_APPROVAL_OPTION.matches(it) } + 1).map { it.trim() }.filter { it.isNotEmpty() }
    val heading = body.first().trim()
    // Final review round 2 (codex R1-8): the cut command's hidden part is in no screen row and Hermes's panel carries no
    // request id, so two different commands with the same visible start would draw the same card, and a stale tap
    // could approve the newer one. A cut command is therefore never approved from the card: Allow once, Allow for this
    // session and Add to permanent allowlist are withheld; Deny and Show full command stay. Show full command expands
    // the panel, and the whole command then gets the usual card with every option (docs/refusals.md, Withheld).
    val approves = setOf("Allow once", "Allow for this session", "Add to permanent allowlist")
    val blocks = listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.COMMAND, (shownCommand + body[cutAt].trim()).joinToString("\n"))) +
        listOfNotNull(reason.takeIf { it.isNotEmpty() }?.let { QBlock(QKind.TEXT, it.joinToString(" ")) }) +
        QBlock(QKind.TEXT, HERMES_CUT_COMMAND_NOTE)
    return Prompt(
        question = (listOf(heading) + shownCommand.map { it.trim() } + body[cutAt].trim()).joinToString(" "),
        choices = optionRows.map { Choice(it.groupValues[3].trim(), it.groupValues[2], false) }.filter { it.label !in approves },
        selected = focus.groupValues[2],
        parts = QuestionParts(emptyList(), blocks),
        approvalIdentity = body.joinToString("\n"),
    )
}
