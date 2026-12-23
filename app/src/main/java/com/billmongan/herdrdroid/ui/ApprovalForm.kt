package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_WHOLE
import com.billmongan.herdrdroid.questions.AskHeld
import com.billmongan.herdrdroid.questions.AskHint
import com.billmongan.herdrdroid.questions.AskItem
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.questions.askConfirmWhy
import com.billmongan.herdrdroid.questions.inert
import com.billmongan.herdrdroid.questions.inertLine

/*
 * 2.2.33: the approval queue's requests as questions with choices, like an agent's own question with several parts: one
 * page for each, then a review, Send, and only then the code. The same form is in a chat and on the questions page.
 * Everything on it comes from the queue's own list and is drawn as plain characters ([inert]).
 */

/** [rows] as a form at [place]. [held]: answers that wait for the connection. [maxHeight]: where the page around it does not scroll. */
@Composable
internal fun ApprovalForm(vm: AppViewModel, place: String, rows: List<AskRow>, held: List<AskHeld>, maxHeight: Dp? = null) {
    val batch = vm.waiting.batch
    val asked = batch.asked(rows)
    val putOff = batch.putOff(rows)
    val results = batch.resultsAt(place)
    val coding = batch.pendingAt(place)
    if (asked.isEmpty() && putOff.isEmpty() && results.isEmpty() && coding.isEmpty() && held.isEmpty()) return
    /** Long commands that were on the screen from their first line to their last. */
    val read = remember { mutableStateMapOf<String, Boolean>() }
    val scroll = rememberScrollState()
    val details = rememberScrollState()
    Column((if (maxHeight == null) Modifier else Modifier.heightIn(max = maxHeight).verticalScroll(scroll)).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("ask-form"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (results.isNotEmpty()) FormCard(null, announce = true) {
            Title(if (coding.isEmpty()) "What came of your answers" else "Done so far")
            results.forEach { r -> key(r.row.key) {
                Text("${vm.waiting.chat.nameOf(r.row)}: ${inertLine(r.row.item.summary)}", color = Palette.Muted, fontSize = 13.sp)
                Text(r.text, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("ask-result"))
            } }
            if (coding.isEmpty() && !batch.settled(results)) TextButton(onClick = batch::closeResults, modifier = Modifier.testTag("ask-results-close")) { Text("Close") }
        }
        held.forEach { h -> key(h.row.key) { FormCard(null) {
            Text(inertLine(h.row.item.summary), color = Palette.Ink, fontSize = 14.sp)
            Text("Not connected. Your ${if (h.approve) "yes" else "no"} is kept and goes out when the app is connected again, if the request is still the same.",
                color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-held"))
            OutlinedButton(onClick = { vm.waiting.chat.cancelHold(h.row) }, modifier = Modifier.testTag("ask-cancel")) { Text("Take it back") }
        } } }
        if (coding.isNotEmpty()) {
            val server = coding.first().row
            val more = coding.map { it.row.serverId to it.row.serverLabel }.distinct().drop(1).map { it.second }
            key(server.serverId) { FormCard("code") { CodePage(server.serverLabel, coding.count { it.row.serverId == server.serverId }, more, batch.busy, batch.codeNote, batch::code, batch::stopCode) } }
        } else if (asked.isNotEmpty()) {
            val page = batch.page(place, asked)
            val row = asked.getOrNull(page)
            val shown = batch.picked(asked)
            // An answer that comes to the review, or changes on it, is not sent by a tap that was on its way.
            FormCard(row?.key ?: shown.map { it.row.key to it.approve }) {
                LaunchedEffect(place, row?.noteKey) { batch.look(place, row) }
                LaunchedEffect(row?.key) { if (maxHeight != null) scroll.scrollTo(0) }
                if (row == null) ReviewPage(vm, asked) { batch.turn(place, asked, it) }
                else key(row.key) { QuestionPage(vm, row, page, asked.size, read, details) { batch.choose(place, asked, row, it) } }
                Steps(page, asked.size, batch.busy, { batch.turn(place, asked, it) }) {
                    val n = shown.size
                    val any = asked.any { batch.pickOf(it) != null }
                    Button(onClick = { if (batch.picked(asked) == shown) batch.send(place, asked) }, enabled = any && !batch.busy, shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("ask-send")) {
                        Text(if (batch.busy) "Sending…" else if (n == 0 && any) "Done" else if (n == 1) "Send 1 answer" else "Send $n answers", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        putOff.forEach { r -> key(r.key) {
            Text("Not now: ${inertLine(r.item.summary)}", color = Palette.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Answer it after all") { batch.askAgain(listOf(r)) }
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 14.dp).testTag("ask-put-off"))
        } }
    }
}

/** [identity]: what a tap on it means now; a page that has just come takes no tap that was meant for the one before. */
@Composable
private fun FormCard(identity: Any?, announce: Boolean = false, content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = RoundedCornerShape(18.dp), color = Palette.Card, border = if (identity == null) BorderStroke(1.dp, Palette.Line) else BorderStroke(2.dp, Palette.Orange),
    modifier = Modifier.fillMaxWidth().tapsOnlyAtRest(identity ?: Unit).let { if (announce) it.semantics { liveRegion = LiveRegionMode.Polite } else it },
) { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) }

@Composable
private fun Title(text: String) = Text(text, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() }.testTag("ask-title"))

/** One request as a question: the question first, then what it does and why, the recommendation, the command (which
 *  scrolls), and the three answers, which stay where they are. */
@Composable
private fun QuestionPage(vm: AppViewModel, row: AskRow, page: Int, of: Int, read: MutableMap<String, Boolean>, details: ScrollState, onPick: (AskPick) -> Unit) {
    val waiting = vm.waiting
    val item = row.item
    val name = waiting.chat.nameOf(row)
    val note = waiting.noteOf(row)
    val whole = waiting.wholeOf(row)
    val busy = waiting.batch.busy || waiting.busy(row)
    val pick = waiting.batch.pickOf(row)
    val private = item.command.isBlank()
    val long = item.cut || longCommand(item.command)
    val hidden = waiting.hidden(row)
    val hint = waiting.hintOf(row)
    val suggested = hint?.let { suggestedText(it, item, name) }
    /** The tool takes a yes only in a terminal, or the whole command can be read only there. */
    val terminal = hidden || item.cut && whole == null && note == ASK_NO_WHOLE
    var open by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf(false) }
    fun show() { open = true; if (item.cut && whole == null) waiting.openWhole(row) }
    Title(if (of == 1) "Your approval" else "Question ${page + 1} of $of")
    WaitingHead(row.agentName, row.serverLabel, row.since, System.currentTimeMillis())
    // 2.3.0: the question itself, first and large, naming the agent and the server.
    Text("May $name run this once on ${row.serverLabel}?", color = Palette.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() }.testTag("ask-question"))
    Text(inertLine(item.summary).ifBlank { "It asks to run a command." }, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.testTag("ask-summary"))
    if (item.reason.isNotBlank()) Text("Why it asks: ${inertLine(item.reason)}", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-reason"))
    RecommendLine(hint, item, name)
    // Only the details scroll; the answers below stay put.
    Column(Modifier.fillMaxWidth().heightIn(max = DETAILS_HEIGHT).verticalScroll(details).testTag("ask-details"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-note")) }
        if (private) Text("The command is not shown, because the pane is private.", color = Palette.Muted, fontSize = 13.sp)
        else {
            val all = !long || open
            if (all && whole == null) Text(if (note == null) "Reading the whole command…" else "Only the start of the command is known here.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-reading"))
            else CommandText(if (all) whole.orEmpty() else item.command, if (all) Int.MAX_VALUE else SHORT_LINES, Modifier.onceSeen(open) { if (all) read[row.key] = true })
            if (long) TextButton(onClick = { if (open) open = false else show() }, modifier = Modifier.testTag("ask-show")) { Text(if (open) "Show less" else "Show the whole command") }
        }
        Text(undoText(item.undo), color = if (item.undo == Undo.YES) Palette.Green else Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ask-undo"))
        WhereText(row, "ask-where")
        if (hidden) Text(ASK_MASKED, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-masked"))
        if (!waiting.fresh(row.serverId)) Text("Not connected. You can answer now; it goes out when the app is connected again.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-offline"))
        if (again && read[row.key] != true) Text("Read the command to its end, then tap Approve.", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-read-first"))
        if (hint != null) {
            if (hint.odd) Text(ODD_HINT, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggest-odd"))
            else if (hint.approve && pick == null) Text("Approve is suggested but not chosen for you here. Read the command and choose yourself.", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-not-marked"))
            Text(HINT_NOTE, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggest-note"))
        }
    }
    AnswerRows(terminal, name, row, busy, pick, suggested, hint, onPick, onTerminal = { waiting.chat.openTerminal(row) },
        onApprove = { if (!private && long && read[row.key] != true) { again = true; show() } else onPick(AskPick.YES) })
}

/** The line that says what the agent's own file recommends, and the words the recommended answer's button carries. */
@Composable
private fun RecommendLine(hint: AskHint?, item: AskItem, name: String) {
    val text = hint?.let { "Recommended: ${if (it.approve) "Approve" else "Deny"}. ${suggestedText(it, item, name)}" }
        ?: "No recommendation. Read the command and decide."
    Text(text, color = if (hint == null) Palette.Muted else Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.testTag("ask-recommend"))
}

/**
 * The three answers, in a fixed part under the scrolling details. At a font scale where they do not fit, a line says
 * how many are below the fold.
 */
@Composable
private fun AnswerRows(
    terminal: Boolean, name: String, row: AskRow, busy: Boolean, pick: AskPick?, suggested: String?, hint: AskHint?,
    onPick: (AskPick) -> Unit, onTerminal: () -> Unit, onApprove: () -> Unit,
) {
    var below by remember { mutableStateOf(false) }
    val view = LocalView.current
    Column(Modifier.fillMaxWidth().onGloballyPositioned { below = it.boundsInWindow().bottom > view.height }.testTag("ask-answers"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (below) Text("3 answers below", color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ask-answers-below"))
        val yes = suggested.takeIf { hint?.approve == true }
        if (terminal) AskChoice("Approve in a terminal", "It may run this once", false, !busy, "ask-terminal", "answer 1 of 3. Approve in a terminal for $name on ${row.serverLabel}", yes, onTerminal)
        else AskChoice("Approve", "It may run this once", pick == AskPick.YES, !busy, "ask-approve", "answer 1 of 3. Approve for $name on ${row.serverLabel}", yes) {
            onApprove()
        }
        AskChoice("Deny", "It is not run", pick == AskPick.NO, !busy, "ask-deny", "answer 2 of 3. Deny for $name on ${row.serverLabel}", suggested.takeIf { hint?.approve == false }) { onPick(AskPick.NO) }
        AskChoice("Not now", "Nothing is sent. It asks again later", pick == AskPick.LATER, !busy, "ask-later", "answer 3 of 3. Not now for $name on ${row.serverLabel}") { onPick(AskPick.LATER) }
    }
}

@Composable
private fun AskChoice(label: String, under: String?, chosen: Boolean, enabled: Boolean, tag: String, spoken: String, hint: String? = null, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick, enabled = enabled, shape = RoundedCornerShape(14.dp), border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) Palette.Blue else Palette.Line),
    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { selected = chosen; contentDescription = listOfNotNull(spoken, hint).joinToString(". ") }.testTag(tag),
) {
    Column(Modifier.weight(1f)) {
        Text(label, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        under?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp) }
        hint?.let { Text(it, color = Palette.Blue, fontSize = 12.5.sp, modifier = Modifier.testTag("ask-suggested")) }
    }
    if (chosen) Text("✓", color = Palette.Blue, fontSize = 16.sp, fontWeight = FontWeight.Bold)
}

/** Who suggests an answer, as the file says it, and why. A yes from the one that asks is no second opinion. */
private fun suggestedText(hint: AskHint, item: AskItem, name: String): String {
    val own = listOf(item.pane, item.agent, item.tab, name).any { inertLine(it).equals(hint.by, ignoreCase = true) }
    return "Suggested by ${if (own) "the agent that asks" else hint.by}: ${hint.reason}"
}
private const val HINT_NOTE = "A suggestion comes from a file on the server. The app can't check who wrote it."
private const val ODD_HINT = "The suggestion has characters that can't be seen or that look like other ones. Read it closely."

@Composable
private fun WhereText(row: AskRow, tag: String) = Text(
    listOfNotNull(row.item.cwd.takeIf { it.isNotBlank() }?.let { "Folder ${inertLine(it)}" }, "Computer ${inertLine(row.item.host).ifBlank { row.serverLabel }}").joinToString(" · "),
    color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag(tag))

/** Every answer once more, with the command it is for and why it needs a close look. */
@Composable
private fun ReviewPage(vm: AppViewModel, rows: List<AskRow>, onTurn: (Int) -> Unit) {
    val batch = vm.waiting.batch
    Title("Review your answers")
    Text("Nothing is sent until you tap Send. Tap an answer to change it.", color = Palette.Muted, fontSize = 13.sp)
    if (rows.any(batch::onlySuggested)) Text(HINT_NOTE, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggest-note"))
    rows.forEachIndexed { i, r -> key(r.key) {
        val pick = batch.pickOf(r)
        // The user may not have seen its page, so all of the command and its folder are here.
        val hint = if (batch.onlySuggested(r)) vm.waiting.hintOf(r) else null
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Change it") { onTurn(i) }.heightIn(min = 48.dp).padding(vertical = 4.dp).testTag("ask-review-row"),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(when (pick) { AskPick.YES -> "Approve"; AskPick.NO -> "Deny"; AskPick.LATER -> "Not now"; null -> "No answer yet" },
                color = if (pick == null) Palette.OrangeInk else Palette.Blue, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("ask-review-answer"))
            Text("${vm.waiting.chat.nameOf(r)} on ${r.serverLabel}: ${inertLine(r.item.summary)}", color = Palette.Ink, fontSize = 14.sp)
            hint?.let {
                Text(suggestedText(it, r.item, vm.waiting.chat.nameOf(r)), color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggested"))
                if (it.odd) Text(ODD_HINT, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggest-odd"))
                WhereText(r, "ask-review-where")
            }
            if (pick == AskPick.YES) {
                askConfirmWhy(r.item)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-why")) }
                if (r.item.command.isNotBlank()) CommandText(vm.waiting.wholeOf(r) ?: r.item.command, if (hint != null) Int.MAX_VALUE else SHORT_LINES, tag = "ask-review-command")
            }
        }
    } }
}

/** Back, Next, or on the review [send]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Steps(page: Int, of: Int, busy: Boolean, onTurn: (Int) -> Unit, send: @Composable () -> Unit) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    if (page > 0) OutlinedButton(onClick = { onTurn(page - 1) }, enabled = !busy, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("ask-back")) { Text("Back", fontSize = 14.sp) }
    if (page < of) OutlinedButton(onClick = { onTurn(page + 1) }, enabled = !busy, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("ask-next")) {
        Text(if (page + 1 == of) "Review" else "Next", fontSize = 14.sp)
    } else send()
}

/** The code for one server, asked for after Send. It goes out by itself with the sixth digit and is nowhere but in this field. */
@Composable
private fun CodePage(server: String, answers: Int, more: List<String>, busy: Boolean, note: String?, onCode: (String) -> Unit, onBack: () -> Unit) {
    var digits by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(busy) { if (!busy) focus.requestFocus() }
    KeepOffScreenshots()
    Title("Code for $server")
    Text("Type the 6 digits from your authenticator app. They send your ${if (answers == 1) "answer" else "$answers answers"} to $server." +
        if (more.isEmpty()) "" else " Then comes ${more.joinToString(" and ")}, with a code of its own.", color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("code-for"))
    note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("code-note")) }
    BasicTextField(
        digits, { typed ->
            val now = typed.filter { it in '0'..'9' }.take(CODE_DIGITS)
            if (now.length < CODE_DIGITS) digits = now else { digits = ""; onCode(now) }
        },
        enabled = !busy, singleLine = true, cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { password(); contentDescription = "6-digit code for $server, ${digits.length} of 6 typed" }.testTag("code-field"),
        decorationBox = { _ ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(CODE_DIGITS) { i ->
                    val next = i == digits.length && !busy
                    Box(Modifier.weight(1f).heightIn(min = 52.dp).background(Palette.Code, RoundedCornerShape(10.dp))
                        .border(if (next) 2.dp else 1.dp, if (next) Palette.Blue else Palette.Line, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                        Text(digits.getOrNull(i)?.toString().orEmpty(), color = Palette.Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        },
    )
    if (busy) Text("Sending…", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.polite())
    TextButton(onClick = onBack, enabled = !busy, modifier = Modifier.testTag("code-back")) { Text("Back to your answers") }
}

@Composable
private fun CommandText(text: String, lines: Int, seen: Modifier = Modifier, tag: String = "ask-command") {
    val shown = remember(text) { inert(text) }
    Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
        Text(commandText(shown), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono, maxLines = lines, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(8.dp).testTag(tag).then(seen))
    }
    GapNote(shown)
    if ("[masked]" in shown) Text("[masked] stands for a key, token or password.", color = Palette.Muted, fontSize = 12.5.sp)
}

/** Calls [onSeen] once every part of this text was on the screen, from its first line to its last. */
@Composable
private fun Modifier.onceSeen(identity: Any, onSeen: () -> Unit): Modifier {
    val told = rememberUpdatedState(onSeen)
    val upTo = remember(identity) { floatArrayOf(0f) }
    return onGloballyPositioned { at ->
        val shown = at.boundsInWindow()
        val top = at.positionInWindow().y
        if (shown.height > 0f && shown.top - top <= upTo[0] + 1f) upTo[0] = maxOf(upTo[0], shown.bottom - top)
        if (upTo[0] >= at.size.height - 1f) told.value()
    }
}

private const val CODE_DIGITS = 6
private const val SHORT_LINES = 6
private val DETAILS_HEIGHT = 150.dp
