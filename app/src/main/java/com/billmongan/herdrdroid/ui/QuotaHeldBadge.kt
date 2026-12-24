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
import com.billmongan.herdrdroid.herdr.real
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaGroupNote
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.quota.QUOTA_HOLD_PERCENT
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

@Composable
internal fun AgentQuota(figure: PaneQuotaReading?, reading: QuotaReading?, model: String?, hold: PaneQuotaHold?, agent: String? = null, withServer: Boolean = true) {
    val now by produceState(java.time.Instant.now(), figure) {
        value = java.time.Instant.now()
        if (figure != null) {
            val expires = figure.observedAt.toEpochMilli() + com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
            delay((expires - System.currentTimeMillis()).coerceAtLeast(0) + 1)
            value = java.time.Instant.now()
        }
    }
    figure?.let { PaneQuotaText(it, withServer) }
    val held = liveHold(reading, model, hold)
    if (held == null) {
        Text(quotaStatus(figure, reading, held, now, agent, hold), color = Palette.Muted, fontSize = 12.sp)
    } else {
        if (figure == null && !QuotaProfiles.noPlan(agent)) Text(quotaMissing(reading, agent), color = Palette.Muted, fontSize = 12.sp)
        HeldText(held)
    }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}

internal fun quotaStatus(figure: PaneQuotaReading?, reading: QuotaReading?, held: String?, now: java.time.Instant = java.time.Instant.now(), agent: String? = null, hold: PaneQuotaHold? = null): String {
    // 2.3.0: an estimate never makes a pane look held; the status compares the last real figure. Only a reset that has
    // passed estimates less than that, and then the window is no longer at its limit.
    val last = figure?.realPercent ?: reading?.real()?.plan?.usedPercent ?: figure?.usedPercent
    val realPercent = if (figure?.estimated == true && last != null) minOf(last, figure.usedPercent) else last
    return when {
    held != null -> held
    figure == null && QuotaProfiles.noPlan(agent) -> quotaMissing(reading, agent)
    figure == null -> quotaMissing(reading, agent) + if (reading?.plan == null) " · ${unheld(hold)}" else ""
    // 2.3.1: the user's own limit warns; a hold on it would have come first, as held.
    figure?.manual == true && figure.usedPercent >= QUOTA_HOLD_PERCENT ->
        (if (figure.usedPercent > 100) "Over" else "At") + " the limit you set"
    // Another server's account at its limit is no hold on this pane; only this pane's own server can say that.
    reading?.from != null -> if ((realPercent ?: 0.0) >= QUOTA_HOLD_PERCENT) "At limit on ${reading.from} · ${unheld(hold)}" else unheld(hold)
    reading?.plan == null -> unheld(hold)
    // 2.2.32: an old figure stands beside this with its age, so it says what was so then.
    quotaAge(figure, now) != null -> if ((realPercent ?: 0.0) >= QUOTA_HOLD_PERCENT) "Was at limit" else "Was below limit"
    else -> "Below limit"
    }
}

private fun unheld(hold: PaneQuotaHold?): String = if (hold?.none == true) "No hold" else "Hold unknown"

/**
 * Why a pane has no figure: its route has no plan, nothing reads its agent's usage, nothing was read yet, or its account
 * has a figure per model group and its model isn't known.
 */
internal fun quotaMissing(reading: QuotaReading?, agent: String?): String = when {
    reading?.plan != null -> "Quota depends on the model"
    QuotaProfiles.noPlan(agent) -> "No plan quota"
    agent != null && QuotaProfiles.forAgent(agent)?.hasPassiveSource != true -> "No quota to read"
    else -> "Quota unknown"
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
