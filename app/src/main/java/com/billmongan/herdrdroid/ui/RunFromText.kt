package com.billmongan.herdrdroid.ui

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangRequest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import com.billmongan.herdrdroid.questions.mayHaveRun
import com.billmongan.herdrdroid.questions.runChosen

/*
 * 2.2.20: a long press on a command in the chat or the terminal offers to run it. The chat's log has the command as the
 * agent wrote it, so "Run command" runs the text it shows. Text off a screen may have been wrapped, so there it goes into
 * the Run editor, to be read first.
 */

/** [run] runs a command of the pane on screen; [check] opens the Run editor with a text that may not be whole. */
internal class RunOffer(
    val run: (BangRequest) -> Unit, val check: (String) -> Unit,
    /** Why it can't run any more: the pane or its session is not the one this offer was made for. */
    val gone: () -> String? = { null },
    /** The warning of a command that may already have run, as its card says it. */
    val ran: (BangRequest) -> String? = { null },
    /** This offer for the pane as it is now, for a menu that opens now; true for text out of the chat's log. */
    private val pin: ((Boolean) -> RunOffer)? = null,
) {
    fun pinned(fromLog: Boolean): RunOffer = pin?.invoke(fromLog) ?: this
}

/** Null where a command can't be run from, such as a file or another agent's message. */
internal val LocalRunOffer = staticCompositionLocalOf<RunOffer?> { null }

/** [content] shows the pane [paneId], whose commands a long press may run. */
@Composable
internal fun WithRunOffer(vm: AppViewModel, paneId: String, content: @Composable () -> Unit) {
    var editing by remember(vm.current?.id, paneId) { mutableStateOf<Pair<String, Pane?>?>(null) }
    val offer = remember(vm, paneId) {
        fun pinned(fromLog: Boolean): RunOffer {
            val server = vm.current?.id
            val at = vm.pane(paneId)?.takeIf { !fromLog || vm.chatIsOf(it) }
            return RunOffer({ r -> at?.let { vm.runChosen(it, r) } }, { editing = it to at }, gone = {
                if (at != null && vm.current?.id == server && vm.pane(paneId)?.let { QuestionsAggregator.sameOccupant(at, it) } == true) null
                else "Not run: this pane has another session now. Close this and look at the chat again."
            }, ran = { r -> at?.let { vm.mayHaveRun(it, r) } })
        }
        RunOffer({ pinned(true).run(it) }, { pinned(false).check(it) }, pin = ::pinned)
    }
    CompositionLocalProvider(LocalRunOffer provides offer, content = content)
    editing?.let { (text, at) -> RunCommandDialog(vm, paneId, initial = text, at = at) { editing = null } }
}

/** The most text a menu shows whole; a longer command is read in the Run editor. */
private const val MENU_CHARS = 200
private const val MENU_LINES = 6

/** Several spaces in a row, or a tab, inside or after the text of a line: easy to miss, and something may stand behind them. */
private val GAP = Regex("""(?<=\S)(?: {2,}|[ ]*\t[ \t]*)""")

/** [command] exactly, or the first [chars] of it, with each [GAP] shaded and in bold each host that it surely reaches. */
@Composable
internal fun commandText(command: String, chars: Int = command.length): AnnotatedString {
    val shade = Palette.Orange.copy(alpha = 0.35f)
    return remember(command, chars, shade) {
        buildAnnotatedString {
            append(command.take(chars))
            GAP.findAll(command.take(chars)).forEach { addStyle(SpanStyle(background = shade), it.range.first, it.range.last + 1) }
            BangCommands.hosts(command).filter { it.last < chars }.forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
        }
    }
}

/** Says what the shading means, when there is any. */
@Composable
internal fun GapNote(command: String) {
    if (GAP.containsMatchIn(command)) Text("Shaded: several spaces or a tab.", color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("gap-note"))
}

/** "Run command" in a long-press menu, over exactly the text that runs. A command with a hidden part has no such item. */
@Composable
internal fun RunCommandItem(request: BangRequest, certain: Boolean, offer: RunOffer, onDismiss: () -> Unit) {
    val text = request.command
    if (!BangCommands.valid(text) || BangCommands.shown(text) != text) return
    val whole = certain && text.length <= MENU_CHARS && text.count { it == '\n' } < MENU_LINES
    // The pane and session the menu opened for, not the ones at the tap.
    val pinned = remember { offer.pinned(certain) }
    var gone by remember { mutableStateOf<String?>(null) }
    DropdownMenuItem(
        modifier = Modifier.testTag("run-item"),
        onClick = {
            gone = pinned.gone()
            if (gone == null) { onDismiss(); if (whole) pinned.run(request) else pinned.check(text) }
        },
        text = {
            Column {
                Text(if (whole) "Run command" else "Check and run command…", fontWeight = FontWeight.SemiBold)
                val part = if (whole) text else text.lines().take(MENU_LINES).joinToString("\n").take(MENU_CHARS)
                Text(commandText(text, part.length), fontFamily = Fonts.Mono, fontSize = 12.5.sp, modifier = Modifier.testTag("run-text"))
                if (part != text) Text("${text.length - part.length} more characters, in the editor.", color = Palette.Muted, fontSize = 12.5.sp)
                GapNote(part)
                BangCommands.warning(text)?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.5.sp) }
                remember { pinned.ran(request) }?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.5.sp, modifier = Modifier.testTag("run-again-note")) }
                gone?.let { Text(it, color = Palette.Red, fontSize = 12.5.sp, modifier = Modifier.testTag("run-gone")) }
            }
        },
    )
}

private val PROMPT_MARK = Regex("""^(?:\S{0,40}[$%❯›] +|[!#>] +)""")
private val FRAME = charArrayOf('│', '┃', '║', '|')

/**
 * The command a long press in the terminal means: the selection, or the whole command line under the finger (the row
 * [row] of [body]) when only one word of it is selected, without its prompt mark. A row as wide as the widest one may go
 * on in the next, so those are put together; the Run editor shows the result before anything runs.
 */
internal fun terminalCommand(body: String, row: Int?, selection: String): String {
    val picked = selection.trim().lines().joinToString("\n") { it.trimEnd() }
    val rows = stripAnsi(body).lines().map { it.trimEnd() }
    if (row == null || row !in rows.indices || picked.any { it.isWhitespace() }) return picked
    val width = rows.maxOf { it.length }
    val line = StringBuilder(rows[row])
    var next = row
    while (width >= 20 && rows[next].length >= width - 1 && next + 1 < rows.size && next - row < 20) {
        next++
        if (rows[next].trim().all { it in "─━" }) break
        line.append(rows[next])
    }
    val command = line.toString().trim().trim(*FRAME).trim().replace(PROMPT_MARK, "").trim()
    return if (picked in command) command else picked
}

/** The system's selection bar with "Run command" beside Copy and Select all. [onRun] gets the selected text. */
private class RunTextToolbar(private val view: View, private val clipboard: CapturingClipboard, private val onRun: (String) -> Unit) : TextToolbar {
    private var mode: ActionMode? = null
    override val status get() = if (mode == null) TextToolbarStatus.Hidden else TextToolbarStatus.Shown

    override fun hide() { mode?.finish(); mode = null }

    override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
        hide()
        val actions = listOfNotNull(
            onCopyRequested?.let { "Run command" to { clipboard.capture(it)?.let(onRun); Unit } },
            onCopyRequested?.let { "Copy" to it },
            onSelectAllRequested?.let { "Select all" to it },
        )
        mode = view.startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(m: ActionMode, menu: Menu): Boolean {
                actions.forEachIndexed { i, (title, _) -> menu.add(0, i, i, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM) }
                return true
            }
            override fun onPrepareActionMode(m: ActionMode, menu: Menu) = false
            override fun onActionItemClicked(m: ActionMode, item: MenuItem): Boolean { m.finish(); actions.getOrNull(item.itemId)?.second?.invoke(); return true }
            override fun onDestroyActionMode(m: ActionMode) { if (mode === m) mode = null }
            override fun onGetContentRect(m: ActionMode, v: View, out: android.graphics.Rect) =
                out.set(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
        }, ActionMode.TYPE_FLOATING)
    }
}

/** The clipboard, except that Run command takes the selected text without putting it there. */
internal class CapturingClipboard(private val real: ClipboardManager) : ClipboardManager {
    private var taking = false
    private var taken: String? = null
    override fun getText() = real.getText()
    override fun setText(annotatedString: AnnotatedString) { if (taking) taken = annotatedString.text else real.setText(annotatedString) }
    fun capture(copy: () -> Unit): String? {
        taken = null
        taking = true
        try { copy() } finally { taking = false }
        return taken
    }
}

/** Terminal text to select from, with "Run command" in the selection bar. [content] puts the given modifier and layout callback on its Text. */
@Composable
internal fun TerminalSelection(body: String, content: @Composable (Modifier, (TextLayoutResult) -> Unit) -> Unit) {
    val offer = LocalRunOffer.current
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    if (offer == null) return SelectionContainer { content(Modifier) {} }
    val now by rememberUpdatedState(body)
    /** The text, the row under the finger and the pane's session when it went down. */
    val press = remember { arrayOf<Any?>(null, null, null) }
    val real = LocalClipboardManager.current
    val view = LocalView.current
    val clipboard = remember(real) { CapturingClipboard(real) }
    val toolbar = remember(view, clipboard, offer) {
        RunTextToolbar(view, clipboard) { (press[2] as? RunOffer ?: offer).check(terminalCommand(press[0] as? String ?: now, press[1] as? Int, it)) }
    }
    CompositionLocalProvider(LocalTextToolbar provides toolbar, LocalClipboardManager provides clipboard) {
        SelectionContainer {
            content(Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    press[0] = now
                    press[2] = offer.pinned(false)
                    press[1] = layout[0]?.getLineForVerticalPosition(down.position.y)
                }
            }) { layout[0] = it }
        }
    }
}
