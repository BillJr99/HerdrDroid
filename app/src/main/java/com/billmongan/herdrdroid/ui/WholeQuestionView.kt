package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.LoggedQuestion

/** 2.2.20: the whole question as the agent logged it, where its pane shows only a part. Nothing here answers it. */
@Composable
internal fun WholeQuestion(q: LoggedQuestion) {
    Surface(
        Modifier.fillMaxWidth().padding(top = 8.dp).testTag("whole-question"),
        shape = RoundedCornerShape(12.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
    ) {
        SelectionContainer {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("The whole question, from the agent's log", color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Text(q.question, color = Palette.Ink, fontSize = 15.sp)
                q.labels.forEachIndexed { i, label ->
                    Column {
                        Text("${i + 1}. $label", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        q.descriptions.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { Text(it, color = Palette.Muted, fontSize = 14.sp) }
                    }
                }
                Text("The pane shows only part of this. The buttons below answer what it shows now.", color = Palette.Muted, fontSize = 12.5.sp)
            }
        }
    }
}
