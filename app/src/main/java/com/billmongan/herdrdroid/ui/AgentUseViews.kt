package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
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
    // 2.3.6: one text for all of it. As texts side by side in a row, a long token count left the price a sliver on the
    // right, broken letter by letter; one text wraps at the words.
    val tokens = "Tokens today ${amountText(summary.today.toDouble(), LimitUnit.TOKENS)} · 7 days ${amountText(summary.week.toDouble(), LimitUnit.TOKENS)}"
    val d = summary.dollars
    Text(
        buildAnnotatedString {
            append(tokens)
            when {
                summary.counting -> append(" so far · still counting")
                d == null || !d.known -> append(" · price not known")
                d.total == 0.0 -> append(" · $0")
                d.estimated -> {
                    append(" · ")
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(amountText(d.total, LimitUnit.DOLLARS) + " estimated") }
                }
                else -> append(" · " + amountText(d.total, LimitUnit.DOLLARS))
            }
        },
        modifier = modifier, color = Palette.Muted, fontSize = 12.sp,
    )
}
