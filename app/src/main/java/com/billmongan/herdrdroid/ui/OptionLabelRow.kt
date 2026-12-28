package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/** Short visual mark when the full tap status does not fit beside the option label without wrapping it. */
internal fun compactTapStatus(status: String): String = when (status) {
    "\u2713 Sent", "your answer", "your choice" -> "\u2713"
    else -> "\u2026"
}

/**
 * 2.3.8 (hd238-button-press-look): draws an option's leading control, its label, and an optional inline
 * tap status on the label's own row without adding a second line or pushing the label to wrap. The label
 * is always measured at full width first; the full status appears at the end when it fits, falling back to
 * [compactTapStatus] when space is tight (the button's semantics always carry the full words).
 */
@Composable
internal fun OptionLabelRow(
    label: AnnotatedString,
    labelColor: Color,
    statusColor: Color,
    labelTag: String,
    inlineStatus: String?,
    leading: (@Composable () -> Unit)? = null,
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, color = labelColor)
    val statusStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = statusColor)
    SubcomposeLayout { constraints ->
        val gapPx = 8.dp.roundToPx()
        val leadPlaceables = if (leading != null) {
            subcompose("leading", leading).map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        } else emptyList()
        val leadW = leadPlaceables.sumOf { it.width } + (leadPlaceables.size - 1).coerceAtLeast(0) * gapPx
        val leadH = leadPlaceables.maxOfOrNull { it.height } ?: 0
        val leadGap = if (leadW > 0) gapPx else 0
        val maxLabelW = (constraints.maxWidth - leadW - leadGap).coerceAtLeast(0)

        val labelPlaceable = subcompose("label") {
            Text(label, style = labelStyle, modifier = Modifier.testTag(labelTag))
        }.first().measure(Constraints(maxWidth = maxLabelW))

        val rowH = maxOf(leadH, labelPlaceable.height)
        val labelTop = (rowH - labelPlaceable.height) / 2

        var statusPlaceable: androidx.compose.ui.layout.Placeable? = null
        var statusY = 0
        if (inlineStatus != null && maxLabelW > 0) {
            val fullW = measurer.measure(inlineStatus, statusStyle, maxLines = 1, softWrap = false).size.width
            val compact = compactTapStatus(inlineStatus)
            val compactW = measurer.measure(compact, statusStyle, maxLines = 1, softWrap = false).size.width
            val freeFirst = maxLabelW - labelPlaceable.width - gapPx

            var chosen: String? = null
            var centerY = rowH / 2
            if (freeFirst >= fullW) {
                chosen = inlineStatus
            } else {
                val measured = measurer.measure(label, labelStyle, constraints = Constraints(maxWidth = maxLabelW))
                if (measured.lineCount > 1) {
                    val last = measured.lineCount - 1
                    val freeLast = maxLabelW - ceil(measured.getLineRight(last)).toInt() - gapPx
                    centerY = labelTop + ((measured.getLineTop(last) + measured.getLineBottom(last)) / 2f).toInt()
                    chosen = when {
                        freeLast >= fullW -> inlineStatus
                        freeLast >= compactW -> compact
                        else -> null
                    }
                } else if (freeFirst >= compactW) {
                    chosen = compact
                }
            }
            if (chosen != null) {
                val p = subcompose("status") {
                    Text(chosen, style = statusStyle, maxLines = 1, softWrap = false, modifier = Modifier.testTag("choice-inline-status"))
                }.first().measure(Constraints(maxWidth = maxLabelW))
                statusPlaceable = p
                statusY = (centerY - p.height / 2).coerceIn(0, (rowH - p.height).coerceAtLeast(0))
            }
        }

        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else maxOf(leadW + leadGap + labelPlaceable.width, constraints.minWidth)
        layout(width, rowH) {
            var x = 0
            for (lp in leadPlaceables) {
                lp.placeRelative(x, (rowH - lp.height) / 2)
                x += lp.width + gapPx
            }
            labelPlaceable.placeRelative(leadW + leadGap, labelTop)
            statusPlaceable?.let { sp ->
                val sx = (width - sp.width).coerceAtLeast(leadW + leadGap)
                sp.placeRelative(sx, statusY)
            }
        }
    }
}
