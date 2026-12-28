package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.TYPED_ANSWER_LABEL
import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.redactCommandText
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import com.billmongan.herdrdroid.questions.approvalChoices
import com.billmongan.herdrdroid.questions.riskOf
import com.billmongan.herdrdroid.ui.Palette
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** A tap on a notification button, handed from the receiver to the view model. */
data class NotifyAction(
    val serverId: String, val paneId: String, val keys: String, val pressEnter: Boolean, val question: String,
    /** The label of the choice the button answers (1.4.2): checked too, so a reworded question still matches its options. */
    val label: String = "",
    /** The pane's agent, so the tap reads the screen the way the alert did (1.4.2). */
    val agent: String? = null,
    /** True for the Esc button: [keys] is a key name sent with send-keys, not typed text. */
    val isKey: Boolean = false,
    /** True for a typed reply from the notification: [keys] is the message. */
    val isReply: Boolean = false,
    /**
     * Every option the alert was made with ([alertOptionsSig], 2.1.2): checked too, so a button
     * answers only the same set of options. Empty for an alert posted before 2.1.2.
     */
    val options: String = "",
    /**
     * The question's full identity ([alertIdentity], 2.1.2, Grok's RC review HIGH): the command an
     * approval asks about, or OpenCode's whole question frame. A tap answers only a screen whose
     * strict read has the identical identity, so a new permission with the same heading gets nothing.
     */
    val identity: String = "",
    /**
     * 2.1.4: a typed answer from the merged "Type an answer or chat about this" button ([typedChatPair]): the keys of
     * the typed row it answers through ([label] is that row's label). Empty for any other reply.
     */
    val typedRow: String = "",
    /** In-process proof of the pane and connection that presented the notification. */
    val origin: String = "",
)

/**
 * A question's full identity for its alert (2.1.2, Grok's RC review HIGH): a digest of what makes
 * it this question and not another with the same heading. That is an approval's exact material
 * ([com.billmongan.herdrdroid.herdr.Prompt.approvalIdentity]: OpenCode's permission rows with its
 * command, Codex's and Claude's approval), OpenCode's whole question frame, else the question and
 * its option labels. Spaces, styles and the phone's glyph mapping are set aside, since the alert's
 * read and the tap's strict read draw the same screen slightly differently.
 */
internal fun alertIdentity(p: com.billmongan.herdrdroid.herdr.Prompt): String {
    val material = p.approvalIdentity ?: p.openCodeQuestionFrame
        ?: (listOf(p.question) + p.choices.map { it.keys + ":" + it.label } +
            // 2.2.20: "Shall I continue?" is told by the paragraphs over it and by what its options say they do.
            (if (p.junieDialog) p.parts?.details.orEmpty() + p.choices.mapNotNull { it.description } else emptyList())).joinToString("\n")
    val norm = com.billmongan.herdrdroid.herdr.forPhone(material).filterNot(Char::isWhitespace)
    val activeTab = p.parts?.tabs?.withIndex()?.singleOrNull { it.value.current }
    val tab = activeTab?.let { "\u0000${it.index}:${it.value.title}" }.orEmpty()
    val command = p.parts?.command?.let { "\u0000" + com.billmongan.herdrdroid.herdr.stripAnsi(it) }.orEmpty()
    return java.security.MessageDigest.getInstance("SHA-256").digest((norm + command + tab).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

private const val COMMAND_NOTICE = "A pane proposes a command"

private fun proposesCommand(text: String) =
    com.billmongan.herdrdroid.herdr.BangCommands.find(text).isNotEmpty()

/**
 * What a "needs you" alert says (2.1.2): the question, and for an approval the command it asks
 * about (Grok's RC review HIGH: "Permission required" alone doesn't say what is being allowed).
 */
internal fun alertText(p: com.billmongan.herdrdroid.herdr.Prompt): String {
    if (proposesCommand(p.question)) return COMMAND_NOTICE
    val command = p.parts?.command ?: p.parts?.details?.firstOrNull { it.trimStart().startsWith("$ ") }
    if (command.isNullOrBlank()) return p.question
    // hd2218-lows-4 round 4: masked before it is cut, as in alertBody, so a token across the cut never shows.
    val cmd = redactCommandText(command.trim())
    // 2.1.4 (the user: "parse them nicely maybe as newlines?"): a question that is its heading and then
    // its command ("Confirm the line: git -C … | awk …") shows the heading, then the command on
    // lines of its own, one per command line, since the alert's big text keeps real newlines.
    fun squash(s: String) = s.filterNot(Char::isWhitespace)
    val heading = p.parts?.heading
    if (heading != null && squash(p.question) == squash(heading) + ":" + squash(cmd) ||
        heading == null && squash(p.question) == squash(cmd)) {
        return listOfNotNull(heading, cmd.take(ALERT_COMMAND_CHARS)).joinToString("\n")
    }
    return if (p.question.contains(cmd)) p.question else "${p.question}\n${cmd.take(ALERT_COMMAND_CHARS)}"
}

/**
 * 2.2.2: the alert's text as the phone shows it, from [alertText]: an approval's heading, then its
 * command on lines of its own, then its context; Claude's review step as each question with the
 * answer given under it. Every line goes through [com.billmongan.herdrdroid.ui.QuestionText.alert],
 * so no focus marker, gutter, "●" or "→" row mark or key hint shows, and the command is kept exactly.
 */
internal fun alertBody(p: com.billmongan.herdrdroid.herdr.Prompt): String {
    if (proposesCommand(p.question)) return COMMAND_NOTICE
    val parts = p.parts
    // hd2218-lows-4 round 4 M2: the alert can show on the lock screen, so its command is masked like the waiting
    // summary's, and before the preview cut, so a token across the cut never shows. The in-app card keeps it whole.
    val command = parts?.command?.let(::redactCommandText)
    val heading = parts?.heading
    val commandPreview = command?.takeIf { '\n' !in it && it.length > ALERT_COMMAND_CHARS }
        ?.take(ALERT_COMMAND_CHARS)?.trimEnd()
    val lines: List<String> = when {
        parts != null && heading != null && parts.tabs.any { it.submit && it.current } ->
            listOf(heading) + parts.details.flatMap { d ->
                com.billmongan.herdrdroid.ui.QuestionText.reviewAnswer(d)?.let { (q, a) -> listOf(q, "Your answer: $a") } ?: listOf(d)
            }
        command != null && heading != null && !command.contains('\n') && command.length <= ALERT_COMMAND_CHARS -> {
            val context = parts.details.filter { d -> d.filterNot(Char::isWhitespace) != heading.filterNot(Char::isWhitespace) }
            // 2.2.2 review: every line of context, up to a total length, the cut one ending in "…".
            var budget = ALERT_CONTEXT_CHARS
            listOf(heading, command) + context.mapNotNull { d ->
                if (budget <= 0) null else (if (d.length <= budget) d else d.take(budget).trimEnd() + "…").also { budget -= d.length }
            }
        }
        commandPreview != null && heading != null ->
            listOf(heading, commandPreview, "Full command in the app.")
        // 2.2.4: a tall command (Claude's heredoc): the heading, the command's first lines, how many more, then the context.
        command != null && heading != null && command.contains('\n') && command.length > ALERT_COMMAND_CHARS -> {
            val all = command.lines()
            val shown = all.take(ALERT_COMMAND_LINES)
            val context = parts.details.filter { d -> d.filterNot(Char::isWhitespace) != heading.filterNot(Char::isWhitespace) }
            var budget = ALERT_CONTEXT_CHARS
            listOf(heading) + shown + listOfNotNull("(${all.size - shown.size} more lines in the app)".takeIf { all.size > shown.size }) +
                context.mapNotNull { d ->
                    if (budget <= 0) null else (if (d.length <= budget) d else d.take(budget).trimEnd() + "…").also { budget -= d.length }
                }
        }
        // 2.2.20: Junie's and Freehand's question with the text over it, the nearest part when it is long: a button answers it.
        command == null && heading != null && (p.junieDialog || p.freehandPicker) && parts.details.isNotEmpty() -> {
            val context = maskDialogText(parts.details.joinToString("\n"))
            listOf(maskDialogText(heading)) + (if (context.length <= ALERT_CONTEXT_CHARS) context else "…" + context.takeLast(ALERT_CONTEXT_CHARS).trimStart()).lines()
        }
        else -> listOf(alertText(p).let { if (p.junieDialog || p.freehandPicker) maskDialogText(it) else it })
    }
    // Each piece cleaned on its own, so a heading and the line under it never run together.
    val code = command?.lines().orEmpty() + listOfNotNull(commandPreview)
    return lines.map { com.billmongan.herdrdroid.ui.QuestionText.alert(it, code) }.filter { it.isNotEmpty() }.joinToString("\n")
}

/** Stands for a "•" while [maskDialogText] works, so that every "•" it then finds is a new mask. */
private const val OLD_BULLET = '\uE000'

/** Stands for a "•" of the masks that [maskBrokenTokens] makes. */
private const val NEW_MASK = '\uE001'

/** How many rows a broken token is followed over: more than a screen shows of one, and few enough to stay quick. */
private const val MAX_TOKEN_ROWS = 40

private fun withoutQuotes(word: String) = word.filterNot { it == '"' || it == '\'' || it == '\\' }

/**
 * [text] of a dialog with its secrets masked, those that the pane broke over rows included. It never shows a word that
 * [redactCommandText] alone would hide.
 */
internal fun maskDialogText(text: String): String {
    val own = text.replace('•', OLD_BULLET)
    val word = Regex("""\S+""")
    val shown = word.findAll(redactCommandText(own)).map { withoutQuotes(it.value) }.toSet()
    return word.replace(redactCommandText(own.lines().joinToString("\n", transform = ::maskBrokenTokens))) { m ->
        if ('•' in m.value || NEW_MASK in m.value || withoutQuotes(m.value) in shown) m.value else "•••"
    }.replace(OLD_BULLET, '•').replace(NEW_MASK, '•')
}

/**
 * A pane breaks a long token over rows, which read as words. All rows but the last are equally long, and only the first can
 * be shorter, so a run of words goes on until one is shorter than the word before it. As much of the run as is a secret
 * once joined is masked: at worst that hides ordinary words after the token, and the card shows them. The run is read
 * alone first, then behind up to three words before it, for "Bearer" and flags. [text] holds no "•" of its own.
 */
private fun maskBrokenTokens(text: String): String {
    val words = text.split(' ')
    val lengths = words.map { withoutQuotes(it).length }
    /** The words from [from] until [to] as one, masked, or null when they are no secret. */
    fun masked(from: Int, to: Int): String? {
        val run = words.subList(from, to).joinToString("")
        val near = words.subList(maxOf(0, from - 3), from).map(::withoutQuotes)
        return (0..near.size).firstNotNullOfOrNull { n ->
            val before = near.takeLast(n).joinToString("") { "$it " }
            redactCommandText(before + run).takeIf { it.startsWith(before) }?.removePrefix(before)?.takeIf { '•' in it }
        }
    }
    val out = mutableListOf<String>()
    var hidden = 0 // The words before this one are masked already; a token can still start among them.
    for (i in words.indices) {
        var end = i + 1
        while (end < words.size && end - i < MAX_TOKEN_ROWS && (end == i + 1 || lengths[end - 1] >= lengths[end - 2])) end++
        // A secret that starts at a later word is left to that word's turn.
        val found = (i + 1..end).any { n -> masked(i, n) != null && (n == i + 1 || masked(i + 1, n) == null) }
        val to = if (found) (end downTo i + 1).first { masked(i, it) != null } else i + 1
        if (i >= hidden) {
            val mask = if (found) masked(i, to) else null
            // Of words that were joined nothing shows behind the mask.
            out += (if (mask == null || to == i + 1) mask ?: words[i] else mask.substringBefore('•') + "•••").replace('•', NEW_MASK)
        }
        if (found) hidden = maxOf(hidden, to)
    }
    return out.joinToString(" ")
}

/** How much context an approval's alert carries under its command (2.2.2). */
internal const val ALERT_CONTEXT_CHARS = 600

/** How much of a long single-line command fits in the notification preview. */
internal const val ALERT_COMMAND_CHARS = 400

/** How many lines of a tall command an approval's alert shows (2.2.4). */
internal const val ALERT_COMMAND_LINES = 8

/** How many action buttons Android shows on a notification. */
internal const val MAX_ALERT_BUTTONS = 3

/** One button of a "needs you" alert (2.1.2): an option, Esc, or Reply. */
internal data class AlertButton(val title: String, val choice: Choice? = null, val esc: Boolean = false, val reply: Boolean = false,
    /** 2.1.4: the merged "Type an answer or chat about this" button, a reply typed through [choice]'s row. */
    val typed: Boolean = false)

/**
 * What a "needs you" alert offers (2.1.2, the user: "The alert should offer whatever options the
 * question does"): [buttons] in the order they show, and [inApp], the options left for the app's
 * question card, which tapping the alert opens.
 */
internal data class AlertPlan(val buttons: List<AlertButton>, val inApp: List<String>)

/** The option set an alert was made with, for [NotifyAction.options] (2.1.2). */
internal fun alertOptionsSig(choices: List<Choice>): String =
    choices.joinToString("\n") { it.keys + "\t" + it.label.take(200).filterNot(Char::isWhitespace) }

/**
 * The buttons of a "needs you" alert for [prompt] (2.1.2): the question's own options, in the
 * order it shows them, the same ones its chat card offers. Esc stays wherever the alert had it
 * (every question but Hermes's clarify, whose card leaves cancelling to Terminal); an option that
 * itself answers with Esc (OpenCode's Reject, an "(esc)" option) is that Esc, so it takes Esc's
 * place instead of a second button. Reply comes only where the question takes free text: one with
 * no options, or OpenCode's question with its "Type your own answer" row. Android shows at most
 * [MAX_ALERT_BUTTONS]: when more are needed, Esc keeps its slot and the options fill the rest in
 * order, and the ones left over (Reply included, which comes after the options as on screen) are
 * named in the alert's text for the question card that tapping the alert opens.
 */
internal fun alertPlan(prompt: com.billmongan.herdrdroid.herdr.Prompt, agent: String = "", terminalReview: Boolean = prompt.terminalReview, reply: Boolean = true): AlertPlan {
    if (proposesCommand(prompt.question) || terminalReview || prompt.terminalReview || prompt.historyReviewOnly || prompt.clipped ||
        prompt.guardedShortcutApproval || prompt.openCodeForm || prompt.codexQueued || prompt.compactAsk != null) return AlertPlan(emptyList(), emptyList())
    // hd2218 L5: the notification's Recommended button is earned only by an app-owned card; a parsed
    // agent prompt's "(Recommended)" marker is model-authored text. The shared picker (take-all,
    // timed default) also accepts a parsed prompt whose captured highlight is the marked row, so such
    // a prompt can earn the picker but never this button (see notificationRecommendedChoice).
    val recommended = com.billmongan.herdrdroid.questions.notificationRecommendedChoice(prompt)
    val escChoice = prompt.choices.firstOrNull { com.billmongan.herdrdroid.herdr.menuKeys(prompt, it) == listOf("esc") }
    // 2.1.4: "Type something." and "Chat about this" are one "Type an answer or chat about this" reply button.
    val merged = com.billmongan.herdrdroid.herdr.typedChatPair(prompt.choices, prompt.copilotAsk)?.first
    // 2.2.8: an option the card shows disabled (never sent) is never an alert button.
    // 2.2.20: an option that changes files, and Junie's that last past this one request (their paths are too long for a
    // button), need a second tap in the app: the alert's text names them instead.
    val standing = prompt.choices.filter { it.changes || prompt.junieDialog && com.billmongan.herdrdroid.herdr.grantsStandingPermission(it.label) }
    val answers = com.billmongan.herdrdroid.herdr.shownChoices(prompt.choices, prompt.copilotAsk).filter {
        it !in standing &&
        com.billmongan.herdrdroid.herdr.blockedChoiceReason(it) == null &&
            it.keys != com.billmongan.herdrdroid.herdr.OMP_STEER &&
            it.keys != com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT &&
            !it.keys.startsWith("grok-privacy:")
    }.map { c ->
        if (c == merged && reply) return@map AlertButton(TYPED_ANSWER_LABEL, choice = c, typed = true)
        // 2.2.2: the button reads the label as the card shows it (no marker, gutter or hint); its answer keeps c.label.
        val display = com.billmongan.herdrdroid.ui.QuestionText.label(if (c == merged) c.label else com.billmongan.herdrdroid.herdr.shownChoiceLabel(prompt.choices, c, prompt.copilotAsk), c.keys)
        // First review Med (hd2217-notif-answers): the recommended button reads "Recommended: <label>".
        // The marker comes off the display before the 24-char slice, so a long recommended label
        // keeps its start and the marker never survives into the title as a sliced fragment.
        val recommendedTitle = if (c == recommended)
            "Recommended: " + display.replace(Regex("""\s*\(Recommended\)\s*""", RegexOption.IGNORE_CASE), " ").trim().take(24 - "Recommended: ".length).trimEnd() else null
        val title = recommendedTitle ?: if (c == escChoice && !c.label.contains("esc", ignoreCase = true)) "${com.billmongan.herdrdroid.ui.QuestionText.label(c.label, c.keys).take(18).trimEnd()} (Esc)" else
            display.take(24).trimEnd()
        AlertButton(title, choice = c)
    } + listOfNotNull(
        // 2.2.17 safe-answers: a fallback Reply button only where free text is safe - a prompt
        // with no options, or OpenCode's own answer row. A choice prompt's options are its buttons.
        AlertButton(if (prompt.openCodeCustom != null) "Type answer" else "Reply", reply = true).takeIf {
            reply && (prompt.choices.isEmpty() || prompt.openCodeCustom != null)
        },
    )
    val esc = AlertButton("Esc", esc = true).takeIf { !prompt.hermesClarify && !prompt.hermesExpandCommand && escChoice == null }
    // Today's order for a question with no options: Esc, then Reply.
    if (prompt.choices.isEmpty()) return AlertPlan(listOfNotNull(esc) + answers, emptyList())
    if (answers.size + (if (esc != null) 1 else 0) <= MAX_ALERT_BUTTONS) return AlertPlan(answers + listOfNotNull(esc), standing.map { it.label })
    val escSlot = esc ?: answers.firstOrNull { escChoice != null && it.choice == escChoice }
    // hd2217-notif-answers: Allow, Deny and the recommended option keep their own buttons
    // even under overflow, ahead of plain fills; duplicates of a kept slot do not repeat.
    val picks = com.billmongan.herdrdroid.questions.approvalChoices(prompt)
    // Only real choice buttons can be kept: the typed/reply row staying in its overflow place.
    // Equality, not identity: a copied choices list must not lose the guaranteed slots.
    fun keptButton(c: Choice?) = answers.firstOrNull { it.choice == c && !it.reply && !it.typed }
    // The Esc-choice button is already the esc slot: keeping it too would post it twice.
    val kept = listOfNotNull(keptButton(picks.allow), keptButton(picks.deny), keptButton(recommended))
        .filter { it !== escSlot }.distinct()
    val rest = answers.filter { it !== escSlot && it !in kept }
    // All three guaranteed buttons outrank the Esc slot; otherwise Esc keeps its place.
    val escShown = if (kept.size >= MAX_ALERT_BUTTONS) null else escSlot
    val shown = (kept + rest).take(MAX_ALERT_BUTTONS - (if (escShown != null) 1 else 0))
    val leftover = answers.filter { it !in shown && it !== escShown }
    return AlertPlan(shown + listOfNotNull(escShown), standing.map { it.label } + leftover.map { if (it.reply || it.typed) "Type your own answer" else com.billmongan.herdrdroid.ui.QuestionText.label(com.billmongan.herdrdroid.herdr.shownChoiceLabel(prompt.choices, it.choice!!, prompt.copilotAsk), it.choice.keys) })
}

/**
 * Whether a tap on this question's alert could do harm ([riskOf]). OpenCode titles every approval "Permission
 * required", which says nothing about the risk, so there only the command and the options count.
 */
internal fun riskyAlert(prompt: com.billmongan.herdrdroid.herdr.Prompt): Boolean {
    val title = "Permission required"
    val parts = prompt.parts?.takeIf { prompt.openCodePermission }
    val judged = if (parts?.command == null) prompt else prompt.copy(
        question = prompt.question.replace(title, ""),
        parts = parts.copy(blocks = parts.blocks.map { it.copy(text = it.text.replace(title, "")) }),
    )
    return riskOf(judged) != com.billmongan.herdrdroid.questions.Risk.LOW
}

/**
 * Whether a "needs you" alert for [prompt] may carry a Reply box (2.1.1, Grok's RC review H1).
 * Claude's sessions list has no options, but typed text there starts a new session, so its alert
 * gets Esc only.
 */
internal fun notificationOffersReply(prompt: com.billmongan.herdrdroid.herdr.Prompt?): Boolean =
    prompt?.guardedShortcutApproval != true &&
        prompt?.claudeBackground != true && prompt?.openCodePermission != true && prompt?.museQuota != true && prompt?.hermesClarify != true

/**
 * The keys an alert button sends to an OpenCode permission (2.1.2), from [now], the strict styled
 * read taken at the tap; null when nothing may be sent. Esc and Reject are Esc, which rejects
 * wherever the highlight is. Allow once and Always allow (offered since 2.1.2, the user: "The alert
 * should offer whatever options the question does") move from the highlight the read shows, so a
 * read with no highlight (plain text, or an ambiguous frame) sends nothing. No digit is ever typed
 * into the dialog.
 */
internal fun openCodePermissionAlertKeys(now: com.billmongan.herdrdroid.herdr.Prompt, a: NotifyAction): List<String>? {
    if (!now.openCodePermission || a.isReply || !notificationAnswerStillFits(now, a)) return null
    if (a.isKey) return if (a.keys == "esc") listOf("esc") else null
    val choice = now.choices.firstOrNull { it.keys == a.keys } ?: return null
    return com.billmongan.herdrdroid.herdr.menuKeys(now, choice)?.takeIf { keys -> keys.isNotEmpty() && keys.all { it in setOf("left", "right", "enter", "esc") } }
}

/**
 * Whether a notification button still answers the question on screen [now] (1.4.2): the same
 * question (spaces aside), and for a choice, an option with the same keys and the same label. Esc
 * needs only the same question. A typed reply is not checked here.
 */
fun notificationAnswerStillFits(now: com.billmongan.herdrdroid.herdr.Prompt?, a: NotifyAction): Boolean {
    // 2.1.2: Hermes's clarify and OpenCode's question dialog are answered from alerts too, through
    // the guarded checks in the app; a screen only Terminal can answer never is.
    if (now == null || now.terminalReview || now.guardedShortcutApproval) return false
    val sameQuestion = now.question.filterNot { it.isWhitespace() } == a.question.filterNot { it.isWhitespace() }
    if (!sameQuestion) return false
    // The same set of options as the alert's (2.1.2), for its Esc as much as its options, and the
    // same question identity: an alert made since 2.1.2 always carries both (Grok's RC review HIGH).
    if (a.options.isNotEmpty() || a.identity.isNotEmpty()) {
        if (a.options != alertOptionsSig(now.choices) || a.identity != alertIdentity(now)) return false
    }
    if (a.isKey) return !now.hermesExpandCommand
    fun norm(s: String) = s.take(200).filterNot { it.isWhitespace() }
    // An empty label is a button from an alert posted before 1.4.2: the question alone decides, as then.
    return now.choices.any { it.keys == a.keys && (a.label.isEmpty() || norm(it.label) == norm(a.label)) }
}

/** Connects the notification buttons (a broadcast receiver) to the running app. */
object AppBus {
    private val _actions = MutableSharedFlow<NotifyAction>(extraBufferCapacity = 16)
    val actions: SharedFlow<NotifyAction> = _actions
    /**
     * Hands the tap to the running app. False when nothing is listening (the app isn't running):
     * the value would be dropped, so the caller says to open the app instead (1.4.2, from review).
     */
    fun emit(a: NotifyAction): Boolean = _actions.subscriptionCount.value > 0 && _actions.tryEmit(a)
}

/**
 * The phone's own alerts, made from what the app sees over SSH: no push service and nothing on
 * the computer. "Needs you" alerts carry the question's options as buttons ([alertPlan]); tapping one
 * answers in the pane after the app checks the same question is still showing.
 */
object Notify {
    const val ATTENTION = "attention"
    const val WATCHING = "watching"
    const val USAGE = "usage"
    const val EXTRA_SERVER = "herdrdroid.server"
    const val EXTRA_PANE = "herdrdroid.pane"
    /** 2.2.12: a Hermes messaging prompt's conversation and its source (telegram, ...), to open its prompt in the app. */
    const val EXTRA_HERMES_QUESTION = "herdrdroid.hermes.question"
    /** 2.2.17: open the Questions screen (the tile and the summary notification). */
    const val EXTRA_QUESTIONS = "herdrdroid.questions"
    /** 2.3.2: the morning summary opens the Summary page. */
    const val EXTRA_SUMMARY = "herdrdroid.summary"
    /** 2.2.33: the home-screen widget was tapped: the list of all agents opens. */
    const val EXTRA_AGENT_LIST = "herdrdroid.agents"
    const val KEY_REPLY = "herdrdroid.reply"
    internal const val WAITING_NOTIFICATION_ID = 91
    /** The extras key and value that mark the actionable "needs you" alert (hd2218-lows-4 L1). */
    private const val EXTRA_CARD_KIND = "herdrdroid.cardKind"
    private const val CARD_ACTIONABLE = "actionable"
    /** An alert that says a pane waits, without its question: grouped, locked or unread. */
    private const val CARD_WAITING = "waiting"
    /** The identity ([alertIdentity]) of the question an alert's buttons belong to. */
    private const val EXTRA_BUTTONS_FOR = "herdrdroid.buttonsFor"
    /** Every question this alert still comes to show has one button, Open, in place of its answers ([openOnly]). */
    private const val EXTRA_OPEN_ONLY = "herdrdroid.openOnly"
    private const val OTHER_BUTTONS_MS = 10_000L
    internal const val ALERT_GONE = "herdrdroid.ALERT_GONE"
    private fun cardKind(kind: String) = android.os.Bundle().apply { putString(EXTRA_CARD_KIND, kind) }

    /** A Reply action with a text box: what you type goes to the agent (Android's inline reply). */
    private fun replyAction(
        ctx: Context, serverId: String, paneId: String, agent: String,
        /** Shown as one-tap quick replies above the keyboard; a choice's label answers with its keys. */
        quick: List<String> = emptyList(), choices: List<Choice> = emptyList(), question: String = "",
        agentKind: String? = null, options: String = "", identity: String = "", title: String = "Reply", origin: String = "",
    ): NotificationCompat.Action {
        val input = androidx.core.app.RemoteInput.Builder(KEY_REPLY).setLabel("Reply to $agent")
            .apply { if (quick.isNotEmpty()) setChoices(quick.map { it.take(40) }.toTypedArray()) }.build()
        val i = Intent(ctx, ActionReceiver::class.java)
            .forButton(serverId, paneId, if (choices.isEmpty() && question.isEmpty()) 5 else 4, identity, origin)
            .putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId).putExtra("reply", true)
            .putExtra("question", question)
            .putExtra("cLabels", choices.map { it.label.take(40) }.toTypedArray())
            .putExtra("cKeys", choices.map { it.keys }.toTypedArray())
            .putExtra("cEnter", choices.map { it.pressEnter }.toBooleanArray())
            .putExtra("options", options).putExtra("identity", identity).putExtra("agent", agentKind).putExtra("origin", origin)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(ctx, code(serverId, paneId, if (choices.isEmpty() && question.isEmpty()) 5 else 4), i, flags)
        return NotificationCompat.Action.Builder(0, title, pi).addRemoteInput(input).setAllowGeneratedReplies(false).build()
    }

    /**
     * The merged "Type an answer or chat about this" button (2.1.4): a reply whose text the app types through the
     * typed row [row] ("Type something."), after the same question, options and identity checks
     * as the other buttons. Its own slot (6), so it never shares extras with Reply or an option.
     */
    private fun typedReplyAction(ctx: Context, serverId: String, paneId: String, agent: String, agentKind: String?, question: String,
        row: Choice, options: String, identity: String, origin: String): NotificationCompat.Action {
        val input = androidx.core.app.RemoteInput.Builder(KEY_REPLY).setLabel("Answer $agent").build()
        val i = Intent(ctx, ActionReceiver::class.java)
            .forButton(serverId, paneId, 6, identity, origin)
            .putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId).putExtra("reply", true)
            .putExtra("question", question).putExtra("typedRow", row.keys).putExtra("label", row.label).putExtra("agent", agentKind)
            .putExtra("options", options).putExtra("identity", identity).putExtra("origin", origin)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(ctx, code(serverId, paneId, 6), i, flags)
        return NotificationCompat.Action.Builder(0, TYPED_ANSWER_LABEL, pi).addRemoteInput(input).setAllowGeneratedReplies(false).build()
    }

    fun channels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(ATTENTION, "Agents that need you or finished", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "An agent is waiting on a question, or finished its work."
            },
        )
        nm.createNotificationChannel(
            // 2.2.33: LOW, was DEFAULT. Android lowers a channel that exists only if the user never changed it.
            NotificationChannel(USAGE, "Usage limits", NotificationManager.IMPORTANCE_LOW).apply {
                description = "An agent's usage limit passed 80% or 95%, or reset."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(QuietSummary.CHANNEL, "Quiet summary", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Finished agents and other news, in one silent notification."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(WATCHING, "Watching agents", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while HerdrDroid watches your agents in the background."
            },
        )
    }

    fun allowed(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * Post one notification. Only [SecurityException] is expected: POST_NOTIFICATIONS can be revoked
     * between the caller's [allowed] check and this call, and that must read as "notifications are
     * off". Any other failure (a manager that refuses the notification for its own reason) is a real
     * defect and propagates to the caller's own handling rather than being folded into a silent
     * false.
     */
    internal fun post(ctx: Context, id: Int, notification: android.app.Notification, tag: String? = null): Boolean {
        if (tag == null) {
            buttonsLeave(ctx, id, notification)
            // hd2220 L1: an alert with no buttons leaves nothing under the finger, so a later tap must not
            // re-arm the window as if answer buttons had just gone away.
            if (notification.actions.isNullOrEmpty()) withButtons.remove(id)
        }
        return try {
            NotificationManagerCompat.from(ctx).notify(tag, id, notification)
            true
        } catch (_: SecurityException) {
            // Permission can be revoked after the caller checked.
            false
        }
    }

    /** When the last question's buttons under each alert id went away. */
    private val buttonsLeft = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    /** The alerts last posted with a button. */
    private val withButtons: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The user swiped this alert away, or Android took it down because it was tapped: no [clear] sees that. */
    internal fun alertGone(serverId: String, paneId: String) {
        val id = id(serverId, paneId)
        if (withButtons.remove(id)) buttonsLeft[id] = android.os.SystemClock.elapsedRealtime()
    }

    private fun goneIntent(ctx: Context, serverId: String, paneId: String) = PendingIntent.getBroadcast(ctx, id(serverId, paneId),
        Intent(ctx, ActionReceiver::class.java).setAction(ALERT_GONE).putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun shown(ctx: Context, id: Int): android.app.Notification? = runCatching {
        ctx.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == id && it.tag == null }?.notification
    }.getOrNull()

    private fun buttonsFor(n: android.app.Notification?): String? =
        n?.takeIf { !it.actions.isNullOrEmpty() }?.extras?.getString(EXTRA_BUTTONS_FOR)

    /** The alert [id] is about to be removed, or replaced by [next], which takes over that it only opens the app. */
    private fun buttonsLeave(ctx: Context, id: Int, next: android.app.Notification? = null) {
        val old = shown(ctx, id) ?: return
        val had = buttonsFor(old)?.takeIf { it != buttonsFor(next) } != null
        if (had) buttonsLeft[id] = android.os.SystemClock.elapsedRealtime()
        if (had || old.extras.getBoolean(EXTRA_OPEN_ONLY)) next?.extras?.putBoolean(EXTRA_OPEN_ONLY, true)
    }

    /**
     * 2.2.20 (the user, 2026-12-18: "a yes turns into a no"): another question's buttons are at this alert's place, or
     * were a moment ago, so a finger may still be on its way to them. No later question in the same alert then gets an
     * answer button, whatever the alert shows in between, until the alert has gone: buttons that come late would only
     * move the same slip to a later moment.
     */
    private fun openOnly(ctx: Context, id: Int, identity: String): Boolean {
        val now = shown(ctx, id)
        if (now?.extras?.getBoolean(EXTRA_OPEN_ONLY) == true) return true
        buttonsFor(now)?.let { return it != identity }
        return buttonsLeft[id]?.let { android.os.SystemClock.elapsedRealtime() - it in 0 until OTHER_BUTTONS_MS } == true
    }

    private fun id(serverId: String, paneId: String) = (serverId + "|" + paneId).hashCode()

    /**
     * The request code of one button of one pane's alert (1.4.2): a separate slot for each kind of
     * button, so a "finished" alert's Reply never rewrites the extras of a question's buttons
     * (PendingIntents with the same code share them under FLAG_UPDATE_CURRENT).
     */
    private fun code(serverId: String, paneId: String, slot: Int) = id(serverId, paneId) * 8 + slot

    /**
     * A data address naming the server, pane and button (1.4.2, from review): part of the
     * PendingIntent's identity, so two panes whose request codes happen to collide never share extras.
     */
    private fun Intent.forButton(serverId: String, paneId: String, slot: Int, identity: String, origin: String): Intent =
        setData(android.net.Uri.Builder().scheme("herdrdroid").authority("answer")
            .appendPath(serverId).appendPath(paneId).appendPath(slot.toString()).appendPath(identity).appendPath(origin).build())

    private fun openIntent(ctx: Context, serverId: String, paneId: String): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(ctx, id(serverId, paneId), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * An agent is waiting on a question: its options become buttons as [alertPlan] lays them out
     * (2.1.2), from [prompt] when given, else from [choices].
     */
    fun needsYou(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, question: String, choices: List<Choice>, agentKind: String? = null, terminalReview: Boolean = false, reply: Boolean = true,
        prompt: com.billmongan.herdrdroid.herdr.Prompt? = null,
        /** 2.2.2: this replaces the neutral alert for the same question (same id), so it doesn't sound again. */
        quietUpdate: Boolean = false, origin: String = "") {
        // A neutral alert ("Waiting for you.") has no question of its own, so it counts as the reminder's.
        val own = prompt?.takeIf { !it.readingQuestion && !it.unreadQuestion && !it.terminalReview }?.question
        if (!allowed(ctx) || Reminders.quiet(ctx, serverId, paneId, own)) return
        val card = prompt?.takeIf { it.question == question } ?: com.billmongan.herdrdroid.herdr.Prompt(question, choices, appOwned = true)
        val identity = alertIdentity(card)
        val groupKey = "$serverId|$paneId"
        // 2.2.17: many alerts from one pane collapse into one group, and at most one new alert per
        // pane per AlertGrouping.RATE_LIMIT_MS. A quiet update replaces the alert already showing
        // (2.2.2), so it only retargets the group's identity and does not pass through the limit.
        if (quietUpdate) {
            if (!AlertGrouping.quietUpdate(groupKey, identity)) return
            if (com.billmongan.herdrdroid.store.Vaults.locked()) {
                AlertGrouping.recordLocked(groupKey, identity)
                postLockedCard(ctx, serverId, paneId)
                return
            }
        } else {
            // A vault that locked after an actionable alert was posted must replace it and clear
            // the shown identity so unlocking can repost the actionable card.
            if (com.billmongan.herdrdroid.store.Vaults.locked()) {
                AlertGrouping.recordLocked(groupKey, identity)
                postLockedCard(ctx, serverId, paneId)
                return
            }
            val decision = AlertGrouping.offer(
                groupKey,
                identity,
                System.currentTimeMillis(),
                actionablePresent = hasActionableCard(ctx, serverId, paneId),
            )
            // A repeat of the prompt already showing leaves its actionable notification alone; a
            // rate-limited new prompt collapses into the grouped card.
            if (decision.duplicate) return
            if (!decision.show) {
                val grouped = NotificationCompat.Builder(ctx, ATTENTION)
                    .setSmallIcon(R.drawable.ic_notify)
                    .setColor(Palette.Orange.toArgb())
                    .setContentTitle(groupedWaitingTitle(agent, decision.pending, serverLabel))
                    .addExtras(cardKind(CARD_WAITING))
                    .setContentText("Open HerdrDroid to read and answer.")
                    .setStyle(NotificationCompat.BigTextStyle().bigText("Open HerdrDroid to read and answer."))
                    .setContentIntent(openIntent(ctx, serverId, paneId))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setSilent(true)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .build()
                runCatching { post(ctx, id(serverId, paneId), grouped) }
                return
            }
        }

        val plan = alertPlan(card, agent, terminalReview, reply)
        // The options with no button of their own (2.1.2): named here, chosen on the question card the alert opens.
        // 2.2.2: the text as the card reads it (no markers, gutters or hints; wrapped lines joined).
        // hd2218-lows-4 round 4 M2: a question that is itself a command line is masked too (alertBody masks the structured one);
        // hd2218-run-command-menu: a proposed command shows COMMAND_NOTICE instead of the raw command.
        val asked = if (proposesCommand(question)) COMMAND_NOTICE else redactCommandText((if (card === prompt) alertBody(card) else com.billmongan.herdrdroid.ui.QuestionText.alert(question)).ifEmpty { question })
        val text = if (plan.inApp.isEmpty()) asked
            else "$asked\n\nMore in HerdrDroid (tap to open the question): " + plan.inApp.joinToString(" · ") { if (it.length > 40) it.take(39).trimEnd() + "…" else it }
        val b = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Palette.Orange.toArgb())
            .setContentTitle("$agent needs you · $serverLabel")
            .addExtras(cardKind(CARD_ACTIONABLE))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(quietUpdate)
            .setSilent(quietUpdate || AlertRules.silent(ctx, AlertKind.NEEDS_YOU))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        if (plan.buttons.isEmpty()) {
            runCatching { post(ctx, id(serverId, paneId), b.build()) }
            return
        }
        b.addExtras(android.os.Bundle().apply { putString(EXTRA_BUTTONS_FOR, identity) }).setDeleteIntent(goneIntent(ctx, serverId, paneId))
        val alert = id(serverId, paneId)
        withButtons += alert
        if (openOnly(ctx, alert, identity)) {
            // One button, so the alert keeps its height and the old Yes spot opens the app instead of sending.
            b.addExtras(android.os.Bundle().apply { putBoolean(EXTRA_OPEN_ONLY, true) })
                .addAction(0, "Open", openIntent(ctx, serverId, paneId))
            runCatching { post(ctx, alert, b.build()) }
            return
        }
        // One set of answer buttons (1.4.2, the user: the pill-shaped quick replies above the buttons
        // didn't answer, and the buttons then said the question had changed), all through the same
        // checked path, each carrying the alert's whole option set (2.1.2).
        val options = alertOptionsSig(card.choices)
        // 2.2.20: a risky question is declined from the alert, but every other answer to it is given in the app.
        val inAppOnly = if (!riskyAlert(card)) emptyList()
            else card.choices - setOfNotNull(approvalChoices(card).deny)
        var slot = 0
        for (button in plan.buttons) {
            val c = button.choice
            when {
                button.typed && c != null -> b.addAction(typedReplyAction(ctx, serverId, paneId, agent, agentKind, question, c, options, identity, origin))
                // The user (2026-11-25): an approve-from-now-on option is confirmed in the app first: its
                // button opens the question card, where tapping it asks "Approve everything from now on?".
                c != null && (c in inAppOnly || com.billmongan.herdrdroid.herdr.approvesFromNowOn(c)) -> b.addAction(0, button.title, openIntent(ctx, serverId, paneId))
                c != null -> {
                    val n = slot++
                    val i = Intent(ctx, ActionReceiver::class.java)
                        .forButton(serverId, paneId, n, identity, origin)
                        .putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId)
                        .putExtra("keys", c.keys).putExtra("enter", c.pressEnter).putExtra("question", question).putExtra("label", c.label).putExtra("agent", agentKind)
                        .putExtra("options", options).putExtra("identity", identity).putExtra("origin", origin)
                    val pi = PendingIntent.getBroadcast(ctx, code(serverId, paneId, n), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    b.addAction(0, button.title, pi)
                }
                button.esc -> {
                    // Esc declines or dismisses the question, the same as the Esc key in the app.
                    val esc = Intent(ctx, ActionReceiver::class.java)
                        .forButton(serverId, paneId, 3, identity, origin)
                        .putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId)
                        .putExtra("keys", "esc").putExtra("isKey", true).putExtra("question", question).putExtra("agent", agentKind)
                        .putExtra("options", options).putExtra("identity", identity).putExtra("origin", origin)
                    b.addAction(0, "Esc", PendingIntent.getBroadcast(ctx, code(serverId, paneId, 3), esc, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                }
                button.reply -> b.addAction(replyAction(
                    ctx, serverId, paneId, agent, question = question, agentKind = agentKind,
                    options = options, identity = identity, title = button.title, origin = origin,
                ))
            }
        }
        runCatching { post(ctx, alert, b.build()) }
    }


    /** True when this pane currently has an active actionable (unlocked, ungrouped) notification. */
    private fun hasActionableCard(ctx: Context, serverId: String, paneId: String): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        val targetId = id(serverId, paneId)
        val active = runCatching { nm.activeNotifications }.getOrNull() ?: return false
        val n = active.firstOrNull { it.id == targetId }?.notification ?: return false
        return isActionableCard(n)
    }

    /**
     * hd2218-lows-4 L1: the actionable "needs you" alert carries a typed marker in its extras. The
     * grouped card, the locked card and every other card do not, whatever their titles say.
     */
    internal fun isActionableCard(n: android.app.Notification): Boolean =
        n.extras?.getString(EXTRA_CARD_KIND) == CARD_ACTIONABLE

    /** The silent card that replaces an actionable alert when the vault locks (review H). */
    private fun postLockedCard(ctx: Context, serverId: String, paneId: String) {
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Palette.Orange.toArgb())
            .setContentTitle("HerdrDroid is locked")
            .addExtras(cardKind(CARD_WAITING))
            .setContentText(LOCKED_TEXT)
            .setStyle(NotificationCompat.BigTextStyle().bigText(LOCKED_TEXT))
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build()
        runCatching { post(ctx, id(serverId, paneId), n) }
    }

    /** 2.3.1: the one notification of "Remind me later". No buttons: the question is read again in the app. */
    fun reminder(ctx: Context, r: com.billmongan.herdrdroid.herdr.Reminder) =
        com.billmongan.herdrdroid.store.Vaults.whenKnown { reminderNow(ctx, r) }

    private fun reminderNow(ctx: Context, r: com.billmongan.herdrdroid.herdr.Reminder) {
        if (!allowed(ctx)) return
        val hide = com.billmongan.herdrdroid.store.Vaults.locked()
        val text = when {
            hide -> LOCKED_TEXT
            proposesCommand(r.question) -> COMMAND_NOTICE
            else -> r.question.ifBlank { "Open HerdrDroid to read and answer." }
        }
        fun builder() = NotificationCompat.Builder(ctx, ATTENTION).setSmallIcon(R.drawable.ic_notify).setColor(Palette.Orange.toArgb())
        val n = builder()
            .setContentTitle(if (hide) "HerdrDroid is locked" else "Reminder: ${r.agent} asked you · ${r.server}")
            .addExtras(cardKind(CARD_WAITING))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openIntent(ctx, r.serverId, r.paneId))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().setContentTitle("HerdrDroid").setContentText("A reminder").build())
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setSilent(AlertRules.silent(ctx, AlertKind.NEEDS_YOU))
            .build()
        runCatching { post(ctx, id(r.serverId, r.paneId), n) }
    }

    /** What an alert says instead of its text once the fingerprint window has passed (1.3.1). */
    internal fun groupedWaitingTitle(agent: String, pending: Int, serverLabel: String): String =
        "$agent: $pending prompt${if (pending == 1) "" else "s"} waiting · $serverLabel"

    const val LOCKED_TEXT = "Unlock HerdrDroid to read"

    /** A watched server can't be reached because its saved password or key is locked (1.3.1). Once per server per unlock. */
    fun locked(ctx: Context, serverId: String, serverLabel: String) {
        QuietSummary.add(ctx, "locked|$serverId", "$serverLabel isn't being watched until you unlock the app")
    }

    /**
     * An agent stopped on an error (1.4.2: a failed compaction, a rate limit), not a question: no
     * answer buttons, opening the pane shows the terminal-ready banner.
     */
    fun agentError(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, error: String) =
        com.billmongan.herdrdroid.store.Vaults.whenKnown { agentErrorNow(ctx, serverId, serverLabel, paneId, agent, error) }

    private fun agentErrorNow(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, error: String) {
        if (!allowed(ctx)) return
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Palette.Red.toArgb())
            .setContentTitle("$agent stopped on an error · $serverLabel")
            .setContentText(if (com.billmongan.herdrdroid.store.Vaults.locked()) LOCKED_TEXT else "$agent: $error")
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            // 2.2.33: the same error again, as when an agent keeps retrying, updates the alert without a second sound.
            .setSilent(AlertRules.repeated("error|$serverId|$paneId", error) || AlertRules.silent(ctx, AlertKind.AGENT_ERROR))
            .build()
        runCatching { post(ctx, id(serverId, paneId), n) }
    }

    /** An agent waits, but its screen couldn't be read (1.4.2): a plain notice, no question and no buttons. [quiet]: no sound. [dialog]: the screen was read, but not its question (2.2.20). */
    fun unread(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, quiet: Boolean = false, dialog: Boolean = false) {
        if (!allowed(ctx) || Reminders.quiet(ctx, serverId, paneId, null)) return
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Palette.Orange.toArgb())
            .setContentTitle("$agent may need you · $serverLabel")
            .addExtras(cardKind(CARD_WAITING))
            .setSilent(quiet || AlertRules.silent(ctx, AlertKind.NEEDS_YOU))
            .setContentText(if (dialog) "It asks something the app can't show as a card. Open HerdrDroid to see its terminal."
                else "The app couldn't read its screen. Open HerdrDroid to see it.")
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .build()
        runCatching { post(ctx, id(serverId, paneId), n) }
    }

    private const val SEND_FAILED_TAG = "herdrdroid.send-failed"

    /** 2.2.33: a message or answer to this pane failed while the app was behind. It never takes the place of the pane's question. */
    fun sendFailed(ctx: Context, serverId: String, serverLabel: String, paneId: String, text: String) =
        com.billmongan.herdrdroid.store.Vaults.whenKnown { sendFailedNow(ctx, serverId, serverLabel, paneId, text) }

    private fun sendFailedNow(ctx: Context, serverId: String, serverLabel: String, paneId: String, text: String) {
        if (!allowed(ctx)) return
        val shown = if (com.billmongan.herdrdroid.store.Vaults.locked()) LOCKED_TEXT else redactCommandText(text)
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Palette.Red.toArgb())
            .setContentTitle("A message didn't go through · $serverLabel")
            .setContentText(shown)
            .setStyle(NotificationCompat.BigTextStyle().bigText(shown))
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .setSilent(AlertRules.repeated("send|$serverId|$paneId", text) || AlertRules.silent(ctx, AlertKind.FAILED_SEND))
            .build()
        runCatching { post(ctx, id(serverId, paneId), n, SEND_FAILED_TAG) }
    }

    /** That pane is on screen, with the same note in it. */
    fun clearSendFailed(ctx: Context, serverId: String, paneId: String) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(SEND_FAILED_TAG, id(serverId, paneId)) }
    }

    /** An agent you follow finished its work (2.2.33: any other one is a line in [QuietSummary]). */
    fun done(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, preview: String) =
        com.billmongan.herdrdroid.store.Vaults.whenKnown { doneNow(ctx, serverId, serverLabel, paneId, agent, preview) }

    private fun doneNow(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, preview: String) {
        if (!allowed(ctx) || Reminders.quiet(ctx, serverId, paneId, null)) return
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("$agent finished · $serverLabel")
            .setContentText(if (com.billmongan.herdrdroid.store.Vaults.locked()) LOCKED_TEXT else if (proposesCommand(preview)) COMMAND_NOTICE else preview.ifBlank { "Ready for your next message." })
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .setSilent(AlertRules.silent(ctx, AlertKind.FOLLOWED))
            .apply {
                if (!proposesCommand(preview)) addAction(replyAction(ctx, serverId, paneId, agent, listOf("Continue", "Yes", "No", "Thanks, that's all")))
            }
            .build()
        runCatching { post(ctx, id(serverId, paneId), n) }
    }

    /** The tag prefix of the S5 finished-offer notification, namespaced per server and exact tab. */
    const val TMP_OFFER_TAG = "herdrdroid.tmp-offer"
    /** Fixed id under [TMP_OFFER_TAG]: the tag alone separates servers and tabs, and normal alerts are untagged. */
    private const val TMP_OFFER_ID = 0x7A5

    /**
     * The finished-offer title (S5 design 2.5). While the vault is locked it names neither the pane's
     * label nor its server, the same rule the other alerts follow.
     */
    internal fun tmpFinishedTitle(serverLabel: String, label: String, locked: Boolean): String =
        if (locked) "A temporary pane finished" else "$label finished · $serverLabel"

    /** The finished-offer body; locked shows [LOCKED_TEXT], which names nothing. */
    internal fun tmpFinishedBody(label: String, locked: Boolean): String =
        if (locked) LOCKED_TEXT else "$label has finished. Open it, or close it when you're done."

    /**
     * S5 finished-offer notification (PLAN decision 5): a temporary pane the app opened has finished.
     * Uses the shared [ATTENTION] channel and respects [allowed] and [Vaults.locked]. It carries no
     * action or Reply (the offer lives in the origin chat), and tapping it opens the exact pane on its
     * exact server through [openIntent]. Its own tag, per server and exact tab, keeps it from
     * overwriting a normal done or needs-you alert for the same pane. Fires once per offer; the caller
     * owns the one-shot trigger and never this function.
     */
    fun tmpPaneFinished(ctx: Context, serverId: String, serverLabel: String, paneId: String, tabId: String, label: String) =
        com.billmongan.herdrdroid.store.Vaults.whenKnown { tmpPaneFinishedNow(ctx, serverId, serverLabel, paneId, tabId, label) }

    private fun tmpPaneFinishedNow(ctx: Context, serverId: String, serverLabel: String, paneId: String, tabId: String, label: String) {
        if (!allowed(ctx)) return
        val locked = com.billmongan.herdrdroid.store.Vaults.locked()
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tmpFinishedTitle(serverLabel, label, locked))
            .setContentText(tmpFinishedBody(label, locked))
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .build()
        runCatching {
            post(ctx, TMP_OFFER_ID, n, tmpOfferTag(serverId, tabId))
        }
    }

    /** The exact namespaced tag of one finished-offer notification, shared by post and clear. */
    internal fun tmpOfferTag(serverId: String, tabId: String): String = "$TMP_OFFER_TAG|$serverId|$tabId"

    /**
     * Clears exactly the one finished-offer notification for ([serverId], [tabId]) and nothing
     * else: the same tag and fixed id [tmpPaneFinished] posted with. Callers perform the exact
     * identity authorization (confirmed Keep, Close, or registry pruning) before calling; this
     * only cancels by tag+id and never posts, retries, or applies timeout policy.
     */
    fun clearTmpOffer(ctx: Context, serverId: String, tabId: String) {
        runCatching {
            NotificationManagerCompat.from(ctx).cancel(tmpOfferTag(serverId, tabId), TMP_OFFER_ID)
        }
    }

    /**
     * A usage limit passed 80% or 95%, or reset. 2.2.33: a line in the quiet summary, unless the user set the
     * channel to sound: then one notification per agent and limit, as before. A channel turned off stays off.
     */
    fun usage(ctx: Context, serverId: String, agentKey: String, label: String, title: String, text: String) {
        if (!allowed(ctx)) return
        val importance = ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(USAGE)?.importance
            ?: NotificationManager.IMPORTANCE_LOW
        if (importance == NotificationManager.IMPORTANCE_NONE) return
        if (importance < NotificationManager.IMPORTANCE_DEFAULT) {
            QuietSummary.add(ctx, "usage|$serverId|$agentKey|$label", "$title · $text")
            return
        }
        val open = PendingIntent.getActivity(ctx, ("usage|$serverId").hashCode(), Intent(ctx, MainActivity::class.java)
            .putExtra(EXTRA_SERVER, serverId).putExtra("usage", true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, USAGE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            // Asked for by the user, so quiet hours treat it as something followed.
            .setSilent(AlertRules.silent(ctx, AlertKind.FOLLOWED))
            .build()
        runCatching { post(ctx, ("usage|$serverId|$agentKey|$label").hashCode(), n) }
    }

    const val BUDGET_LEAVE = "herdrdroid.BUDGET_LEAVE"
    private fun budgetTag(serverId: String, paneId: String) = "herdrdroid.budget|$serverId|$paneId"

    /** 2.3.2: a per task quota limit stopped an agent. Continue opens its chat; Leave stopped ends the limit. */
    fun budget(ctx: Context, serverId: String, serverLabel: String, paneId: String, agent: String, title: String) {
        if (!allowed(ctx)) return
        val open = openIntent(ctx, serverId, paneId)
        val leave = PendingIntent.getBroadcast(ctx, budgetTag(serverId, paneId).hashCode(),
            Intent(ctx, ActionReceiver::class.java).setAction(BUDGET_LEAVE).setData(android.net.Uri.fromParts("budget", "$serverId|$paneId", null))
                .putExtra(EXTRA_SERVER, serverId).putExtra(EXTRA_PANE, paneId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText("$agent on $serverLabel")
            .setContentIntent(open)
            .addAction(0, "Continue", open)
            .addAction(0, "Leave stopped", leave)
            .setAutoCancel(true)
            .setSilent(AlertRules.silent(ctx, AlertKind.FOLLOWED))
            .build()
        runCatching { post(ctx, 0, n, budgetTag(serverId, paneId)) }
    }

    fun clearBudget(ctx: Context, serverId: String, paneId: String) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(budgetTag(serverId, paneId), 0) }
    }

    /** Whether this pane's alert is still showing (2.2.2): not tapped (it cancels itself) or dismissed. */
    fun isShowing(ctx: Context, serverId: String, paneId: String): Boolean = runCatching {
        val m = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return false
        m.activeNotifications.any { it.id == id(serverId, paneId) }
    }.getOrDefault(false)

    /**
     * 2.2.20: removes the pane's alert if it says the agent waits on you, and starts its grouping afresh. An
     * error, or the outcome of an answer tapped on the alert, shares the pane's id and stays.
     */
    internal fun withdrawWaiting(ctx: Context, serverId: String, paneId: String) {
        AlertGrouping.clear("$serverId|$paneId")
        val shown = runCatching {
            ctx.getSystemService(NotificationManager::class.java).activeNotifications
                .firstOrNull { it.id == id(serverId, paneId) && it.tag == null }?.notification?.extras?.getString(EXTRA_CARD_KIND)
        }.getOrNull()
        if (shown == CARD_ACTIONABLE || shown == CARD_WAITING) clear(ctx, serverId, paneId)
    }

    fun clear(ctx: Context, serverId: String, paneId: String) {
        AlertGrouping.clear("$serverId|$paneId")
        val gone = id(serverId, paneId)
        buttonsLeave(ctx, gone)
        withButtons.remove(gone)
        NotificationManagerCompat.from(ctx).cancel(gone)
    }

    /** Opens the exact pending prompt in the app. There are no answer buttons or routing IDs. */
    fun hermesPrompt(ctx: Context, openKey: String, text: String): Boolean {
        if (!allowed(ctx)) return false
        // 2.2.12 crash fix: building the notification can fail too (a context that is going away), so it
        // sits inside the same guard as posting it.
        return runCatching {
            val shown = if (com.billmongan.herdrdroid.store.Vaults.locked()) LOCKED_TEXT else "$text Open HerdrDroid to answer."
            val i = Intent(ctx, MainActivity::class.java)
                .setData(android.net.Uri.Builder().scheme("herdrdroid").authority("hermes-prompt")
                    .appendPath(openKey).build())
                .putExtra(EXTRA_HERMES_QUESTION, openKey)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val open = PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, ATTENTION)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Hermes needs you")
                .setContentText(shown)
                .setStyle(NotificationCompat.BigTextStyle().bigText(shown))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setSilent(AlertRules.silent(ctx, AlertKind.NEEDS_YOU))
                .build()
            post(ctx, 0, n, "hermes-prompt:$openKey")
        }.getOrDefault(false)
    }

    fun clearHermesPrompt(ctx: Context, openKey: String) {
        runCatching { NotificationManagerCompat.from(ctx).cancel("hermes-prompt:$openKey", 0) }
    }

    /**
     * 2.2.33: [count] requests of [agent] wait in the approval queue. The same sound as a question, but no command, no
     * summary and no button: they are read and answered in the app. [paneId]: the chat it opens; without one, the list.
     */
    internal fun asks(ctx: Context, serverId: String, serverLabel: String, paneId: String?, tag: String, agent: String, count: Int, locked: Boolean) =
        com.billmongan.herdrdroid.store.Vaults.whenKnown { asksNow(ctx, serverId, serverLabel, paneId, tag, agent, count, locked) }

    private fun asksNow(ctx: Context, serverId: String, serverLabel: String, paneId: String?, tag: String, agent: String, count: Int, locked: Boolean) {
        if (!allowed(ctx)) return
        val hide = locked || com.billmongan.herdrdroid.store.Vaults.locked()
        val text = if (hide) LOCKED_TEXT else (if (count == 1) "A command waits" else "$count commands wait") + " for your approval. Open the chat to read and answer."
        val open = if (paneId != null) openIntent(ctx, serverId, paneId) else PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_QUESTIONS, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun builder() = NotificationCompat.Builder(ctx, ATTENTION).setSmallIcon(R.drawable.ic_notify).setColor(Palette.Orange.toArgb())
        runCatching {
            post(ctx, 0, builder()
                .setContentTitle(if (hide) "HerdrDroid is locked" else "$agent needs you · $serverLabel")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(builder().setContentTitle("HerdrDroid").setContentText("An approval is waiting").build())
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setSilent(AlertRules.silent(ctx, AlertKind.NEEDS_YOU))
                .build(), "ask-queue:$tag")
        }
    }

    internal fun clearAsks(ctx: Context, tag: String) { runCatching { NotificationManagerCompat.from(ctx).cancel("ask-queue:$tag", 0) } }

    private val summaryRequest = java.util.concurrent.atomic.AtomicInteger()

    internal fun summaryChoice(prompt: com.billmongan.herdrdroid.herdr.Prompt): Choice? {
        // A generic command notice leaves the user no way to review the request here.
        if (proposesCommand(prompt.question)) return null
        if (prompt.terminalReview || prompt.historyReviewOnly || prompt.clipped || prompt.guardedShortcutApproval ||
            prompt.openCodeForm || riskOf(prompt) != com.billmongan.herdrdroid.questions.Risk.LOW) return null
        return approvalChoices(prompt).allow?.takeUnless {
            com.billmongan.herdrdroid.herdr.approvesFromNowOn(it) ||
                com.billmongan.herdrdroid.herdr.blockedChoiceReason(it) != null
        }
    }

    /** 2.2.18: the waiting summary notification with a lock-screen Approve action for a LOW-risk,
     * non-approve-from-now-on entry whose exact origin token is supplied by [originFor]. */
    internal fun waitingSummary(
        ctx: Context,
        agg: QuestionsAggregator,
        locked: Boolean = com.billmongan.herdrdroid.store.Vaults.locked(),
        originFor: (com.billmongan.herdrdroid.questions.QuestionEntry) -> String? = { null },
        /** 2.2.33: approvals in the servers' queues: counted, never named, and with no button. */
        queued: Int = 0,
        /** 2.2.33: finished agents whose message asks you something, a line for each. */
        asked: List<String> = emptyList(),
        /** 2.3.7: total list count when supplied by the app, so the notification matches the Waiting on you list. */
        totalCount: Int? = null,
    ): android.app.Notification? {
        if (!allowed(ctx)) return null
        val count = totalCount ?: (agg.openCount() + queued + asked.size)
        WaitingTileState.asked = asked.size
        WaitingTileState.aggregator = agg
        WaitingTileState.queued = queued
        WaitingTileState.total = totalCount
        WaitingTileState.count = count
        if (count == 0) {
            clearWaiting(ctx)
            return null
        }
        val entries = agg.inboxEntries()
        val publicText = WaitingTile.tileLabel(count)
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_QUESTIONS, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Numbered entries, and a proposed command contributes only the generic notice: its text
        // (which may carry a token) never goes on the lock screen.
        val inQueue = if (queued == 0) emptyList() else listOf(if (queued == 1) "1 approval in the queue" else "$queued approvals in the queue")
        val privateText = if (locked) LOCKED_TEXT else (entries.mapIndexed { index, e ->
            if (proposesCommand(e.prompt?.question.orEmpty())) return@mapIndexed COMMAND_NOTICE
            val pane = e.source.pane
            // Release audit M1 (2.2.17): masked before it is cut, like every other command view.
            val text = e.prompt?.parts?.command?.trim() ?: e.prompt?.question ?: ""
            val cmd = (if (e.prompt?.junieDialog == true || e.prompt?.freehandPicker == true) maskDialogText(text) else redactCommandText(text)).take(80)
            val number = if (entries.size == 1) "" else "#${index + 1} "
            "$number${pane.agentName ?: "agent"} · ${e.source.serverLabel}: $cmd"
        } + asked + inQueue).joinToString("\n").ifBlank { publicText }
        // 2.2.18: a lock-screen Approve only for a LOW-risk, non-approve-from-now-on entry with an exact
        // verified origin token. HIGH items, standing approvals and unbound entries open the card instead.
        // hd2218-lows-4 L3: the three action slots go to the first rows that can be approved, and each
        // title names the row's own #N in the text above, so a button never points at another row.
        val actions = if (locked || Build.VERSION.SDK_INT < 31) emptyList() else entries.asSequence().mapIndexedNotNull { index, e ->
            if (e.prompt?.let(::summaryChoice) == null) return@mapIndexedNotNull null
            val origin = originFor(e)?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            val pane = e.source.pane
            // Keep the answer and question in memory. The receiver only gets an opaque lookup token.
            val i = Intent(ctx, ActionReceiver::class.java)
                .forButton(e.source.serverId, pane.id, 10, "summary", origin)
                .putExtra(EXTRA_SERVER, e.source.serverId).putExtra(EXTRA_PANE, pane.id)
                .putExtra("origin", origin)
            val pi = PendingIntent.getBroadcast(
                ctx, summaryRequest.incrementAndGet(), i,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = if (entries.size == 1) "Approve" else "Approve #${index + 1}"
            NotificationCompat.Action.Builder(0, title, pi)
                .setAuthenticationRequired(true)
                .build()
        }.take(MAX_ALERT_BUTTONS).toList()
        val publicVersion = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("HerdrDroid")
            .setContentText(publicText)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        val builder = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("$count waiting")
            .setContentText(publicText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(privateText))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
        actions.forEach { builder.addAction(it) }
        builder.extend(NotificationCompat.WearableExtender().apply { actions.forEach { addAction(it) } })
        return builder.build()
    }

    /** 2.2.17: drop the summary notification. */
    internal fun clearWaiting(ctx: Context) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(WAITING_NOTIFICATION_ID) }
    }

    /** 2.2.18: post the waiting summary notification (false when notifications are off). */
    internal fun postWaiting(
        ctx: Context,
        agg: QuestionsAggregator,
        locked: Boolean = com.billmongan.herdrdroid.store.Vaults.locked(),
        originFor: (com.billmongan.herdrdroid.questions.QuestionEntry) -> String? = { null },
        queued: Int = 0,
        asked: List<String> = emptyList(),
        totalCount: Int? = null,
    ): Boolean {
        val n = waitingSummary(ctx, agg, locked = locked, originFor = originFor, queued = queued, asked = asked, totalCount = totalCount) ?: return false
        return post(ctx, WAITING_NOTIFICATION_ID, n)
    }

    /**
     * The alert after a button was tapped (1.4.2): it says what is being sent, with no buttons, so a
     * second tap can't race the first; the app replaces it with the outcome or clears it. 2.2.33: an answer that
     * [failed] sounds, so it isn't taken for one that went through.
     */
    fun sending(ctx: Context, serverId: String, paneId: String, title: String, text: String, failed: Boolean = false) {
        if (!allowed(ctx)) return
        val n = NotificationCompat.Builder(ctx, ATTENTION)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent(ctx, serverId, paneId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(!failed)
            .setSilent(!failed || AlertRules.silent(ctx, AlertKind.FAILED_SEND))
            .build()
        runCatching { post(ctx, id(serverId, paneId), n) }
    }
}

/** Receives a notification button and passes it to the app, which answers in the pane. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == QuietSummary.SWIPED) return QuietSummary.clear(context)
        val server = intent.getStringExtra(Notify.EXTRA_SERVER) ?: return
        val pane = intent.getStringExtra(Notify.EXTRA_PANE) ?: return
        if (intent.action == Reminders.ACTION) return Reminders.fire(context, server, pane)
        if (intent.action == Notify.BUDGET_LEAVE) return com.billmongan.herdrdroid.TaskBudgets.leave(context, server, pane)
        if (intent.action == Notify.ALERT_GONE) return Notify.alertGone(server, pane)
        // 2.2.17: only mark the prompt answered after the answer is actually accepted.
        val answeredIdentity = intent.getStringExtra("identity").orEmpty()
        val origin = intent.getStringExtra("origin").orEmpty()
        if (intent.getBooleanExtra("reply", false)) {
            val text = androidx.core.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_REPLY)?.toString()?.trim()
            val labels = intent.getStringArrayExtra("cLabels").orEmpty()
            val at = labels.indexOf(text)
            val typedRow = intent.getStringExtra("typedRow").orEmpty()
            val taken = if (typedRow.isNotEmpty()) {
                // The merged "Type an answer or chat about this" (2.1.4): typed through its row after the app's checks.
                !text.isNullOrEmpty() && AppBus.emit(NotifyAction(server, pane, text, true, intent.getStringExtra("question").orEmpty(),
                    label = intent.getStringExtra("label").orEmpty(), agent = intent.getStringExtra("agent"), isReply = true,
                    options = intent.getStringExtra("options").orEmpty(), identity = intent.getStringExtra("identity").orEmpty(), typedRow = typedRow, origin = origin))
            } else if (at >= 0) {
                // A quick reply that is one of the agent's choices: answer with that choice's keys,
                // checked against the same question, like the choice buttons.
                AppBus.emit(NotifyAction(server, pane, intent.getStringArrayExtra("cKeys")?.getOrNull(at).orEmpty(),
                    intent.getBooleanArrayExtra("cEnter")?.getOrNull(at) ?: false, intent.getStringExtra("question").orEmpty(),
                    label = text.orEmpty(), agent = intent.getStringExtra("agent"),
                    options = intent.getStringExtra("options").orEmpty(), identity = intent.getStringExtra("identity").orEmpty(),
                    origin = origin))
            } else if (!text.isNullOrEmpty()) {
                // OpenCode's question (2.1.2): the reply carries the question it answers, for the app to check.
                val question = intent.getStringExtra("question") ?: intent.getStringExtra("customQuestion")
                AppBus.emit(NotifyAction(server, pane, text, true, question.orEmpty(), agent = intent.getStringExtra("agent"),
                    isReply = true, options = intent.getStringExtra("options").orEmpty(), identity = intent.getStringExtra("identity").orEmpty(), origin = origin))
            } else false
            if (taken && answeredIdentity.isNotEmpty()) AlertGrouping.answered("$server|$pane", answeredIdentity)
            if (!taken && !text.isNullOrEmpty())
                Notify.sending(context, server, pane, "Open HerdrDroid to answer", "The app could not receive the reply. Tap to open it.", failed = true)
            return
        }
        val label = intent.getStringExtra("label").orEmpty()
        val taken = AppBus.emit(
            NotifyAction(
                server, pane, intent.getStringExtra("keys").orEmpty(), intent.getBooleanExtra("enter", false),
                intent.getStringExtra("question").orEmpty(), label = label, agent = intent.getStringExtra("agent"), isKey = intent.getBooleanExtra("isKey", false),
                options = intent.getStringExtra("options").orEmpty(), identity = intent.getStringExtra("identity").orEmpty(), origin = origin,
            ),
        )
        if (taken && answeredIdentity.isNotEmpty()) AlertGrouping.answered("$server|$pane", answeredIdentity)
        if (!taken) Notify.sending(context, server, pane, "Open HerdrDroid to answer", "The app wasn't running, so the answer wasn't sent. Tap to open it.", failed = true)
    }
}

/**
 * Keeps HerdrDroid running while it watches agents, or only keeps its connection (2.2.32), in the
 * background; the view model does the work. Shown as a quiet notification; stopped from Settings or
 * when the app disconnects.
 */
class WatchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notify.channels(this)
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, Notify.WATCHING)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(intent?.getStringExtra("title") ?: "Watching your agents")
            .setContentText(intent?.getStringExtra("text") ?: "HerdrDroid will tell you when one needs you or finishes.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        // Android can refuse it (2.2.32): the day's time for this kind of service is used up.
        running = runCatching { ServiceCompat.startForeground(this, 7, n, type) }
            .onFailure { com.billmongan.herdrdroid.diag.DiagLog.log("link", "background service refused (${it.javaClass.simpleName})") }.isSuccess
        starting = false
        if (stopWanted) {
            stopWanted = false
            running = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        if (!running) stopSelf()
        return START_NOT_STICKY
    }

    /**
     * Android 15 and later: the service's time is up (6 hours in 24 for an app that targets Android 15), and it must
     * stop within seconds or the app is crashed. The app compiles against Android 14, which has no such method to
     * override; Android still calls this one, by its name and parameters.
     */
    @androidx.annotation.Keep
    @Suppress("unused", "UNUSED_PARAMETER")
    fun onTimeout(startId: Int, fgsType: Int) {
        com.billmongan.herdrdroid.diag.DiagLog.log("link", "background service time limit reached")
        timedOut = true
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        /** The service is in the foreground state, so Android lets the app go on behind. */
        var running by androidx.compose.runtime.mutableStateOf(false)
            internal set
        /** Android ended it for its time limit since the app was last left. */
        var timedOut by androidx.compose.runtime.mutableStateOf(false)
            internal set

        fun start(ctx: Context, text: String, title: String? = null) {
            val i = Intent(ctx, WatchService::class.java).putExtra("text", text).putExtra("title", title)
            stopWanted = false
            if (runCatching { ContextCompat.startForegroundService(ctx, i) }.isSuccess && !running) starting = true
        }

        /**
         * 2.3.2: Android crashes the app when a service that was asked for is stopped before it called startForeground,
         * as when a server is left just after it opened. Such a stop waits for that call.
         */
        private var starting = false
        private var stopWanted = false

        fun stop(ctx: Context) {
            if (starting) { stopWanted = true; return }
            running = false // Before onDestroy says so: a start right after this one has to count as starting.
            ctx.stopService(Intent(ctx, WatchService::class.java))
        }
    }
}
