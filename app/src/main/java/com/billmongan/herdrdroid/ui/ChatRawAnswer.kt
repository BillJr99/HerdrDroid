package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.heldAnswer
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.stripAnsi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/*
 * 2.2.19 (the user, 2026-12-17: "Terminal view often works when chat view doesn't make this really robust make it
 * work"; "Question rendering has to be faster more reliable and more robust in 2.2.19 no refusals no failed
 * renders"). The Terminal view works whenever the pane can be read, because it shows the raw screen and sends
 * raw keys. The Chat view depends on parsers, and a parser miss used to leave a card that only said the app
 * couldn't read or verify the question. Now Chat always offers a way to answer: while the agent waits, or a
 * prompt-like screen shows, and no confident card is up, or after any refused send on the pane, Chat shows the
 * bottom of the live terminal with key buttons and a text field. They go through Terminal's own send path
 * ([AppViewModel.sendTerminalKeys] and [AppViewModel.pasteTerminalText] against the painted frame), so they
 * work whenever Terminal works. The stale-question checks stay on the parsed card's own buttons only.
 */

/** When Chat shows the raw-key answer panel, and what arms it. Pure, for tests. */
internal object ChatFallback {
    /** A card the parser read whole and confirmed: its own buttons answer it. */
    fun confident(p: Prompt?): Boolean = p != null && p.choices.isNotEmpty() && !p.terminalReview &&
        !p.unreadQuestion && !p.readingQuestion && !p.clipped && !p.claudeBackground

    /**
     * Whether the panel shows: after a refused send on the pane ([armed]), or while the agent waits
     * ([blocked]), a prompt-like screen shows ([promptLike]) or a card is up, with no confident card.
     */
    fun shows(blocked: Boolean, prompt: Prompt?, promptLike: Boolean, armed: Boolean): Boolean =
        armed || ((blocked || promptLike || prompt != null) && !confident(prompt))

    /**
     * 2.2.20: [shows], but never while the question is still being read ([com.billmongan.herdrdroid.herdr.QuestionState]):
     * only for one proven unreadable, or after a refused send.
     */
    fun offered(state: com.billmongan.herdrdroid.herdr.QuestionState, armed: Boolean): Boolean =
        state == com.billmongan.herdrdroid.herdr.QuestionState.FAILED || armed && state != com.billmongan.herdrdroid.herdr.QuestionState.READING

    /** A question is on screen but not confirmed as a card yet: the screen is read fast until it is. */
    fun pending(prompt: Prompt?, promptLike: Boolean): Boolean =
        prompt?.readingQuestion == true || (promptLike && !confident(prompt) && prompt?.unreadQuestion != true)

    private val REFUSAL = Regex(
        """^(Not sent|Waiting to send: a question is open|Couldn['’]t|Could not)|could not be verified|couldn['’]t (verify|read|confirm)|""" +
            """can['’]t verify|cannot verify|could not verify|verified read""",
        RegexOption.IGNORE_CASE,
    )

    /** A notice that says an input or answer was refused or not confirmed: it arms the panel. */
    fun isRefusal(text: String?): Boolean = text != null && REFUSAL.containsMatchIn(text)

    /**
     * A prompt-like screen (2.2.19), whatever the agent: an agent's own dialog signal ([hasRealDialogSignal]),
     * or a dialog hint among the last rows ("enter to select", "esc to cancel", "[y/N]", "Allow once"...). It only
     * decides whether Chat offers the terminal's keys, never a card, so a false positive costs a panel, not a send.
     */
    fun promptLike(screen: String, agent: String?): Boolean =
        com.billmongan.herdrdroid.herdr.hasRealDialogSignal(screen, agent) || looksLikePrompt(screen)

    /** Herdr's "waits for you", or a dialog hint on screen: the parsers read a dialog the same either way (2.2.19). */
    fun effectiveBlocked(blocked: Boolean, screen: String, agent: String?): Boolean = blocked || promptLike(screen, agent)

    private val PROMPT_HINT = Regex(
        """enter to (select|confirm|submit|continue)|esc to (cancel|close|go back|dismiss|reject)|space to (toggle|select)|""" +
            """↑/↓|↑↓|\[y/n]|\(y/n\)|yes/no|allow once|always allow|don't ask again|press enter to|do you want to (proceed|continue|allow|make)|""" +
            """would you like to proceed|ctrl\+g to edit|shift\+tab to approve|review your answers|submit answers""",
        RegexOption.IGNORE_CASE,
    )

    fun looksLikePrompt(screen: String): Boolean =
        stripAnsi(screen).replace("\r", "").lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(PROMPT_TAIL_ROWS)
            .any { PROMPT_HINT.containsMatchIn(it) }

    private const val PROMPT_TAIL_ROWS = 14

    /** The bottom of [screen] as plain rows, for the snapshot (the prompt region). */
    fun snapshot(screen: String, rows: Int = SNAPSHOT_ROWS): List<String> =
        stripAnsi(screen).replace("\r", "").lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }.takeLast(rows)

    /** Number keys the snapshot shows as option rows ("1. Yes", "❯ 2) No"), at most nine. */
    fun numberKeys(rows: List<String>): List<String> = numberedRows(rows).ifEmpty {
        // A Claude permission scrolled up past its options still takes their numbers.
        if (com.billmongan.herdrdroid.herdr.claudePermissionFooterAtBottom(rows.joinToString("\n"))) listOf("1", "2", "3") else emptyList()
    }

    private fun numberedRows(rows: List<String>): List<String> =
        rows.mapNotNull { NUMBERED.find(it)?.groupValues?.get(1) }.distinct().take(9)

    /** The fixed keys after the numbers: as Terminal's key bar names them. */
    val ARROWS = listOf("←" to "left", "↑" to "up", "↓" to "down", "→" to "right")
    val FIXED_KEYS = listOf(
        "Enter" to "enter", "Esc" to "esc", "Tab" to "tab", "Space" to "space", "y" to "y", "n" to "n")

    const val HOW = "Answer it here with the keys or text below; they go to the terminal as typed there."

    /** The panel's first line: why it shows. */
    fun reason(prompt: Prompt?, armedNote: String?): String = when {
        armedNote != null -> "$armedNote $HOW"
        else -> "The app couldn't make a card from this question. Answer it with the keys or text below, as in Terminal."
    }

    const val SNAPSHOT_ROWS = 24

    /** Keys that only move a dialog's highlight or tick a box (2.2.19): they reach the same dialog after its highlight or ticks changed. */
    private val NAVIGATION = setOf("up", "down", "left", "right", "space", "tab", "shift+tab")
    fun navigationOnly(keys: List<String>): Boolean = keys.isNotEmpty() && keys.all { it in NAVIGATION }
    private val NUMBERED = Regex("""^[\s│┃|❯›>▶➤●○◉◯]*(\d{1,2})[.)]\s""")
}

/**
 * The open pane's screen read gap (2.2.19). While a question is on screen but not yet a confirmed card, the
 * screen is read every [FAST_GAP_MS] for at most [FAST_READS] reads, so the card is confirmed (two equal reads)
 * within about half a second of the dialog settling. Otherwise the gaps are as before.
 */
internal class ChatCadence {
    private var fastReads = 0

    fun gapMs(status: Status?, liveNow: Boolean, readProblem: Boolean, structured: Boolean, pending: Boolean): Long {
        if (!pending) fastReads = 0
        else if (fastReads < FAST_READS) { fastReads++; return FAST_GAP_MS }
        return baseGapMs(status, liveNow, readProblem, structured)
    }

    private var followUps = 0

    /**
     * Waits [gapMs], or less when [key] (the pane's status and the newest entry of its log, both already streamed to
     * the app) is no longer [seen], its value before the last read: the next read is then at most [WOKEN_GAP_MS] after
     * the last, and so are the [FOLLOW_UPS] after it, for a dialog drawn just after its log entry. With no change the
     * gap is the whole [gapMs], so an idle pane is read no more often than before.
     */
    suspend fun <T : Any> pause(gapMs: Long, seen: T, key: () -> T) {
        delay(minOf(gapMs, WOKEN_GAP_MS))
        if (gapMs <= WOKEN_GAP_MS) return
        if (followUps > 0) { followUps--; return }
        if (withTimeoutOrNull(gapMs - WOKEN_GAP_MS) { snapshotFlow(key).first { it != seen } } != null) followUps = FOLLOW_UPS
    }

    companion object {
        const val FAST_GAP_MS = 250L
        const val FAST_READS = 16
        const val WOKEN_GAP_MS = 500L
        const val FOLLOW_UPS = 2

        /** The gaps before 2.2.19, unchanged when no question is pending. */
        fun baseGapMs(status: Status?, liveNow: Boolean, readProblem: Boolean, structured: Boolean): Long = when {
            status == Status.NEEDS_YOU -> 750L
            !liveNow && status == Status.WORKING && !readProblem -> 500L
            structured -> 2_000L
            else -> 1_500L
        }
    }
}

/** Arms the raw-key panel of the open pane after a refused send ([ChatFallback.isRefusal]). */
internal fun AppViewModel.armRawAnswerIfRefusal(text: String?, paneId: String? = (screen as? Screen.Agent)?.paneId) {
    if (paneId == null || !ChatFallback.isRefusal(text)) return
    val key = "${current?.id}|$paneId"
    if (rawAnswerArmed[key] != text) rawAnswerArmed[key] = text!!
}

internal fun AppViewModel.rawAnswerNote(paneId: String): String? = rawAnswerArmed["${current?.id}|$paneId"]

internal fun AppViewModel.disarmRawAnswer(paneId: String) {
    rawAnswerArmed.remove("${current?.id}|$paneId")
}

/** The panel, bound to the view model: Terminal's painted frame and Terminal's send path. */
@Composable
internal fun ChatRawAnswer(vm: AppViewModel, paneId: String, prompt: Prompt?, inUse: FallbackInUse, onShowTerminal: () -> Unit) {
    val frame = vm.terminalFrame(paneId)
    val note = vm.rawAnswerNote(paneId)
    RawAnswerPanel(
        screen = frame?.text,
        // 2.2.20: a reason the card already gives is not said twice.
        reason = if (note != null && note == vm.heldAnswer(vm.current?.id, paneId)?.note) ChatFallback.HOW else ChatFallback.reason(prompt, note),
        onKey = { k -> vm.sendTerminalKeys(paneId, frame, k) },
        onText = { text ->
            vm.pasteTerminalText(paneId, frame, text, delivered = { vm.sendTerminalKeys(paneId, frame, "enter") })
        },
        onShowTerminal = onShowTerminal,
        onHide = if (note != null) ({ vm.disarmRawAnswer(paneId) }) else null,
        modifier = inUse.watchFinger,
        onTyping = { inUse.typing = it },
        // The card or the held answer over the panel has its own button.
        report = if (note != null) note.takeIf { it != vm.heldAnswer(vm.current?.id, paneId)?.note }
            else com.billmongan.herdrdroid.NO_CARD.takeIf { prompt == null },
    )
}

/** The live prompt region with tap-to-send keys and a text field that sends text then Enter. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawAnswerPanel(
    screen: String?,
    reason: String,
    onKey: (String) -> Unit,
    onText: (String) -> Unit,
    onShowTerminal: (() -> Unit)?,
    onHide: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onTyping: (Boolean) -> Unit = {},
    /** What Report this reports, or null for no button. */
    report: String? = null,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val rows = remember(screen) { screen?.let { ChatFallback.snapshot(it) } }
    val ready = rows != null
    // 2.2.20: a menu that changed or keys that moved ignore taps for a moment; a running timer above them does not count.
    val guard = rememberPressGuard(rows?.let(::menuRows).orEmpty())
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.KeyEdge),
        modifier = modifier.then(guard.watchFinger).fillMaxWidth().padding(top = 10.dp).testTag("raw-answer"),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Answer from the terminal", color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(reason, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("raw-answer-reason"))
            if (rows == null) {
                Text("Reading the screen…", color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("raw-answer-reading"))
            } else {
                Text(
                    rows.joinToString("\n"),
                    color = Palette.TerminalInk, fontFamily = Fonts.Mono, fontSize = 11.sp, softWrap = false,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                        .background(Palette.Terminal, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
                        .padding(10.dp).testTag("raw-answer-screen"),
                )
            }
            FlowRow(Modifier.optionsPlace(guard, held = false), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChatFallback.ARROWS.forEach { (label, key) ->
                        androidx.compose.runtime.key(key) {
                            RawKey(label, ready, Modifier.weight(1f)) { onKey(key) }
                        }
                    }
                }
                (rows?.let(ChatFallback::numberKeys).orEmpty().map { it to it } + ChatFallback.FIXED_KEYS).forEach { (label, key) ->
                    androidx.compose.runtime.key(label) { RawKey(label, enabled = ready) { onKey(key) } }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it; onTyping(it.isNotEmpty()) }, singleLine = true, enabled = ready,
                    placeholder = { Text("Type an answer") },
                    modifier = Modifier.weight(1f).testTag("raw-answer-text"),
                )
                Button(enabled = ready && text.isNotEmpty(), onClick = { val t = text; text = ""; onTyping(false); onText(t) },
                    modifier = Modifier.testTag("raw-answer-send")) { Text("Send") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                onShowTerminal?.let { TextButton(onClick = it, modifier = Modifier.testTag("raw-answer-terminal")) { Text("Open Terminal view") } }
                onHide?.let { TextButton(onClick = it, modifier = Modifier.testTag("raw-answer-hide")) { Text("Hide keys") } }
                ReportButton(report, known = true)
            }
        }
    }
}

@Composable
private fun RawKey(label: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Palette.Key,
        border = BorderStroke(1.dp, Palette.KeyEdge),
        modifier = modifier.height(40.dp).widthIn(min = 44.dp).clickable(enabled = enabled, onClick = onClick).testTag("raw-key-$label"),
    ) {
        Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (enabled) Palette.Ink else Palette.Muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/**
 * 2.2.19 (the user: a long Bash permission was unreadable in Chat and Terminal): whether Terminal view shows [p] itself
 * over its keys. Claude Code cuts the top off a permission taller than its pane and never draws it, so the terminal
 * has no rows to scroll back to.
 */
internal fun terminalPermissionShown(p: Prompt?): Boolean =
    p != null && ChatFallback.confident(p) && !p.claudeAsk && (p.rebuiltTallDialog || p.topOffScreen)

/** Whether Terminal view shows the card of [p] under the terminal: any question with answers the app can give. */
internal fun terminalQuestionShown(p: Prompt?): Boolean =
    p != null && !terminalPermissionShown(p) && !p.readingQuestion && !p.unreadQuestion && !p.terminalReview && !p.clipped && p.choices.isNotEmpty()

/**
 * 2.2.20: the room a terminal card may take: the screen minus the keyboard, the keys, the message
 * box, a few terminal rows and headroom for a permission block. The card used to take a share of the
 * whole screen, squeezing the message box to nothing under a big keyboard.
 */
internal const val TERMINAL_KEYS_DP = 96
internal const val TERMINAL_BOX_DP = 64
internal const val TERMINAL_ROWS_DP = 64
internal const val TERMINAL_PERMISSION_DP = 150
/** One answer with its question needs this much; less room shows the one-line fallback instead. */
internal const val TERMINAL_CARD_MIN_DP = 96
internal fun terminalCardMaxDp(screenHdp: Int, keyboardUp: Boolean): Int {
    val keyboard = if (keyboardUp) 250 else 0
    val reserved = TERMINAL_KEYS_DP + TERMINAL_BOX_DP + TERMINAL_ROWS_DP + TERMINAL_PERMISSION_DP
    return (screenHdp - keyboard - reserved).coerceAtLeast(0)
}

/**
 * 2.2.20: the card of a question, under the terminal, in a box of its own that scrolls. The terminal gets shorter and
 * keeps its last rows in view above it.
 */
@Composable
internal fun TerminalQuestion(keyboardUp: Boolean, card: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    val place = rememberCardPlace(scroll)
    val screenHdp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val share = if (keyboardUp) 0.25f else 0.42f
    val max = minOf((screenHdp * share).toInt(), terminalCardMaxDp(screenHdp, keyboardUp))
    if (max < TERMINAL_CARD_MIN_DP) {
        // Too little room for one answer: a single line instead of the card.
        Text("Question: open in Chat", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
    } else {
        Column(Modifier.fillMaxWidth().heightIn(max = max.dp)
            .cardView(place).testTag("terminal-question").verticalScroll(scroll)) { HeldInPlace(place, card) }
    }
}

/** The question over its answers; under the terminal, which shows it too, it takes only a little room and scrolls. */
@Composable
internal fun TerminalQuestionText(inTerminal: Boolean, text: @Composable () -> Unit) {
    if (inTerminal) Column(Modifier.fillMaxWidth().heightIn(max = 96.dp).verticalScroll(rememberScrollState())) { text() } else text()
}

/** The whole permission, in a box that scrolls, over its answers; pinned under the terminal, so the answers always show. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TerminalPermission(p: Prompt, sending: Boolean, onChoice: (Choice) -> Unit) {
    val parts = p.shownParts()
    val identity = pressIdentity(p)
    val guard = rememberPressGuard(identity)
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.KeyEdge),
        modifier = guard.watchFinger.fillMaxWidth().testTag("terminal-permission")) { androidx.compose.runtime.key(identity) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                (listOfNotNull(parts.command) + parts.details + listOfNotNull(parts.heading)).joinToString("\n\n"),
                color = Palette.TerminalInk, fontFamily = Fonts.Mono, fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp)
                    .background(Palette.Terminal, RoundedCornerShape(10.dp))
                    .verticalScroll(rememberScrollState()).padding(8.dp).testTag("terminal-permission-text"),
            )
            FlowRow(Modifier.optionsPlace(guard), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                p.choices.forEach { c ->
                    Button(enabled = !sending, onClick = { if (guard.allows()) onChoice(c) },
                        modifier = Modifier.testTag("terminal-permission-${c.keys}")) { Text(c.label) }
                }
            }
        }
    } }
}
