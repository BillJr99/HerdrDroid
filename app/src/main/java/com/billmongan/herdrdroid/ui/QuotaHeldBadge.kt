package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * The held badge for a pane at or over its usage hold: "Held until <reset time>", or just "Held"
 * when the reading carries no reset time. Nothing is shown when there is no reading or the pane is
 * below the hold.
 */
@Composable
internal fun QuotaHeldBadge(reading: QuotaReading?) {
    val now by produceState(ZonedDateTime.now(), reading) {
        while (true) {
            value = ZonedDateTime.now()
            delay(30_000)
        }
    }
    quotaHeldLabel(reading, now)?.let {
        Text(it, color = Palette.OrangeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
