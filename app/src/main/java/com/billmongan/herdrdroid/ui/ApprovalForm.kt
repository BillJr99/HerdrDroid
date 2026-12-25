package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_WHOLE
import com.billmongan.herdrdroid.questions.AskHint
import com.billmongan.herdrdroid.questions.AskItem
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.ODD_COMMAND
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.questions.inert
import com.billmongan.herdrdroid.questions.inertLine

/*
 * 2.2.33: the approval queue's requests as questions with choices, the same in a chat and on the questions page. 2.3.0:
 * each is a card of its own, all of them are there at once, and a tap on an answer sends it. Everything on a card comes
 * from the queue's own list and is drawn as plain characters ([inert]).
 */

/** [rows], the open requests of a chat, and what came of the last ones. It scrolls inside [maxHeight]. */
@Composable
internal fun ApprovalForm(vm: AppViewModel, place: String, rows: List<AskRow>, maxHeight: Dp) {
    val batch = vm.waiting.batch
    val cards = (rows + batch.leftOver(place, rows)).sortedBy { it.item.created }
    val coding = batch.pendingAt(place).isNotEmpty()
    if (cards.isEmpty() && !coding) return
    // The box for the code is under what scrolls, so it is in view whichever card was tapped.
    val room = if (coding) maxHeight / 2 else maxHeight
    Column(Modifier.testTag("ask-form")) {
        Column(Modifier.heightIn(max = room).verticalScroll(rememberScrollState()).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            cards.forEach { r -> key(r.key) { AskCard(vm, place, r, open = r in rows) } }
        }
        if (coding) Box(Modifier.heightIn(max = room).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) { AskCode(vm, place, rows) }
    }
}

/** One request: its question, or the answer that waits for a connection, or its line after Not now. Not [open] any more: what came of it. */
@Composable
internal fun AskCard(vm: AppViewModel, place: String, row: AskRow, open: Boolean) {
    val batch = vm.waiting.batch
    val chat = vm.waiting.chat
    val result = batch.resultsAt(place).firstOrNull { it.row.noteKey == row.noteKey }
    val held = chat.heldFor(row)
    if (held != null) FormCard(null) {
        Text(inertLine(row.item.summary), color = Palette.Ink, fontSize = 14.sp)
        val yours = "Your ${if (held.approve) "yes" else "no"} is kept and goes out"
        Text(if (vm.serverLive(row.serverId)) "Waiting for the server. $yours by itself, if the request is still the same."
            else "Not connected. $yours when the app is connected again, if the request is still the same.",
            color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-held"))
        OutlinedButton(onClick = { chat.cancelHold(row) }, modifier = Modifier.testTag("ask-cancel")) { Text("Take it back") }
    } else if (!open) result?.let { r -> FormCard(null) {
        Text("${chat.nameOf(row)} on ${row.serverLabel}: ${inertLine(row.item.summary)}", color = Palette.Muted, fontSize = 13.sp)
        ResultText(r.text)
    } } else if (batch.putOff(row)) Text("Not now: ${inertLine(row.item.summary)}", color = Palette.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Answer it after all") { batch.askAgain(listOf(row)) }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 14.dp).testTag("ask-put-off"))
    else FormCard(row.key) {
        // Of another text under the same id only the newest word counts.
        QuestionPage(vm, row, result?.takeIf { it.row.key == row.key || vm.waiting.noteOf(row) == null }?.text) { batch.choose(place, row, it) }
    }
}

@Composable
private fun ResultText(text: String) = Text(text, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("ask-result"))

/** Asks for the code of the first server that wants one. [rows]: the open requests here, for one code sends all the answers to a server. */
@Composable
internal fun AskCode(vm: AppViewModel, place: String, rows: List<AskRow>) {
    val batch = vm.waiting.batch
    val coding = batch.pendingAt(place)
    val server = coding.firstOrNull()?.row ?: return
    val more = coding.map { it.row.serverId to it.row.serverLabel }.distinct().drop(1).map { it.second }
    val others = rows.any { it.serverId == server.serverId && !batch.onItsWay(it) && !batch.putOff(it) && vm.waiting.chat.heldFor(it) == null }
    key(server.serverId) { FormCard("code") { CodePage(server.serverLabel, coding.count { it.row.serverId == server.serverId }, more, others, batch.busy, batch.codeNote,
        batch.digits(server.serverId), { batch.type(server.serverId, it) }, batch::stopCode) } }
}

/** [identity]: what a tap on it means now; a card that changed under the finger takes no tap. */
@Composable
private fun FormCard(identity: Any?, content: @Composable () -> Unit) = Surface(
    shape = RoundedCornerShape(18.dp), color = Palette.Card, border = if (identity == null) BorderStroke(1.dp, Palette.Line) else BorderStroke(2.dp, Palette.Orange),
    modifier = Modifier.fillMaxWidth().sameCardTaps(identity ?: Unit),
) { FitColumn(formRoom() - CARD_EDGES, content) }

/** How tall the form may be, so that a question and its answers are on the screen at once. */
@Composable
internal fun formRoom(): Dp = (LocalConfiguration.current.screenHeightDp.dp - SCREEN_EDGES).coerceAtLeast(MIN_ROOM)

/**
 * A column in which the part tagged [DETAILS] gets the height that the others leave of [room], but never less than
 * [MIN_DETAILS]; it scrolls inside that. Where the others are too tall for it, the column is taller than [room].
 */
@Composable
private fun FitColumn(room: Dp, content: @Composable () -> Unit) = Layout(content, Modifier.fillMaxWidth().padding(16.dp)) { parts, limits ->
    val free = limits.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
    val gap = 8.dp.roundToPx()
    val fixed = parts.map { if (it.layoutId == DETAILS) null else it.measure(free) }
    val left = room.roundToPx() - fixed.sumOf { it?.height ?: 0 } - gap * (parts.size - 1)
    val placed = parts.mapIndexed { i, part -> fixed[i] ?: part.measure(free.copy(maxHeight = maxOf(left, MIN_DETAILS.roundToPx()))) }
    layout(limits.maxWidth, placed.sumOf { it.height } + gap * maxOf(placed.size - 1, 0)) {
        var y = 0
        placed.forEach { it.placeRelative(0, y); y += it.height + gap }
    }
}

@Composable
private fun Title(text: String) = Text(text, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() }.testTag("ask-title"))

/** The scroll hint shares the height reserved for details, so a late recommendation cannot move the answers. */
@Composable
private fun RequestDetails(modifier: Modifier, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll).testTag("ask-details"),
            verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        if (scroll.maxValue in 1 until Int.MAX_VALUE) {
            Text(if (scroll.canScrollForward) "Scroll down for more details" else "Scroll up for earlier details",
                color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ask-scroll"))
        }
    }
}

/**
 * One request as a question. The question comes first. Under it the details scroll: what it does, why it asks, what is
 * recommended, and the command. The three answers stay where they are. [failed]: why the last answer to it did not go.
 */
@Composable
private fun QuestionPage(vm: AppViewModel, row: AskRow, failed: String?, onPick: (AskPick) -> Unit) {
    val waiting = vm.waiting
    val item = row.item
    val name = waiting.chat.nameOf(row)
    val note = waiting.noteOf(row)
    val whole = waiting.wholeOf(row)
    val batch = waiting.batch
    val busy = batch.sending(row) || waiting.busy(row)
    val pick = batch.pickOf(row)
    val private = item.command.isBlank()
    val long = item.cut || longCommand(item.command)
    val hidden = waiting.hidden(row)
    val hint = waiting.hintOf(row)
    val own = hint != null && ownName(hint, item, name)
    val suggested = hint?.let { suggestedText(it, item, name) }
    val advice = com.billmongan.herdrdroid.questions.onCard(waiting.batch.advice.note(row))
    var open by remember { mutableStateOf(false) }
    /** A recommendation that changes while the card is open scrolls in the room the details had: the answers don't move. */
    val atFirst = remember(open, whole) { hint to advice }
    val height = remember { intArrayOf(0) }
    val held = if (hint to advice == atFirst || height[0] == 0) Modifier else with(LocalDensity.current) { Modifier.height(height[0].toDp()) }
    /** The tool takes a yes only in a terminal. */
    val terminal = hidden
    val odd = listOfNotNull(item.command, whole).any { it.isNotBlank() && !BangCommands.valid(it) }
    /** Whether the answers go on under the edge; null until they were placed. */
    var below by remember { mutableStateOf<Boolean?>(null) }
    fun show() { open = true; if (item.cut && whole == null) waiting.openWhole(row) }
    WaitingHead(name, row.serverLabel, row.since, System.currentTimeMillis())
    // An agent's name can come from the request itself, so it is kept short here.
    Text("May ${if (name.length > NAME_MOST) name.take(NAME_MOST) + "…" else name} run this once on ${row.serverLabel}?", color = Palette.Ink, fontSize = 19.sp,
        fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() }.testTag("ask-question"))
    if (below == true) Text("3 answers below", color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ask-answers-below"))
    failed?.let { ResultText(it) } ?: note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-note")) }
    RequestDetails(Modifier.layoutId(DETAILS).then(held).onSizeChanged { height[0] = it.height }) {
        Text(inertLine(item.summary).ifBlank { "It asks to run a command." }, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.testTag("ask-summary"))
        if (item.reason.isNotBlank()) Text("Why it asks: ${inertLine(item.reason)}", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-reason"))
        if (hint != null) {
            RecommendLine(hint.approve, hint.by, hint.reason, hint.coordinator, own)
            if (hint.odd) Text(ODD_HINT, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggest-odd"))
            Text(HINT_NOTE, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-suggest-note"))
        }
        if (private) Text("The command is not shown, because the pane is private.", color = Palette.Muted, fontSize = 13.sp)
        else {
            val all = !long || open
            // Until the whole one is read, or when the computer doesn't give it, the start that the list had.
            if (all && whole == null && note != ASK_NO_WHOLE)
                Text(if (note == null) "Reading the whole command…" else "Only the start of the command is known here.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.polite())
            else CommandText(whole?.takeIf { all } ?: item.command, if (all) Int.MAX_VALUE else SHORT_LINES)
            if (long) TextButton(onClick = { if (open) open = false else show() }, modifier = Modifier.testTag("ask-show")) { Text(if (open) "Show less" else "Show the whole command") }
        }
        undoText(item.undo)?.let { Text(it, color = if (item.undo == Undo.YES) Palette.Green else Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ask-undo")) }
        if (hidden) Text(ASK_MASKED, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-masked"))
        if (!waiting.fresh(row.serverId)) Text("Not connected. You can answer now; it goes out when the app is connected again.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-offline"))
    }
    WhereText(row, "ask-where")
    // Outside what scrolls, so it is in view with such a command. It blocks nothing.
    if (odd) Text(ODD_COMMAND, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-odd"))
    // Clipped by the screen or by what scrolls around the card: the line above says that they are there.
    // Only their lower edge counts, and nothing changes while none of them is in view: that line moves them down, so if it also
    // came when their upper edge is cut off, it would come and go with every frame.
    Column(Modifier.fillMaxWidth().onGloballyPositioned {
        val seen = it.boundsInWindow()
        below = if (seen.isEmpty) below ?: true else seen.bottom < it.positionInWindow().y + it.size.height - 1f
    }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val lead = hint?.coordinator == true
        val mark = hint?.let { if (lead) COORDINATOR_MARK else recommender(it.by, it.coordinator, own) }
        val yes = suggested.takeIf { hint?.approve == true }
        val no = suggested.takeIf { hint?.approve == false }
        val who = "$name on ${row.serverLabel}"
        // A mark alone sends nothing, so the marked answer says how far it is.
        fun under(answer: AskPick, does: String) = if (pick != answer || failed != null) does else if (busy) "Sending…" else if (batch.onItsWay(row)) "It goes out with the code" else "Nothing is sent yet. Tap to send"
        if (terminal) AskChoice("Approve in a terminal", "It may run this once", false, !busy, "ask-terminal", "answer 1 of 3. Approve in a terminal for $who", yes, mark.takeIf { yes != null }, lead && yes != null) { waiting.chat.openTerminal(row) }
        else AskChoice("Approve", under(AskPick.YES, "It may run this once"), pick == AskPick.YES, !busy, "ask-approve", "answer 1 of 3. Approve for $who", yes, mark.takeIf { yes != null }, lead && yes != null) { onPick(AskPick.YES) }
        AskChoice("Deny", under(AskPick.NO, "It is not run"), pick == AskPick.NO, !busy, "ask-deny", "answer 2 of 3. Deny for $who", no, mark.takeIf { no != null }, lead && no != null) { onPick(AskPick.NO) }
        AskChoice("Not now", "Nothing is sent. It asks again later", false, !busy, "ask-later", "answer 3 of 3. Not now for $who") { onPick(AskPick.LATER) }
        // 2.3.4: its room is there from the start, so the button moves nothing when the advice comes.
        val recommended = hint?.takeIf { lead && !it.odd && !(it.approve && terminal) }
        if (recommended != null || advice != null) Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (recommended != null) SendRecommended(if (recommended.approve) "Approve" else "Deny", !busy && !batch.onItsWay(row), recommended) { onPick(if (recommended.approve) AskPick.YES else AskPick.NO) }
            else advice?.let { AdviceNote(it, "ask-advice") { vm.openAdviceSettings(row.serverId) } }
        }
    }
}

/** [mark]: who recommends this answer. It is on the label's own line, so the button is as tall with it as without. */
@Composable
private fun AskChoice(label: String, under: String?, chosen: Boolean, enabled: Boolean, tag: String, spoken: String, hint: String? = null, mark: String? = null,
    /** The coordinator recommends this one: the same outline as on a question card. */
    coordinator: Boolean = false, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), shape = RoundedCornerShape(14.dp), border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) Palette.Blue else Palette.Line),
    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (coordinator) Modifier.background(Palette.GreenSoft, RoundedCornerShape(14.dp)).border(3.dp, Palette.Green, RoundedCornerShape(14.dp)) else Modifier)
        .semantics { selected = chosen; contentDescription = listOfNotNull(spoken, under, hint).joinToString(". ") }.testTag(tag),
) {
    Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            mark?.let { Text(it, color = if (coordinator) Palette.Green else Palette.Blue, fontWeight = if (coordinator) FontWeight.Bold else FontWeight.Normal, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("ask-suggested")) }
        }
        under?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp) }
    }
    if (chosen) Text("✓", color = Palette.Blue, fontSize = 16.sp, fontWeight = FontWeight.Bold)
}

/** What is recommended for the request on screen, by whom and why. */
@Composable
private fun RecommendLine(approve: Boolean, by: String, reason: String, coordinator: Boolean, own: Boolean) {
    val answer = if (approve) "Approve" else "Deny"
    val line = if (coordinator) {
        val who = if (own) "${quoted(by)}, the agent that asks," else quoted(by)
        "$COORDINATOR_MARK: $answer.\n$who says: ${quoted(reason)}"
    } else "Recommended: $answer. ${recommender(by, coordinator, own)}: ${quoted(reason)}"
    Text(line, color = if (coordinator) Palette.Green else Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.testTag("ask-recommend"))
}

/**
 * Who suggests an answer. A yes from the one that asks is no second opinion. A name from a file stands in quotes that it
 * can't close, as its reason does, so neither can pass for the app's own words.
 */
private fun recommender(by: String, coordinator: Boolean = false, own: Boolean = false): String =
    if (coordinator && own) "$COORDINATOR_MARK (${quoted(by)}, the agent that asks)"
    else if (coordinator) "$COORDINATOR_MARK (${quoted(by)})" else "Suggested by " + when {
        own -> "the agent that asks"
        else -> quoted(by)
    }
internal fun ownName(hint: AskHint, item: AskItem, name: String): Boolean = listOf(item.pane, item.agent, item.tab, name).any { inertLine(it).equals(hint.by, ignoreCase = true) }
internal fun suggestedText(hint: AskHint, item: AskItem, name: String): String = "${recommender(hint.by, hint.coordinator, own = ownName(hint, item, name))}: ${quoted(hint.reason)}"
private fun quoted(theirs: String): String = "\u201C" + theirs.replace(QUOTES, "'") + "\u201D"
private val QUOTES = Regex("[\"\u00AB\u00BB\u201C\u201D\u201E\u201F\u2033\u301D\u301E\u301F\uFF02]")
private const val COORDINATOR_MARK = "Coordinator recommends"
internal const val HINT_NOTE = "A suggestion comes from a file on the server. The app can't check who wrote it."
private const val ODD_HINT = "The suggestion has characters that can't be seen or that look like other ones."

@Composable
private fun WhereText(row: AskRow, tag: String) = Text(
    listOfNotNull(row.item.cwd.takeIf { it.isNotBlank() }?.let { "Folder ${inertLine(it)}" }, "Computer ${inertLine(row.item.host).ifBlank { row.serverLabel }}").joinToString(" · "),
    color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag(tag))

/** The code for one server. [others]: more of its requests are open, so the keyboard does not come up over them. The code goes out by itself with the sixth digit; until then it is [digits], in memory only. */
@Composable
private fun CodePage(server: String, answers: Int, more: List<String>, others: Boolean, busy: Boolean, note: String?,
                     digits: String, onDigits: (String) -> Unit, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(busy, others) { if (!busy && !others) focus.requestFocus() }
    KeepOffScreenshots()
    Title("Code for $server")
    Text("Type the 6 digits from your authenticator app. They send your ${if (answers == 1) "answer" else "$answers answers"} to $server." +
        (if (more.isEmpty()) "" else " Then comes ${more.joinToString(" and ")}, with a code of its own.") +
        if (others) " You can answer the others for $server first: one code sends them all." else "", color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("code-for"))
    note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("code-note")) }
    // 2.3.2: the cursor after the last digit, also when the field comes back with some.
    val (value, change) = atEnd(digits, onDigits)
    BasicTextField(
        value, change,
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
    TextButton(onClick = onBack, enabled = !busy, modifier = Modifier.testTag("code-back")) { Text("Do not send") }
}

@Composable
internal fun CommandText(text: String, lines: Int, tag: String = "ask-command") {
    val shown = remember(text) { inert(text) }
    Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
        Text(commandText(shown), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono, maxLines = lines, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(8.dp).testTag(tag))
    }
    GapNote(shown)
    if ("[masked]" in shown) Text("[masked] stands for a key, token or password.", color = Palette.Muted, fontSize = 12.5.sp)
}

private const val CODE_DIGITS = 6
private const val SHORT_LINES = 6
private const val NAME_MOST = 40
private const val DETAILS = "details"
private val MIN_DETAILS = 96.dp
/** The title bar, the message box and the system's bars, roughly. */
private val SCREEN_EDGES = 160.dp
private val MIN_ROOM = 320.dp
/** The card's own padding and the space around it. */
private val CARD_EDGES = 40.dp
