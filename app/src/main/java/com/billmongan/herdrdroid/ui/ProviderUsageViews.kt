package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.providerusage.ProviderCard
import com.billmongan.herdrdroid.providerusage.summaryLine

/**
 * 2.3.5: one provider's card in the Usage screen's Providers part. Folded to a one-line summary of its most useful
 * figure until tapped; the rows show value, unit, scope, reset and age, and a null figure says why instead of zero.
 */
@Composable
internal fun ProviderCardView(card: ProviderCard) {
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(card.name, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    summary(card),
                    color = Palette.Muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                )
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "Fold ${card.name}" else "Expand ${card.name}",
                    tint = Palette.Muted,
                )
            }
            if (expanded) {
                if (card.overlapNote) {
                    Text(OVERLAP_NOTE, color = Palette.OrangeInk, fontSize = 12.sp)
                }
                for (line in card.lines) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(line.label, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(
                                line.valueText?.let { v -> v + if (line.estimated) " (estimate)" else "" }
                                    ?: "Not available · ${line.unavailableReason ?: "unavailable"}",
                                color = if (line.valueText != null) Palette.Muted else Palette.OrangeInk,
                                fontStyle = if (line.estimated && line.valueText != null) FontStyle.Italic else FontStyle.Normal,
                                fontSize = 13.sp,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        val detail = buildList {
                            add(line.scope)
                            line.reset?.let { add(it) }
                            line.age?.let { add("read $it") }
                        }.joinToString(" · ")
                        Text(detail, color = Palette.Muted, fontSize = 11.sp)
                    }
                }
                Text("From ${card.serverLabel}", color = Palette.Muted, fontSize = 11.sp)
            }
        }
    }
}

/** The providers whose file says nothing yet, under one folded line with their count. */
@Composable
internal fun UnavailableProvidersView(cards: List<ProviderCard>) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Not available", color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            Text(if (expanded) "${cards.size} shown" else "${cards.size}", color = Palette.Muted, fontSize = 12.sp)
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "Fold not available" else "Expand not available",
                tint = Palette.Muted,
            )
        }
        if (expanded) cards.forEach { ProviderCardView(it) }
    }
}

/** The folded summary: the most useful figure the card has. */
private fun summary(card: ProviderCard): String {
    val best = summaryLine(card) ?: return "No figures"
    return best.valueText?.let { v -> best.label + " " + v } ?: "Not available"
}

internal const val OVERLAP_NOTE = "These can be the same money or quota, so they are not added up."
