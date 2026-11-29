package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.ContextBand
import com.billmongan.herdrdroid.herdr.contextBand
import com.billmongan.herdrdroid.herdr.contextDescription
import com.billmongan.herdrdroid.herdr.contextLabel
import com.billmongan.herdrdroid.herdr.contextSweep

/**
 * A small pie (a ring with a filled wedge) and "context NN%" for the header (2.2.12). The wedge
 * turns orange at 70% (time for a handoff) and dark orange at 85% (time to reset). An unknown
 * reading is not drawn at all, like a usage limit with no reading. The window the report looked up for the
 * session ("of 1M") is in the spoken description (the header has no tooltip surface).
 */
@Composable
fun ContextPie(percent: Double, modifier: Modifier = Modifier, window: Long? = null) {
    val color = when (contextBand(percent)) {
        ContextBand.OK -> Palette.Blue
        ContextBand.HANDOFF -> Palette.Orange
        ContextBand.RESET -> Palette.OrangeInk
    }
    val track = Palette.Muted
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = contextDescription(percent, window) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(14.dp)) {
            val stroke = 1.5.dp.toPx()
            drawCircle(track, radius = (size.minDimension - stroke) / 2f, style = Stroke(stroke))
            drawArc(color, startAngle = -90f, sweepAngle = contextSweep(percent), useCenter = true,
                topLeft = Offset(stroke * 1.5f, stroke * 1.5f),
                size = Size(size.width - stroke * 3f, size.height - stroke * 3f))
        }
        Text(
            contextLabel(percent), color = if (contextBand(percent) == ContextBand.OK) Palette.Muted else color,
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
