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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangRequest
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.runChosen

/*
 * 2.2.20: a long press on a command in the chat or the terminal offers to run it. The chat's log has the command as the
 * agent wrote it, so "Run command" runs the text it shows. Text off a screen may have been wrapped, so there it goes into
 * the Run editor, to be read first.
 */

/** [run] runs a command of the pane on screen; [check] opens the Run editor with a text that may not be whole. */
internal class RunOffer(val run: (BangRequest) -> Unit, val check: (String) -> Unit)

/** Null where a command can't be run from, such as a file or another agent's message. */
internal val LocalRunOffer = staticCompositionLocalOf<RunOffer?> { null }

/** [content] shows the pane [paneId], whose commands a long press may run. */
@Composable
internal fun WithRunOffer(vm: AppViewModel, paneId: String, content: @Composable () -> Unit) {
    var editing by remember(vm.current?.id, paneId) { mutableStateOf<String?>(null) }
    val offer = remember(vm, paneId) {
        RunOffer({ r -> vm.pane(paneId)?.let { vm.runChosen(it, r) } }, { editing = it })
    }
    CompositionLocalProvider(LocalRunOffer provides offer, content = content)
    editing?.let { RunCommandDialog(vm, paneId, initial = it) { editing = null } }
}

/** The most text a menu shows whole; a longer command is read in the Run editor. */
private const val MENU_CHARS = 400

/** "Run command" in a long-press menu, over exactly the text that runs. A command with a hidden part has no such item. */
@Composable
internal fun RunCommandItem(request: BangRequest, certain: Boolean, offer: RunOffer, onDismiss: () -> Unit) {
    val text = request.command
    if (!BangCommands.valid(text) || Redact.text(text) != text) return
    val whole = certain && text.length <= MENU_CHARS
    DropdownMenuItem(
        modifier = Modifier.testTag("run-item"),
        onClick = { onDismiss(); if (whole) offer.run(request) else offer.check(text) },
        text = {
            Column {
                Text(if (whole) "Run command" else "Check and run command…", fontWeight = FontWeight.SemiBold)
                Text(if (whole) text else text.take(MENU_CHARS), fontFamily = Fonts.Mono, fontSize = 12.5.sp, modifier = Modifier.testTag("run-text"))
                BangCommands.warning(text)?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.5.sp) }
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
    /** The text and the row under the finger when it went down. */
    val press = remember { arrayOf<Any?>(null, null) }
    val real = LocalClipboardManager.current
    val view = LocalView.current
    val clipboard = remember(real) { CapturingClipboard(real) }
    val toolbar = remember(view, clipboard, offer) {
        RunTextToolbar(view, clipboard) { offer.check(terminalCommand(press[0] as? String ?: now, press[1] as? Int, it)) }
    }
    CompositionLocalProvider(LocalTextToolbar provides toolbar, LocalClipboardManager provides clipboard) {
        SelectionContainer {
            content(Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    press[0] = now
                    press[1] = layout[0]?.getLineForVerticalPosition(down.position.y)
                }
            }) { layout[0] = it }
        }
    }
}
