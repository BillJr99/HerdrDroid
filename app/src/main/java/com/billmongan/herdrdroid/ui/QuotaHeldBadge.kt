package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaGroupNote
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

@Composable
internal fun AgentQuota(figure: PaneQuotaReading?, reading: QuotaReading?, model: String?, hold: PaneQuotaHold?) {
    figure?.let { PaneQuotaText(it) }
    val held = liveHold(reading, model, hold)
    if (held == null) {
        Text(quotaStatus(figure, reading, held), color = Palette.Muted, fontSize = 12.sp)
    } else {
        if (figure == null) Text("Quota unknown", color = Palette.Muted, fontSize = 12.sp)
        HeldText(held)
    }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}

internal fun quotaStatus(figure: PaneQuotaReading?, reading: QuotaReading?, held: String?): String = when {
    held != null -> held
    figure == null -> "Quota unknown · Hold unknown"
    reading?.plan == null || quotaAge(figure, java.time.Instant.now()) != null -> "Hold unknown"
    else -> "Below limit"
}

@Composable
internal fun QuotaHeldBadge(reading: QuotaReading?, model: String? = null, hold: PaneQuotaHold? = null) {
    liveHold(reading, model, hold)?.let { HeldText(it) }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}

@Composable
private fun HeldText(label: String) {
    Text(label, color = Palette.OrangeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

@Composable
internal fun liveHold(reading: QuotaReading?, model: String?, hold: PaneQuotaHold?): String? {
    // The ticker runs only while the pane is held: below the hold there is no reset time to keep
    // current, so the loop exits and the coroutine ends until the reading changes.
    val now by produceState(ZonedDateTime.now(), reading, hold, model) {
        value = ZonedDateTime.now()
        while (quotaHeldLabel(reading, value, hold, model) != null) {
            delay(30_000)
            value = ZonedDateTime.now()
        }
    }
    return quotaHeldLabel(reading, now, hold, model)
}
