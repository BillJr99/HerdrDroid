package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user, 2026-12-04: "Herdrdroid is doing a terrible job letting me hit question card buttons ... please fix
 * for all agents"): which of a card's buttons is the primary (blue) one, and which are shown but cannot be sent, with
 * the reason. The card ([com.billmongan.herdrdroid.ui.PromptCard]) and the answer path
 * ([com.billmongan.herdrdroid.AppViewModel.answerChoice]) use the same rules, so a button never looks live and then
 * does nothing.
 */

/** 2.2.15: a usage-limit dialog's Upgrade, Buy and Try Again rows are never pressed from the app. */
const val LIMIT_NOTICE_REASON = "This is a usage-limit notice. The app only closes it (Dismiss); it never presses Upgrade or Buy."

/** Copilot's Other box or Grok's write-in row holds the keys: a digit or Enter would go into the typed text. */
const val TYPED_BOX_OPEN_REASON =
    "Your typed answer is open in the agent's answer box. Send it from the answer field, or clear it in Terminal to pick this option."

/** 2.2.16 ADD10: multi-question Submit is blocked until every prior question tab has an answer. */
internal const val UNANSWERED_SUBMIT_REASON = "Answer each question before submitting."

internal fun hasUnansweredSubmitQuestions(p: Prompt): Boolean {
    val tabs = p.shownParts().tabs
    if (tabs.any { it.submit && it.current } && tabs.any { !it.submit && !it.done }) return true
    return p.question.contains("Some questions are unanswered", ignoreCase = true) ||
        p.shownParts().blocks.any { it.text.contains("Some questions are unanswered", ignoreCase = true) } ||
        p.region.orEmpty().any { it.contains("Some questions are unanswered", ignoreCase = true) }
}

/**
 * Why [c] is shown but never sent from the card ([blockedChoiceReason]), or, on a Copilot or Grok ask whose typed box
 * is open, why its other rows wait: no capture shows what the arrows, digits or Enter do there (2.2.15 free-text
 * review), and a digit would be typed into the box. Before 2.2.15 these rows looked like live buttons and a tap only
 * said "Not sent".
 */
fun cardChoiceBlockedReason(p: Prompt, c: Choice): String? = blockedChoiceReason(c) ?: when {
    // delta2 N1: a row naming Upgrade tier or Buy more credits is never pressed, whichever parser made it.
    Regex("""(?i)^(upgrade tier|buy more credits)\b""").containsMatchIn(c.label.trim()) -> LIMIT_NOTICE_REASON
    // 2.3.8: on a usage-limit notice, only Grok's Dismiss ("X") or Antigravity's whole-label Switch model / Not now may be pressed.
    p.limitNotice && c.keys != "X" && !isAgyLimitSafeLabel(c.label) -> LIMIT_NOTICE_REASON
    c.label.trim().equals("Submit answers", ignoreCase = true) && hasUnansweredSubmitQuestions(p) -> UNANSWERED_SUBMIT_REASON
    p.copilotAsk && p.copilotOtherInput != null && !isCopilotOtherRow(p, c) -> TYPED_BOX_OPEN_REASON
    p.grokAsk && p.grokWriteIn != null && !isCardTypedRow(p, c) -> TYPED_BOX_OPEN_REASON
    else -> null
}

/**
 * The card's primary (blue) button: the option the agent highlights (the one Enter picks), Claude's "Stay" on its exit
 * dialog. Never an option that grants a standing permission ("always", "for this session", "permanent allowlist",
 * "trust"), even when the agent highlights it, and never a row that cannot be sent: those are drawn as ordinary buttons
 * with their caution, and a tap on one still asks first ([approveAllAsk]).
 */
fun cardPrimaryChoice(p: Prompt, rows: List<Choice> = shownChoices(p.answerRows(), p.copilotAsk || p.codexQueued)): Choice? {
    val c = if (p.claudeExitControl) rows.firstOrNull { it.keys == "3" }
        else rows.firstOrNull { it.keys == (p.selected ?: p.choices.firstOrNull()?.keys?.takeUnless { p.openCodePermission }) }
    return c?.takeUnless { (grantsStandingPermission(it.label) && isPermissionDialog(p, rows)) || cardChoiceBlockedReason(p, it) != null }
}

/**
 * A permission dialog (approve, trust, plan exit), not a question: one of its rows refuses ("No", "Deny", "Reject").
 * A question's own options ("Rebuild nightly: slow but always clean") stay blue when highlighted, whatever their words.
 */
private fun isPermissionDialog(p: Prompt, rows: List<Choice>): Boolean =
    !p.claudeAsk && !p.hermesClarify && !p.copilotAsk && !p.grokAsk && p.ompAsk == null && !p.codexQuestion &&
        rows.any { isRefusalLabel(it.label) }

internal enum class ApprovalScope { REFUSAL, ONCE, STANDING, UNKNOWN }

// Only affirmative rows known to authorize the displayed operation. A prefix such as "Yes" is not enough.
private val SINGLE_APPROVALS = setOf(
    "yes", "yes, proceed", "yes, proceed (y)", "yes, just once", "yes, just this once (y)",
    "yes, allow this time (y)", "yes · (this once)", "yes, single permission", "yes, run command",
    "yes, allow access", "yes, allow creation", "yes, restore these files", "run this command outside of the sandbox",
    "allow", "allow once", "allow once (y)", "allow this stage once (y)", "approve", "approve once",
    "approve once (ctrl+k)", "approve once  -  reload now",
)

private val WIDER_SCOPE = Regex(
    """approve everything|never allow:|deny rule|in the future|for this turn|use auto mode|autopilot execution mode|forever|don['’]?t ask (me )?again""",
    RegexOption.IGNORE_CASE,
)

/** The action of a tapped row. Typed replies and raw keys are checked separately. */
internal fun Choice.approvalScope(): ApprovalScope {
    if (approvesFromNowOn(this) || WIDER_SCOPE.containsMatchIn(label) ||
        description?.let { grantsStandingPermission(it) || WIDER_SCOPE.containsMatchIn(it) } == true)
        return ApprovalScope.STANDING
    val text = label.lowercase()
    return when {
        text.startsWith("no - ") || text == "no, start implementing now" -> ApprovalScope.UNKNOWN
        isRefusalLabel(label) || text == "abort the entire command (esc)" ||
            text == "keep untrusted" || text.startsWith("do not trust") -> ApprovalScope.REFUSAL
        text in SINGLE_APPROVALS -> ApprovalScope.ONCE
        else -> ApprovalScope.UNKNOWN
    }
}
