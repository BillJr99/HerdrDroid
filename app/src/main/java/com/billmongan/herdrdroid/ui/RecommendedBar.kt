package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.questions.Recommendations
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.inertLine
import com.billmongan.herdrdroid.questions.readyToSend
import com.billmongan.herdrdroid.questions.seenWhole

/** 2.3.0: the top of Waiting on you: what one tap would send, each with who recommends it, the button under them, and what came of the last tap. */
@Composable
internal fun RecommendedBar(vm: AppViewModel, r: Recommendations, place: String) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    vm.recommendedRun.line?.let { Text(it, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("recommended-result")) }
    if (r.picks.size < 2) return@Column
    val ready = r.picks.filter { vm.readyToSend(it) }
    // A list that just changed takes no tap that was meant for the one before.
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, modifier = Modifier.fillMaxWidth().tapsOnlyAtRest(ready.map { it.stamp })) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            r.picks.forEach { p ->
                Column(Modifier.fillMaxWidth().testTag("recommended-row")) {
                    Text("${p.agent} on ${p.server}", color = Palette.Muted, fontSize = 12.sp)
                    // An answer goes only with all that it is about on screen, as in the form.
                    val seen = if (p.mustRead == null) Modifier else Modifier.onceSeen(p.mustRead) { vm.seenWhole(p) }
                    if (p.row != null && p.mustRead != null) {
                        Text(inertLine(p.row.item.summary), color = Palette.Ink, fontSize = 13.sp)
                        CommandText(p.row.item.command, Int.MAX_VALUE, seen, tag = "recommended-command")
                    } else Column(seen.testTag("recommended-question")) {
                        Text(p.about, color = Palette.Ink, fontSize = 13.sp)
                        p.effect?.let { Text("${p.answer}: $it", color = Palette.Muted, fontSize = 13.sp) }
                    }
                    if (!vm.readyToSend(p)) Text("Scroll to the end of this to include it.", color = Palette.OrangeInk, fontSize = 13.sp)
                    // Any agent can write into the coordinator's folder, so the name stands alone here.
                    val source = if (p.hint != null && p.row != null) suggestedText(p.hint.copy(coordinator = false), p.row.item, p.agent)
                        else "recommended by ${p.by}"
                    Text("${p.answer} · $source", color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            // A name in a suggestion is only what its file says.
            if (r.picks.any { it.hint != null }) Text(HINT_NOTE, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("recommended-note"))
            // Under them all, where reading ends.
            Button(onClick = { vm.answerRecommended(ready, place) }, enabled = ready.isNotEmpty(), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("answer-recommended")) {
                Text("Answer ${ready.size} as recommended", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            if (r.others > 0) Text(if (r.others == 1) "1 needs your own answer" else "${r.others} need your own answer",
                color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("recommended-others"))
        }
    }
}
