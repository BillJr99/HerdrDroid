package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
import java.time.Instant
import kotlinx.coroutines.delay

@Composable
internal fun PaneQuotaText(reading: PaneQuotaReading, withServer: Boolean = true) {
    val now by produceState(Instant.now(), reading) {
        while (true) {
            value = Instant.now()
            delay(30_000)
        }
    }
    val text = paneQuotaLabel(reading, now, withServer)
    // The spoken line keeps the server, so a screen reader still says where the figure was read.
    val spoken = paneQuotaLabel(reading, now, true)
    Text(
        text, color = Palette.Muted, fontSize = 12.sp,
        fontStyle = if (reading.estimated) FontStyle.Italic else FontStyle.Normal,
        modifier = Modifier.semantics { contentDescription = if (reading.estimated) "$spoken, estimated" else spoken },
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** [paneQuotaLabel] with an age that keeps counting, for the title bar, which keeps the server name. */
@Composable
internal fun paneQuotaText(reading: PaneQuotaReading): String {
    val now by produceState(Instant.now(), reading) {
        while (true) {
            value = Instant.now()
            delay(30_000)
        }
    }
    return paneQuotaLabel(reading, now)
}

internal fun paneQuotaLabel(reading: PaneQuotaReading, now: Instant, withServer: Boolean = true): String =
    "Quota " + quotaFigure(reading, withServer) + quotaAge(reading, now)?.let { " · $it" }.orEmpty()

/** "week 55%", or "week 55% from Studio" for a figure read on another server when [withServer]. */
internal fun quotaFigure(reading: PaneQuotaReading, withServer: Boolean = true): String =
    reading.window?.let { "$it " }.orEmpty() +
        (if (withServer) quotaShort(reading) else quotaPercent(reading.usedPercent)) +
        listOfNotNull("estimated".takeIf { reading.estimated }, "limit set by you".takeIf { reading.manual })
            .joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }

/** The percent and where it was read, for a place with no room for more. */
internal fun quotaShort(reading: PaneQuotaReading): String =
    quotaPercent(reading.usedPercent) + reading.from?.let { " from $it" }.orEmpty()

/** The age of a figure that is over two hours old, only the last known one, or from a server that can't be reached; another needs none. */
internal fun quotaAge(reading: PaneQuotaReading, now: Instant): String? =
    ago(reading.observedAt.toEpochMilli(), now.toEpochMilli())
        .takeIf { reading.past || reading.offline || now.toEpochMilli() - reading.observedAt.toEpochMilli() > QUOTA_REPORT_MAX_AGE_MS }

/** One format in every place and on every phone: "97.3%". */
internal fun quotaPercent(percent: Double): String =
    java.text.NumberFormat.getNumberInstance(java.util.Locale.US).apply { maximumFractionDigits = 1 }.format(percent) + "%"
