package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.billmongan.herdrdroid.herdr.ContextBand
import com.billmongan.herdrdroid.herdr.contextBand
import com.billmongan.herdrdroid.herdr.contextDescription
import com.billmongan.herdrdroid.herdr.contextLabel
import com.billmongan.herdrdroid.herdr.contextSweep
import kotlinx.coroutines.delay

internal const val CONTEXT_TOOLTIP_TIMEOUT_MS = 10_000L

/**
 * A small pie (a ring with a filled wedge) for the header (2.2.12, updated 2.2.13). The title bar
 * renders only the pie; tapping it opens a compact "context NN%" tooltip that dismisses when
 * tapping elsewhere or after 10 seconds, while the spoken description keeps the percentage, token
 * window ("of 1M"), and handoff/reset warnings. An unknown reading is not drawn at all.
 */
@Composable
fun ContextPie(
    percent: Double,
    modifier: Modifier = Modifier,
    window: Long? = null,
    resetKey: Any? = null,
) {
    val color = when (contextBand(percent)) {
        ContextBand.OK -> Palette.Blue
        ContextBand.HANDOFF -> Palette.Orange
        ContextBand.RESET -> Palette.OrangeInk
    }
    val track = Palette.Muted
    var showTooltip by remember(resetKey) { mutableStateOf(false) }
    LaunchedEffect(showTooltip) {
        if (showTooltip) {
            delay(CONTEXT_TOOLTIP_TIMEOUT_MS)
            showTooltip = false
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .testTag("context-pie")
                .clickable(role = Role.Button, onClickLabel = "Show context usage") { showTooltip = !showTooltip }
                .semantics(mergeDescendants = true) { contentDescription = contextDescription(percent, window) },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(16.dp)) {
                val stroke = 1.6.dp.toPx()
                drawCircle(track, radius = (size.minDimension - stroke) / 2f, style = Stroke(stroke))
                drawArc(
                    color, startAngle = -90f, sweepAngle = contextSweep(percent), useCenter = true,
                    topLeft = Offset(stroke * 1.5f, stroke * 1.5f),
                    size = Size(size.width - stroke * 3f, size.height - stroke * 3f),
                )
            }
        }
        if (showTooltip) {
            Popup(
                alignment = Alignment.BottomEnd,
                offset = IntOffset(0, with(LocalDensity.current) { 30.dp.roundToPx() }),
                onDismissRequest = { showTooltip = false },
                properties = PopupProperties(
                    focusable = true,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = true,
                ),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Palette.Card,
                    border = BorderStroke(1.dp, Palette.Line),
                    shadowElevation = 4.dp,
                    modifier = Modifier.testTag("context-pie-tooltip"),
                ) {
                    Text(
                        contextLabel(percent),
                        color = if (contextBand(percent) == ContextBand.OK) Palette.Ink else color,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
