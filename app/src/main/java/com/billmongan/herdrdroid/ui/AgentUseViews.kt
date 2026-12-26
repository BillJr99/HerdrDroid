package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.amountText

/**
 * One agent's token totals today and over the seven days, with the dollars the one price order gives.
 * A first read that is still going says so; a free route is $0; an estimated figure is in italics.
 */
@Composable
internal fun AgentUseLine(summary: AgentUseSummary, modifier: Modifier = Modifier) {
    if (!summary.read) return
    if (summary.counting) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tokens today ${amountText(summary.today.toDouble(), LimitUnit.TOKENS)} · 7 days ${amountText(summary.week.toDouble(), LimitUnit.TOKENS)} so far · still counting",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Tokens today ${amountText(summary.today.toDouble(), LimitUnit.TOKENS)} · 7 days ${amountText(summary.week.toDouble(), LimitUnit.TOKENS)}",
            color = Palette.Muted, fontSize = 12.sp,
        )
        val d = summary.dollars
        when {
            d == null || !d.known -> Text(" · price not known", color = Palette.Muted, fontSize = 12.sp)
            d.total == 0.0 -> Text(" · $0", color = Palette.Muted, fontSize = 12.sp)
            else -> Text(
                " · " + amountText(d.total, LimitUnit.DOLLARS) + if (d.estimated) " estimated" else "",
                color = Palette.Muted, fontSize = 12.sp,
                fontStyle = if (d.estimated) FontStyle.Italic else FontStyle.Normal,
            )
        }
    }
}
