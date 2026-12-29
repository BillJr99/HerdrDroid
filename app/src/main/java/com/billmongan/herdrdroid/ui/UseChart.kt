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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.PlotPoint
import com.billmongan.herdrdroid.herdr.chartAxis
import com.billmongan.herdrdroid.herdr.guideLabel
import com.billmongan.herdrdroid.herdr.placeLabels
import com.billmongan.herdrdroid.herdr.resetLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Use over the last week or over the current window, with guide lines at whole clock times. [top] is the full height. [ofLimit]: the values are percents, with lines at 80%
 * and 95%; without it [topLabel] says what the height is, and there is no limit line. Estimated parts are dashed.
 * With the next [reset] still ahead the axis runs to it, from the window's [start] when that is known.
 */
@Composable
internal fun UseChart(
    points: List<PlotPoint>, ofLimit: Boolean = true, top: Double = 100.0, topLabel: String? = null,
    reset: Long? = null, start: Long? = null, now: Long = System.currentTimeMillis(), previewEnd: Long? = null,
) {
    val line = Palette.Blue
    val fill = Palette.BlueSoft
    val grid = Palette.Line
    val warn = Palette.Orange
    val guide = Palette.Field
    val nowMark = Palette.Muted
    val resetMark = Palette.Ink
    val zone = ZoneId.systemDefault()
    val is24 = LocalQuotaClock24.current
    val dayFirst = LocalDayFirst.current
    // A reading taken a moment after [now] was asked for still belongs on the chart.
    val preview = reset == null && previewEnd != null
    val end = reset ?: previewEnd
    val axis = chartAxis(points.first().at, maxOf(now, points.last().at), end, start, zone)
    val paceColor = Palette.Purple
    val pace = if (ofLimit && start != null && axis.reset != null && axis.from == start && start <= axis.now)
        100.0 * (axis.now - start) / (axis.end - start) else null
    val t0 = axis.from
    val shown = points.filter { it.at >= t0 }
    val estimated = shown.any { it.estimated }
    val resets = axis.reset?.takeUnless { preview }?.let { resetLabel(it, axis.now, zone, is24, dayFirst) }
    val previewText = "Pro rata if started now"
    val said = if (preview) previewText else (if (resets == null) "Chart of use over the last week" else "Chart of use up to the next reset") +
        (if (estimated) ", partly estimated" else "") + resets?.let { ". $it." }.orEmpty()
    Column(Modifier.semantics { contentDescription = said }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(110.dp)) {
            val w = size.width
            val h = size.height
            fun x(t: Long) = (t - t0).toFloat() / (axis.end - t0).coerceAtLeast(1) * w
            fun y(v: Double) = h - (v.coerceIn(0.0, top) / top).toFloat() * h
            listOf(0.0, top / 2, top).forEach { g -> drawLine(grid, Offset(0f, y(g)), Offset(w, y(g)), 1f) }
            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
            if (ofLimit) listOf(80.0, 95.0).forEach { g -> drawLine(warn, Offset(0f, y(g)), Offset(w, y(g)), 2f, pathEffect = dash) }
            val light = PathEffect.dashPathEffect(floatArrayOf(5f, 9f))
            axis.guides.forEach { g -> drawLine(guide, Offset(x(g), 0f), Offset(x(g), h), 1.5f, pathEffect = light) }
            drawLine(nowMark, Offset(x(axis.now).coerceAtMost(w - 1f), 0f), Offset(x(axis.now).coerceAtMost(w - 1f), h), 1.5f)
            if (resets != null) drawLine(resetMark, Offset(w - 1.5f, 0f), Offset(w - 1.5f, h), 3f)
            if (shown.size >= 2) {
                val area = Path().apply {
                    moveTo(x(shown.first().at), h)
                    shown.forEach { lineTo(x(it.at), y(it.value)) }
                    lineTo(x(shown.last().at), h)
                    close()
                }
                drawPath(area, fill)
            }
            if (pace != null) {
                drawLine(paceColor, Offset(0f, y(0.0)), Offset(w, y(100.0)), 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
                drawCircle(paceColor, 3.dp.toPx(), Offset(x(axis.now), y(pace)))
            }
            if (shown.size >= 2) {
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
            }
            shown.lastOrNull()?.let { last ->
                drawCircle(line, 6f, Offset(x(last.at), y(last.value)), style = if (last.estimated) Stroke(width = 2f) else androidx.compose.ui.graphics.drawscope.Fill)
            }
        }
        AxisLabels(
            axis.guides.map { guideLabel(it, axis, zone, is24, dayFirst) to it } + ("now" to axis.now),
            axis.from, axis.end,
        )
        resets?.let { Text(it, color = Palette.Ink, fontSize = 11.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth()) }
        val fmt = DateTimeFormatter.ofPattern(if (dayFirst) "EEE d/M" else "EEE M/d", Locale.US)
        Row(Modifier.fillMaxWidth()) {
            Text(Instant.ofEpochMilli(t0).atZone(zone).format(fmt), color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(if (ofLimit) "80% and 95% dashed" else topLabel.orEmpty(), color = Palette.Muted, fontSize = 11.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        if (preview) Text(previewText, color = paceColor, fontSize = 12.sp)
        else if (pace != null) Text("Pro rata now ${quotaPercent(pace)} · dotted line", color = paceColor, fontSize = 12.sp)
        if (estimated) Text("The dashed part of the blue line is estimated.", color = Palette.Muted, fontSize = 11.sp, fontStyle = FontStyle.Italic)
    }
}

/** Each label under its time; one that would overlap another is left out. The last, "now", always has its place. */
@Composable
private fun AxisLabels(labels: List<Pair<String, Long>>, from: Long, end: Long) {
    Layout({ labels.forEach { Text(it.first, color = Palette.Muted, fontSize = 11.sp, maxLines = 1, softWrap = false) } }, Modifier.fillMaxWidth()) { measurables, constraints ->
        val placed = measurables.map { it.measure(Constraints()) }
        val width = constraints.maxWidth
        val left = placeLabels(labels.map { (it.second - from).toFloat() / (end - from).coerceAtLeast(1) * width },
            placed.map { it.width }, width, 4.dp.roundToPx(), labels.lastIndex)
        layout(width, placed.maxOfOrNull { it.height } ?: 0) {
            placed.forEachIndexed { i, label -> left[i]?.let { label.place(it, 0) } }
        }
    }
}
