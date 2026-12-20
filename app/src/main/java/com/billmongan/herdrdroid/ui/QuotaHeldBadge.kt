package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaGroupNote
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * The held badge for a pane at or over its usage hold: "Held until <reset time>", or just "Held"
 * when the reading carries no reset time. A live server hold takes precedence over usage.
 */
@Composable
internal fun QuotaHeldBadge(reading: QuotaReading?, model: String? = null, hold: PaneQuotaHold? = null) {
    // The ticker runs only while the pane is held: below the hold there is no reset time to keep
    // current, so the loop exits and the coroutine ends until the reading changes.
    val now by produceState(ZonedDateTime.now(), reading, hold) {
        value = ZonedDateTime.now()
        while (quotaHeldLabel(reading, value, hold) != null) {
            delay(30_000)
            value = ZonedDateTime.now()
        }
    }
    quotaHeldLabel(reading, now, hold)?.let {
        Text(it, color = Palette.OrangeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}
