package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState

/*
 * 2.2.33 (the user: "read the whole question and present it in a card and respond correctly"): pi's permission prompt
 * for a command taller than the pane. pi (1.10.0) cuts the dialog at the bottom, choices included, and no key scrolls it.
 * The session log holds the whole command. The card shows it once every row on the screen is that command's text, in order.
 *
 * Keys, seen live: the highlight starts on Yes and does not wrap, so Up then Enter is Yes from either row (with a lost Up it
 * can only be No), and Esc is No. Neither depends on where the highlight is, which the screen does not show.
 */

/** A shell command that pi's log has open: no result yet. */
internal class PiCall(val id: String, val command: String)

internal const val PI_YES = "pi-yes"
internal const val PI_NO = "pi-no"
internal const val PI_CUT_TITLE = "pi asks for an answer; part of its prompt is off screen, so answer it in Terminal"
internal const val PI_LOG_NOTE = "The pane shows only a part of this command. The rest is from pi's log, and the part on the screen matches it."
internal const val PI_BELOW_NOTE = "The end of this prompt and its choices are below the pane, and the app has not read them in pi's log. You can deny it here. To approve it, read the rest in the terminal."
internal const val PI_ABOVE_NOTE = "The start of this prompt is above the pane, and the app has not read it in pi's log. You can deny it here. To approve it, read the rest in the terminal."

/** The commands [items] has open. Empty when one of them can't be read whole: that one may be the one on the screen. */
internal fun piCalls(items: List<Item>?): List<PiCall> {
    val open = items.orEmpty().filterIsInstance<ToolItem>().filter { it.state == ToolState.RUNNING && it.name == "bash" }
    val read = open.mapNotNull { call ->
        val command = runCatching { org.json.JSONObject(call.input.orEmpty()).get("command") as? String }.getOrNull()
        if (call.id == null || command.isNullOrBlank()) null else PiCall(call.id, command)
    }
    return if (read.size == open.size) read else emptyList()
}

internal fun isPiCut(card: Prompt?): Boolean = card != null && card.terminalReview && card.question == PI_CUT_TITLE

/**
 * [card], when it is a pi prompt that is partly off screen, with what [calls] adds: the whole command with Yes and No when
 * exactly one of them is on the screen, else what shows, with only a way to deny it.
 */
internal fun withPiLog(card: Prompt?, calls: List<PiCall>): Prompt? {
    if (card == null || !isPiCut(card)) return card
    val shown = card.parts?.command.orEmpty().lines()
    val whole = calls.mapNotNull { call -> piHeading(card, shown, call.command)?.let { call to it } }.singleOrNull()
    if (whole != null) {
        val (call, heading) = whole
        return Prompt("$heading\n${call.command}", listOf(Choice("Yes", PI_YES, false), Choice("No", PI_NO, false)), piCall = call.id,
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.COMMAND, call.command), QBlock(QKind.TEXT, PI_LOG_NOTE))))
    }
    val title = "pi asks for an answer; part of its prompt is off screen"
    return Prompt(title, listOf(Choice("Deny (Esc)", PI_NO, false)), piCall = "",
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, title), QBlock(QKind.COMMAND, shown.joinToString("\n")),
            QBlock(QKind.TEXT, if (card.topOffScreen) PI_ABOVE_NOTE else PI_BELOW_NOTE))))
}

internal fun piKeys(p: Prompt, choice: Choice): List<String>? = when {
    choice !in p.choices -> null
    choice.keys == PI_YES && !p.piCall.isNullOrEmpty() -> listOf("up", "enter")
    choice.keys == PI_NO -> listOf("esc")
    else -> null
}

private val PI_SHELL_TITLE = Regex("""Run this shell command\?(?: \(.+\))?""")
private const val PI_TITLE_ROWS = 10
/** Fewer characters than this at the end of a command do not tell it from another one. */
private const val PI_TAIL_CHARS = 40

/** The heading of the prompt on [card] when its rows are [command]'s, else null. */
private fun piHeading(card: Prompt, shown: List<String>, command: String): String? {
    val text = command.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "   ")
    // Text that a terminal draws elsewhere, or not at all, can't be compared with the screen.
    if (text.any { it != '\n' && (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) }) return null
    val region = card.region.orEmpty()
    val width = region.lastOrNull { PI_TOP_RULE.matches(it) }?.trimEnd()?.length?.minus(2)
    val end = text.trimEnd().length
    if (card.topOffScreen) {
        // The choices show: they must be exactly this confirm's two.
        val options = region.dropLastWhile { it.isBlank() }.takeLastWhile { it.isNotBlank() }.map { it.trimEnd() }
        if (options != listOf(" → Yes", "   No") && options != listOf("   Yes", " → No")) return null
        val rows = shown.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        if (rows.isEmpty()) return null
        val starts = generateSequence(text.indexOf(rows[0])) { at -> text.indexOf(rows[0], at + 1) }.takeWhile { it >= 0 }
            .filter { it == 0 || text[it - 1] == '\n' || text[it - 1] == ' ' && rows[0][0] != ' ' }
        return "Run this shell command?".takeIf { starts.any { at -> follow(rows, text, at, width)?.let { it >= end && (at == 0 || it - at >= PI_TAIL_CHARS) } == true } }
    }
    // The first choice can still show, under a blank row, and then the command ends over it.
    val above = region.dropLastWhile { it.isBlank() }.dropLast(1).dropLastWhile { it.isBlank() }
    val yes = above.lastOrNull()?.trim()?.removePrefix("→ ") == "Yes" && above.getOrNull(above.size - 2)?.isBlank() == true
    val rows = (if (yes && shown.last().trim() == "Yes") shown.dropLast(1) else shown).dropLastWhile { it.isBlank() }
    for (n in 1..minOf(PI_TITLE_ROWS, rows.size - 1)) {
        val heading = rows.take(n).joinToString(" ") { it.trim() }
        if (!PI_SHELL_TITLE.matches(heading)) continue
        val at = follow(rows.drop(n), text, 0, width) ?: continue
        if (!yes || at >= end) return heading
    }
    return null
}

/** Where [rows], as pi wrapped them [width] columns wide, end in [text] when they start at [from]; null when they are not its text. */
private fun follow(rows: List<String>, text: String, from: Int, width: Int?): Int? {
    var at = from
    for (row in rows) {
        if (row.isBlank()) {
            while (at < text.length && text[at] == ' ') at++
            if (at < text.length && text[at] != '\n') return null
            at++
            continue
        }
        if (at >= text.length || !text.startsWith(row, at)) return null
        at += row.length
        val gap = at
        while (at < text.length && text[at] == ' ') at++
        if (at >= text.length) continue
        if (text[at] == '\n') { at++; continue }
        // pi goes on in the next row only when the next word has no room in this one.
        val word = text.substring(at).takeWhile { it != ' ' && it != '\n' }
        if (width != null && (row + word).all { it in ' '..'~' } && row.length + (at - gap) + word.length <= width) return null
    }
    return minOf(at, text.length)
}

private val PI_SHELL_FAILED = Regex("""Command (?:exited with code|timed out|aborted)""")

/** What pi's log says against the answer that was given to call [id]; null when it agrees, [PI_WAITS] when it says nothing yet. */
internal fun piTook(items: List<Item>, id: String, yes: Boolean): String? {
    val call = items.lastOrNull { it is ToolItem && it.id == id } as? ToolItem ?: return PI_WAITS
    return when (call.state) {
        ToolState.RUNNING -> PI_WAITS
        ToolState.OK -> if (yes) null else "Check the terminal: you chose No, but pi's log says that the command ran."
        ToolState.ERROR -> if (yes && !PI_SHELL_FAILED.containsMatchIn(call.out.orEmpty())) "Check the terminal: you chose Yes, but pi's log says that the command did not run." else null
    }
}
internal const val PI_WAITS = "waits"
internal const val PI_NO_UNSEEN = "The prompt closed, but pi's log does not show yet that the command was refused. Check the terminal."
