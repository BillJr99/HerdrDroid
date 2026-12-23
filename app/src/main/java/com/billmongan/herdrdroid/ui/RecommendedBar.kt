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

/** 2.3.0: the top of Waiting on you: what one tap would send, each with who recommends it, and what came of the last. */
@Composable
internal fun RecommendedBar(vm: AppViewModel, r: Recommendations) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    vm.recommendedRun.line?.let { Text(it, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("recommended-result")) }
    if (r.picks.size < 2) return@Column
    // A list that just changed takes no tap that was meant for the one before.
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, modifier = Modifier.fillMaxWidth().tapsOnlyAtRest(r.picks.map { it.stamp })) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.answerRecommended(r.picks) }, shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("answer-recommended")) {
                Text("Answer ${r.picks.size} as recommended", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            r.picks.forEach { p ->
                Column(Modifier.fillMaxWidth().testTag("recommended-row")) {
                    Text("${p.agent} on ${p.server}", color = Palette.Muted, fontSize = 12.sp)
                    Text(p.about, color = Palette.Ink, fontSize = 13.sp)
                    Text("${p.answer} · recommended by ${p.by}", color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (r.others > 0) Text(if (r.others == 1) "1 needs your own answer" else "${r.others} need your own answer",
                color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("recommended-others"))
        }
    }
}
