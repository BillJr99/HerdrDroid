package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaGroupNote
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

@Composable
internal fun AgentQuota(figure: PaneQuotaReading?, reading: QuotaReading?, model: String?, hold: PaneQuotaHold?, agent: String? = null) {
    val now by produceState(java.time.Instant.now(), figure) {
        value = java.time.Instant.now()
        if (figure != null) {
            val expires = figure.observedAt.toEpochMilli() + com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
            delay((expires - System.currentTimeMillis()).coerceAtLeast(0) + 1)
            value = java.time.Instant.now()
        }
    }
    figure?.let { PaneQuotaText(it) }
    val held = liveHold(reading, model, hold)
    if (held == null) {
        Text(quotaStatus(figure, reading, held, now, agent), color = Palette.Muted, fontSize = 12.sp)
    } else {
        if (figure == null && !QuotaProfiles.noPlan(agent)) Text("Quota unknown", color = Palette.Muted, fontSize = 12.sp)
        HeldText(held)
    }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}

internal fun quotaStatus(figure: PaneQuotaReading?, reading: QuotaReading?, held: String?, now: java.time.Instant = java.time.Instant.now(), agent: String? = null): String = when {
    held != null -> held
    figure == null && QuotaProfiles.noPlan(agent) -> "No plan quota"
    figure == null -> "Quota unknown · Hold unknown"
    reading?.plan == null || quotaAge(figure, now) != null -> "Hold unknown"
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
    // A missing report can produce a fresh timestamp on every composition. Publish only
    // the displayed label so restarting the ticker cannot trigger another composition.
    fun label() = quotaHeldLabel(reading, ZonedDateTime.now(), hold, model)
    val initial = label() ?: return null
    val held by produceState<String?>(initial, reading, hold, model) {
        value = initial
        while (value != null) {
            delay(30_000)
            value = label()
        }
    }
    return held
}
