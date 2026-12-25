package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.questions.NONE_SET
import com.billmongan.herdrdroid.questions.Recommendations
import com.billmongan.herdrdroid.questions.Recommended
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.inertLine

/**
 * 2.3.0: the top of Waiting on you: what one tap would send, each with who recommends it, the button under them, and what
 * came of the last tap. 2.3.2: the coordinator's recommendations have their own button; the agents' own stay under a quieter one.
 */
@Composable
internal fun RecommendedBar(vm: AppViewModel, r: Recommendations, place: String) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    vm.recommendedRun.line?.let { Text(it, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("recommended-result")) }
    if (!r.shows) return@Column
    val coordinator = r.coordinator
    val agents = r.agents
    // A list that changed under the finger takes no tap.
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, modifier = Modifier.fillMaxWidth().sameCardTaps(r.picks.map { it.stamp })) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable
            fun others() {
                if (r.others == 0) return
                Text((if (r.others == 1) "1 needs your own answer:" else "${r.others} need your own answer:") +
                    r.left.sortedBy { it.why }.joinToString("") { "\n${it.name} (${it.why.said})" },
                    color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("recommended-others"))
            }
            @Composable
            fun advice() {
                r.note?.let { AdviceNote(it, "recommended-advice") { vm.openAdviceSettings() } }
            }
            // Keep the button steady while advice is pending. Without a coordinator only the explanation is needed.
            if (coordinator.isEmpty() && r.note == NONE_SET) advice()
            else if (r.total > 0) {
                Button(onClick = { vm.answerRecommended(coordinator, place) }, enabled = coordinator.isNotEmpty(), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue, disabledContainerColor = Palette.Line, disabledContentColor = Palette.Muted),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("answer-coordinator")) {
                    Text("Answer all with the coordinator's recommendations (${coordinator.size} of ${r.total}${if (coordinator.isEmpty()) " ready" else if (coordinator.size < r.total) ", ${r.total - coordinator.size} left for you" else ""})",
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, minLines = 2)
                }
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (coordinator.isNotEmpty()) Text("The coordinator recommends an answer to ${kinds(coordinator)}.", color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.polite().testTag("recommended-count"))
                    else if (r.note != null) advice()
                    else Text("None of them can go with one tap.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.polite().testTag("recommended-none"))
                }
            }
            coordinator.forEach { PickRow(it) }
            // A name in a suggestion is only what its file says.
            if (coordinator.any { it.hint != null }) HintNote()
            if (coordinator.isNotEmpty() || agents.isNotEmpty() || r.note == null) others()
            if (coordinator.isNotEmpty()) advice()
            agents.forEach { PickRow(it) }
            if (agents.any { it.hint != null }) HintNote()
            if (agents.isNotEmpty()) {
                val words = "Answer ${agents.size} as the agents recommend"
                val tap = { vm.answerRecommended(agents, place) }
                val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("answer-recommended")
                if (coordinator.isEmpty()) {
                    Button(onClick = tap, shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue), modifier = wide) {
                        Text(words, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else OutlinedButton(onClick = tap, shape = RoundedCornerShape(14.dp), modifier = wide) {
                    Text(words, color = Palette.Ink, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun HintNote() = Text(HINT_NOTE, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("recommended-note"))

/** "2 questions and 1 approval request". */
private fun kinds(picks: List<Recommended>): String {
    fun some(n: Int, word: String) = if (n == 0) null else if (n == 1) "1 $word" else "$n ${word}s"
    return listOfNotNull(some(picks.count { it.row == null }, "question"), some(picks.count { it.row != null }, "approval request")).joinToString(" and ")
}

@Composable
private fun PickRow(p: Recommended) = Column(Modifier.fillMaxWidth().testTag("recommended-row")) {
    Text("${if (p.row == null) "Question" else "Approval request"} · ${p.agent} on ${p.server}", color = Palette.Muted, fontSize = 12.sp)
    if (p.row != null && p.hint?.approve == true) {
        Text(inertLine(p.row.item.summary), color = Palette.Ink, fontSize = 13.sp)
        CommandText(p.row.item.command, Int.MAX_VALUE, tag = "recommended-command")
    } else Column(Modifier.testTag("recommended-question")) {
        Text(p.about, color = Palette.Ink, fontSize = 13.sp)
        p.effect?.let { Text("${p.answer}: $it", color = Palette.Muted, fontSize = 13.sp) }
    }
    val source = if (p.hint != null && p.row != null) suggestedText(p.hint, p.row.item, p.agent)
        else if (p.coordinator) "Coordinator recommends" else "recommended by ${p.by}"
    Text("${p.answer} · $source", color = if (p.coordinator) Palette.Green else Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}
