package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.ContextParts
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.amountText

/**
 * One agent's token totals today and over the seven days, with the dollars the one price order gives.
 * A first read that is still going says so; a free route is $0; an estimated figure is in italics.
 * hd238 B: a tap opens [ContextPartsSheet].
 */
@Composable
internal fun AgentUseLine(summary: AgentUseSummary, modifier: Modifier = Modifier, onTap: (() -> Unit)? = null) {
    if (!summary.read) return
    // 2.3.6: one text for all of it. As texts side by side in a row, a long token count left the price a sliver on the
    // right, broken letter by letter; one text wraps at the words.
    val tokens = "Tokens today ${amountText(summary.today.toDouble(), LimitUnit.TOKENS)} · 7 days ${amountText(summary.week.toDouble(), LimitUnit.TOKENS)}"
    val d = summary.dollars
    val conversion = d?.takeIf { it.known }?.let { LocalCosts.current.estimate(it.total, "USD") }
    val text = buildAnnotatedString {
        append(tokens)
        when {
            summary.counting -> append(" so far · still counting")
            d == null || !d.known -> append(" · price not known")
            conversion != null -> {
                append(" · ")
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(conversion) }
            }
            d.total == 0.0 -> append(" · $0")
            d.estimated -> {
                append(" · ")
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(amountText(d.total, LimitUnit.DOLLARS) + " estimated") }
            }
            else -> append(" · " + amountText(d.total, LimitUnit.DOLLARS))
        }
    }
    Text(
        text,
        modifier = modifier.then(
            if (onTap != null) Modifier.clickable(onClickLabel = "What fills this memory") { onTap() } else Modifier
        ),
        color = Palette.Muted, fontSize = 12.sp,
    )
}

/** hd238 B: the sheet is only on screen while its tap is open, never because an answer is already cached. */
internal fun shouldShowPartsSheet(useOpen: Boolean, parts: ContextParts?): Boolean = useOpen && parts != null

/**
 * hd238 B: what fills this agent's memory now. Numbers come from the agent's own log; anything the
 * log does not hold is left out or shown as unknown, never 0 and never invented.
 */
@Composable
internal fun ContextPartsSheet(parts: ContextParts, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What fills this memory", fontWeight = FontWeight.SemiBold) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (parts.total == null) {
                    Text(ContextParts.NO_NUMBERS)
                    return@Column
                }
                Text("Last request: ${parts.total} tokens", fontWeight = FontWeight.SemiBold)
                val held = parts.held
                parts.parts.sortedWith(compareByDescending<com.billmongan.herdrdroid.herdr.ContextPart> { it.chars }.thenBy { it.label }).forEach { part ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(part.label, modifier = Modifier.weight(1f), fontSize = 13.sp)
                        Text(
                            if (part.count != null) "${part.count} pictures"
                            else "${part.chars} characters · about ${part.chars / 4} tokens estimated · " +
                                (if (held > 0) "${part.chars * 100 / held}%" else "unknown"),
                            color = Palette.Muted, fontSize = 12.sp,
                        )
                    }
                }
                val rest = parts.total - parts.estimated
                if (rest >= 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Instructions, tools and the rest", modifier = Modifier.weight(1f), fontSize = 13.sp)
                        Text("about $rest tokens estimated", color = Palette.Muted, fontSize = 12.sp)
                    }
                } else {
                    Text("The parts are estimates and add up to more than the last request.", color = Palette.OrangeInk, fontSize = 12.sp)
                }
                if (parts.cut) Text("Stopped at 60 MB or 3 s; the oldest lines were left out.", color = Palette.OrangeInk, fontSize = 12.sp)
                parts.why?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
            }
        },
    )
}
