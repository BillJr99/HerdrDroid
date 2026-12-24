package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.CHALLENGE_PRIVATE
import com.billmongan.herdrdroid.CHALLENGE_PRIVATE_UNKNOWN
import com.billmongan.herdrdroid.Checker
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.checkerOf
import com.billmongan.herdrdroid.checkersFor
import com.billmongan.herdrdroid.doneWhenOf
import com.billmongan.herdrdroid.herdr.Challenge
import com.billmongan.herdrdroid.herdr.Challenges
import com.billmongan.herdrdroid.herdr.Criterion
import com.billmongan.herdrdroid.herdr.DoneWhen
import com.billmongan.herdrdroid.herdr.DoneWhenText
import com.billmongan.herdrdroid.herdr.Finding
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.Turn
import com.billmongan.herdrdroid.herdr.ChallengeVerdict
import com.billmongan.herdrdroid.keepDoneWhen
import com.billmongan.herdrdroid.paneIsPrivate
import com.billmongan.herdrdroid.readChallenge
import com.billmongan.herdrdroid.readWork
import com.billmongan.herdrdroid.sendChallenge
import com.billmongan.herdrdroid.sendReviewed
import com.billmongan.herdrdroid.workBegan
import com.billmongan.herdrdroid.questions.inert
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.launch

/** 2.3.2: the name of the check, wherever it is offered. */
internal const val SECOND_OPINION = "Second opinion (say done when)"

/** A message on its way to be shown: [to] gets it or nobody does. For a check, [id] and [criteria] are what it asks. */
private class Shown(val to: Pane, val text: String, val about: DoneWhen, val id: String? = null, val criteria: List<Criterion> = emptyList())

/**
 * 2.3.1: a second agent checks what the agent in this pane did, against the "Done when" criteria. Nothing goes to an agent
 * before its message was shown and Send was tapped.
 */
@Composable
fun ChallengeScreen(vm: AppViewModel, s: Screen.Challenge) {
    val pane = vm.pane(s.paneId)
    val server = vm.current?.id
    val all = vm.doneWhenOf(s.paneId)
    var picked by rememberSaveable(s.paneId) { mutableStateOf<String?>(null) }
    val work = all.firstOrNull { it.id == picked } ?: pane?.let { p -> all.lastOrNull { it.isFor(p) } }
    var writing by rememberSaveable(s.paneId) { mutableStateOf(false) }
    var asking by rememberSaveable(s.paneId) { mutableStateOf(s.ask) }
    var skipped by rememberSaveable(s.paneId) { mutableStateOf(false) }
    /** The last message to this agent, for a check with no criteria. */
    val message = vm.transcriptItems.takeIf { vm.transcriptPaneId == s.paneId }?.filterIsInstance<UserItem>()?.lastOrNull()?.text?.trim()?.ifEmpty { null }
    fun keep(texts: List<String>) {
        val now = System.currentTimeMillis()
        val next = work?.edited(texts, now) ?: if (texts.isEmpty() || pane == null) null else DoneWhen.late(texts, pane, now)
        if (next != null) { vm.keepDoneWhen(s.paneId, next); picked = next.id }
    }
    var checkerId by rememberSaveable(s.paneId) { mutableStateOf<String?>(null) }
    var showing by remember(s.paneId) { mutableStateOf<Shown?>(null) }
    var refused by remember(s.paneId) { mutableStateOf<String?>(null) }
    var preparing by remember(s.paneId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(server) { if (server != null && vm.tmpProbeFor(server) == null) vm.refreshTmpProbe(server) }

    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = Screen.Agent(s.paneId) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            Column(Modifier.weight(1f)) {
                Text(SECOND_OPINION, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, modifier = Modifier.semantics { heading() })
                Text(pane?.let { "${it.agentName} in ${it.cwd.ifBlank { "~" }}" }.orEmpty(), fontSize = 12.sp, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val private = if (server == null) null else vm.paneIsPrivate(server, pane)
            if (pane == null || server == null) { Quiet("That pane is gone, or its server is not connected."); return@Column }
            if (private == true) { Quiet(CHALLENGE_PRIVATE, "challenge-private"); return@Column }
            if (private == null) Quiet(CHALLENGE_PRIVATE_UNKNOWN)
            if (vm.shownStatus(pane) == Status.WORKING) Quiet("${pane.agentName} is still working, so a check now sees unfinished work.", warn = true)
            Quiet("Another agent checks this work. It is asked to look for itself and to change nothing.")

            Title("Done when")
            Criteria(work)
            if (skipped) Quiet(if (message != null) "Skipped. The other agent checks the work against your message itself."
                else "The app can't read the message this work is for. Write at least one criterion.", "challenge-skipped")
            TextButton(onClick = { writing = true }, modifier = Modifier.testTag("challenge-write")) { Text(if (work == null) "Write them now" else "Add or change") }

            val asked = work?.challenge
            if (work != null && asked != null) {
                Title("The check")
                CheckResult(vm, s.paneId, work, asked) { text -> refused = null; showing = Shown(pane, text, work) }
            }

            Title(if (asked == null) "Who checks it" else "Ask again")
            val checkers = vm.checkersFor(pane)
            // A pane that waits, is held or may be private is never chosen for the user.
            val checker = checkers.firstOrNull { it.pane.id == checkerId } ?: checkers.firstOrNull { it.warn == null }
            if (checkers.isEmpty()) Quiet("No other agent that can check this is open on this server. The checking agent has to be able to read the same folder.")
            else CheckerList(checkers, checker) { checkerId = it.pane.id }
            val criteria = if (skipped) listOfNotNull(message?.let { Criterion(Challenges.MESSAGE_CRITERION, 0) }) else work?.live.orEmpty()
            Button(
                enabled = checker != null && criteria.isNotEmpty() && !preparing,
                modifier = Modifier.testTag("challenge-review"),
                onClick = {
                    val to = checker?.pane ?: return@Button
                    val about = work ?: DoneWhen.late(emptyList(), pane, System.currentTimeMillis())
                    val asked = message.takeIf { skipped }
                    preparing = true
                    scope.launch {
                        try {
                            val id = Challenges.newId()
                            val text = Challenges.message(id, criteria, vm.readWork(pane, vm.workBegan(s.paneId, about)), asked)
                            refused = null
                            showing = Shown(to, text, about, id, criteria)
                        } finally { preparing = false }
                    }
                },
            ) { Text(if (preparing) "Reading the folder…" else "Review and send") }
            if (criteria.isEmpty() && !skipped) Quiet("Write at least one criterion first.")

            val others = all.filter { it.id != work?.id }
            if (others.isNotEmpty()) {
                Title("Earlier in this pane")
                others.asReversed().forEach { d -> key(d.id) {
                    TextButton(onClick = { picked = d.id }) { Text("${clock(d.at)}: ${d.about?.ifEmpty { null } ?: d.criteria.firstOrNull()?.text.orEmpty()}", maxLines = 2, overflow = TextOverflow.Ellipsis) }
                } }
            }
        }
    }

    if (writing && pane != null) DoneWhenDialog(
        work?.live.orEmpty().map { it.text }, "Save",
        if (work?.about != null) "One on each line. What you add or change now is marked as written after the work began."
        else "One on each line. These are marked as written after the work began.",
        onClose = { writing = false },
    ) { texts -> writing = false; skipped = false; keep(texts) }
    if (asking && pane != null && server != null && vm.paneIsPrivate(server, pane) != true) DoneWhenDialog(
        work?.live.orEmpty().map { it.text }, "Next",
        "One on each line. Skip to have the work checked against your message itself.",
        onClose = { asking = false; vm.screen = Screen.Agent(s.paneId) },
        onSkip = { asking = false; skipped = true },
    ) { texts -> asking = false; keep(texts) }
    showing?.let { m ->
        // Characters that do not show are written out: what is sent is what was read.
        val text = inert(m.text)
        MessageReview(m.to.agentName, text, refused, onClose = { showing = null }) {
            refused = if (m.id == null) vm.sendReviewed(m.to, text, "Not sent. The message is still here.")
            else if (pane == null) "That pane is gone."
            else vm.sendChallenge(pane, m.about, m.id, m.criteria, m.to, text)
            if (refused == null) { showing = null; if (m.id == null) vm.screen = Screen.Agent(s.paneId) }
        }
    }
}

@Composable
private fun clock(at: Long): String = awayClock(LocalContext.current, at)

@Composable
private fun Title(text: String) = Text(text, color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })

@Composable
private fun Quiet(text: String, tag: String? = null, warn: Boolean = false) = Text(text, color = if (warn) Palette.OrangeInk else Palette.Muted, fontSize = 13.5.sp,
    modifier = if (tag == null) Modifier else Modifier.testTag(tag))

/** The criteria with when each was sent, written or taken out. */
@Composable
internal fun Criteria(work: DoneWhen?) {
    if (work == null || work.criteria.isEmpty()) { Quiet("No \"Done when\" was sent with a message to this session. You can write the criteria now; they are marked as written after the work.", "challenge-no-criteria"); return }
    if (work.about != null) Quiet("Sent at ${clock(work.at)}" + (if (work.about.isEmpty()) "" else " with \"${work.about}\"") + if (work.during) ", while the agent was already working." else ".")
    else Quiet("No \"Done when\" was sent with a message. These were written after the work.")
    work.criteria.forEachIndexed { i, c -> key(i, c.text) {
        Column(Modifier.fillMaxWidth()) {
            Text(c.text, color = if (c.gone == null) Palette.Ink else Palette.Muted, fontSize = 15.sp)
            if (c.gone != null) Quiet("Taken out at ${clock(c.gone)}, after it was sent.", warn = true)
            else if (c.late) Quiet("Written at ${clock(c.at)}, after the work began. The agent was not given it.", warn = true)
        }
    } }
}

@Composable
internal fun CheckerList(checkers: List<Checker>, chosen: Checker?, onPick: (Checker) -> Unit) {
    checkers.forEach { c -> key(c.pane.id) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = c.pane.id == chosen?.pane?.id, role = Role.RadioButton) { onPick(c) }.testTag("checker-${c.pane.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = c.pane.id == chosen?.pane?.id, onClick = null, modifier = Modifier.padding(end = 10.dp))
            Column(Modifier.weight(1f)) {
                Text(c.pane.agentName + c.pane.tabLabel.let { if (it.isBlank()) "" else " · $it" }, color = Palette.Ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!c.other) Quiet("The same kind of agent. Another kind is less likely to make the same mistake.")
                c.warn?.let { Quiet(it, warn = true) }
            }
        }
    } }
    if (chosen == null) Quiet("The app chose none, for the reasons above. Choose one if you want to ask it anyway.")
}

/** Reads the answer once the checking agent stops, while this is on screen. Returns why there is none yet, and how to read again. */
@Composable
private fun rememberAnswer(vm: AppViewModel, paneId: String, work: DoneWhen, c: Challenge): Pair<String?, () -> Unit> {
    var why by remember(c.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val status = vm.checkerOf(c)?.let { vm.shownStatus(it) }
    // An answer on every point is not read again by itself.
    LaunchedEffect(c.id, status) {
        val whole = c.answer?.let { Challenges.read(c.id, c.criteria, it) }?.none { it.verdict == ChallengeVerdict.NONE } == true
        if (status != Status.WORKING && !whole) why = vm.readChallenge(paneId, work)
    }
    return why to { scope.launch { why = vm.readChallenge(paneId, work) } }
}

@Composable
private fun CheckResult(vm: AppViewModel, paneId: String, work: DoneWhen, c: Challenge, onBack: (String) -> Unit) {
    val (why, again) = rememberAnswer(vm, paneId, work, c)
    val waits = vm.queued.any { it.paneId == c.pane && it.serverId == vm.current?.id && "CHECK ${c.id}" in it.text }
    ChallengeCard(c, when {
        waits -> "The message waits until ${c.name} is ready."
        vm.checkerOf(c)?.let { vm.shownStatus(it) } == Status.WORKING -> "${c.name} is working."
        else -> why
    }, onBack)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = again) { Text("Read again") }
        if (vm.checkerOf(c) != null) TextButton(onClick = { vm.screen = Screen.Agent(c.pane) }) { Text("Open ${c.name}") }
    }
}

/** What the checking agent said, criterion by criterion, or its own words when they are not in the agreed form. */
@Composable
internal fun ChallengeCard(c: Challenge, note: String?, onBack: (String) -> Unit) {
    val findings = remember(c) { c.answer?.let { Challenges.read(c.id, c.criteria, it) } }
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line), modifier = Modifier.fillMaxWidth().testTag("challenge-card")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Quiet("${c.name} was asked at ${clock(c.at)}.")
            if (c.answer == null || note != null) Quiet(note ?: "No answer yet.", "challenge-note")
            if (findings != null) {
                findings.forEachIndexed { i, f -> key(i) { FindingRow(f) } }
                Quiet("This is what ${c.name} says. It can be wrong too.")
                Challenges.back(c.name, findings)?.let { text ->
                    Button(onClick = { onBack(text) }, modifier = Modifier.testTag("challenge-back")) { Text("Send back what is not met") }
                }
            } else if (c.answer != null) {
                Quiet("The answer is not in the form that was asked for, so the app does not say what is met. In its own words:", "challenge-plain", warn = true)
                Text(c.answer, color = Palette.Ink, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun FindingRow(f: Finding) = Column(Modifier.fillMaxWidth()) {
    Text(f.verdict.label, color = when (f.verdict) { ChallengeVerdict.MET -> Palette.Green; ChallengeVerdict.NOT_MET -> Palette.Red; else -> Palette.OrangeInk }, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    Text(f.criterion.text, color = Palette.Ink, fontSize = 15.sp)
    if (f.criterion.late) Quiet("Written after the work began.")
    if (f.evidence.isNotEmpty()) Quiet(f.evidence)
}

/** The whole message as the agent gets it. Only Send sends. */
@Composable
internal fun MessageReview(agent: String, text: String, refused: String?, onClose: () -> Unit, onSend: () -> Unit) = FieldDialog(
    onDismissRequest = onClose,
    title = { Text("Send to $agent") },
    text = {
        Text(text, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().background(Palette.Code, RoundedCornerShape(10.dp)).padding(12.dp).testTag("challenge-message"))
        refused?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.5.sp, modifier = Modifier.testTag("review-refused")) }
    },
    confirmButton = { Button(onClick = onSend, modifier = Modifier.testTag("challenge-send")) { Text("Send") } },
    dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
)

/** Writes the criteria, one on each line. An outside tap does not close it, so no text is lost by accident. */
@Composable
internal fun DoneWhenDialog(start: List<String>, save: String, about: String, onClose: () -> Unit, onSkip: (() -> Unit)? = null,
    onSave: (List<String>) -> Unit) {
    var text by rememberSaveable { mutableStateOf(start.joinToString("\n")) }
    FieldDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Done when…") },
        text = {
            Text(about, color = Palette.Muted, fontSize = 13.sp)
            OutlinedTextField(text, { text = it }, label = { Text("The work is done when") }, minLines = 3, modifier = Modifier.fillMaxWidth().testTag("done-when-text"))
        },
        // Where Skip is offered, Next takes criteria only.
        confirmButton = { TextButton(enabled = text.isNotBlank() || onSkip == null && start.isNotEmpty(), onClick = { onSave(DoneWhenText.clean(text.lines())) }) { Text(save) } },
        dismissButton = {
            Row {
                TextButton(onClick = onClose) { Text("Cancel") }
                onSkip?.let { TextButton(onClick = it) { Text("Skip") } }
            }
        },
    )
}

/** "Done when…" in the message box's menu: the criteria go into the message itself, where they can be read before it is sent. */
@Composable
internal fun DoneWhenForMessage(message: String, onClose: () -> Unit, onMessage: (String) -> Unit) = DoneWhenDialog(
    DoneWhenText.of(message), "Put in the message",
    "One on each line. They go at the end of your message. The app keeps them, so that another agent can check the work against them later.",
    onClose,
) { onMessage(DoneWhenText.put(message, it)); onClose() }

/** What stands under a finished turn: its proof, and under the newest one the way to have it checked. */
@Composable
internal fun UnderTurn(vm: AppViewModel, paneId: String, turn: Turn, newest: Boolean) = Column(Modifier.fillMaxWidth()) {
    if (vm.turnProofs.on) TurnProofLine(vm, paneId, turn)
    val server = vm.current?.id
    val pane = vm.pane(paneId)
    if (!newest || server == null || pane == null || vm.paneIsPrivate(server, pane) == true) return@Column
    // A check asked before this turn began was about other work.
    val work = vm.doneWhenOf(paneId).lastOrNull { it.isFor(pane) }
    val asked = work?.challenge?.takeIf { turn.started != null && it.at >= turn.started + vm.hostOffsetMs() }
    val line = if (work == null || asked == null) SECOND_OPINION else {
        rememberAnswer(vm, paneId, work, asked)
        challengeLine(asked)
    }
    Text(line, color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.heightIn(min = 40.dp)
        .clickable(role = Role.Button) { vm.screen = Screen.Challenge(paneId, ask = work == null || asked == null) }.padding(vertical = 10.dp).testTag("challenge-line"))
}

/** "Checked by Codex: 2 met, 1 not met" */
internal fun challengeLine(c: Challenge): String = when (c.answer) {
    null -> "Asked ${c.name} to check this"
    else -> Challenges.read(c.id, c.criteria, c.answer)?.let { "Checked by ${c.name}: ${Challenges.counts(it)}" } ?: "${c.name} answered in its own words"
}
