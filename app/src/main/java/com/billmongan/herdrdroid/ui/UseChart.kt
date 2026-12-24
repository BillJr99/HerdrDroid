package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.PLOT_MS
import com.billmongan.herdrdroid.herdr.PlotPoint
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Use over the last week, with day marks. [top] is the full height. [ofLimit]: the values are percents, with lines at 80%
 * and 95%; without it [topLabel] says what the height is, and there is no limit line. Estimated parts are dashed.
 */
@Composable
internal fun UseChart(points: List<PlotPoint>, ofLimit: Boolean = true, top: Double = 100.0, topLabel: String? = null) {
    val line = Palette.Blue
    val fill = Palette.BlueSoft
    val grid = Palette.Line
    val warn = Palette.Orange
    val t1 = points.last().at
    val t0 = maxOf(points.first().at, t1 - PLOT_MS)
    val shown = points.filter { it.at >= t0 }
    val estimated = shown.any { it.estimated }
    val zone = ZoneId.systemDefault()
    val said = "Chart of use over the last week" + if (estimated) ", partly estimated" else ""
    Column(Modifier.semantics { contentDescription = said }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(110.dp)) {
            val w = size.width
            val h = size.height
            fun x(t: Long) = (t - t0).toFloat() / (t1 - t0).coerceAtLeast(1) * w
            fun y(v: Double) = h - (v.coerceIn(0.0, top) / top).toFloat() * h
            listOf(0.0, top / 2, top).forEach { g -> drawLine(grid, Offset(0f, y(g)), Offset(w, y(g)), 1f) }
            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
            if (ofLimit) listOf(80.0, 95.0).forEach { g -> drawLine(warn, Offset(0f, y(g)), Offset(w, y(g)), 2f, pathEffect = dash) }
            // A faint mark at each midnight.
            var day = Instant.ofEpochMilli(t0).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            while (day < t1) { drawLine(grid, Offset(x(day), 0f), Offset(x(day), h), 1f); day += 86_400_000 }
            if (shown.size >= 2) {
                val area = Path().apply {
                    moveTo(x(shown.first().at), h)
                    shown.forEach { lineTo(x(it.at), y(it.value)) }
                    lineTo(x(shown.last().at), h)
                    close()
                }
                drawPath(area, fill)
                // One path for each run of the same kind, so the dashes go on from point to point.
                var from = 0
                while (from < shown.lastIndex) {
                    val guess = shown[from + 1].estimated
                    var to = from + 1
                    while (to < shown.lastIndex && shown[to + 1].estimated == guess) to++
                    val run = Path().apply {
                        moveTo(x(shown[from].at), y(shown[from].value))
                        for (k in from + 1..to) lineTo(x(shown[k].at), y(shown[k].value))
                    }
                    drawPath(run, line, style = Stroke(width = 3f, pathEffect = if (guess) dash else null))
                    from = to
                }
                val last = shown.last()
                drawCircle(line, 6f, Offset(x(last.at), y(last.value)), style = if (last.estimated) Stroke(width = 2f) else androidx.compose.ui.graphics.drawscope.Fill)
            }
        }
        val fmt = DateTimeFormatter.ofPattern("EEE M/d", Locale.US)
        Row(Modifier.fillMaxWidth()) {
            Text(Instant.ofEpochMilli(t0).atZone(zone).format(fmt), color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(if (ofLimit) "80% and 95% dashed" else topLabel.orEmpty(), color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text("now", color = Palette.Muted, fontSize = 11.sp)
        }
        if (estimated) Text("The dashed part of the blue line is estimated.", color = Palette.Muted, fontSize = 11.sp, fontStyle = FontStyle.Italic)
    }
}
