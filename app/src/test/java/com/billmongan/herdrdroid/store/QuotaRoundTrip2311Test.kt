package com.billmongan.herdrdroid.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.itemsForModel
import com.billmongan.herdrdroid.herdr.quotaGroupName
import com.billmongan.herdrdroid.herdr.real
import com.billmongan.herdrdroid.quota.estimateQuota
import org.junit.After
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd2311-pace: an estimated window keeps its length and its estimate flag through ServerStore's
 * save and restore, so the Agy Claude/GPT group reads the same after a restart. The estimate is
 * made the way the app makes it ([estimateQuota]) from two real readings of one window.
 */
@RunWith(AndroidJUnit4::class)
class QuotaRoundTrip2311Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val serverId = "agy"

    @After fun tearDown() { AppPrefs(app).forgetQuotas(serverId) }

    @Test fun durationSecondsAndEstimatedSurviveTheRoundTrip() {
        val reset = "2027-01-01T00:00:00Z"
        fun window(at: Long, percent: Double) = QuotaReading(at, listOf(
            QuotaItem("Claude and GPT weekly", percent, reset, group = "claude-gpt-shared", durationSeconds = 604_800L),
        ))
        val estimated = estimateQuota(window(0L, 20.0), window(10 * 60_000L, 30.0), 15 * 60_000L) { 0.5 }!!
        assertTrue(estimated.estimated)
        assertEquals(35.0, estimated.items.single().usedPercent, 1e-6)
        assertEquals(604_800L, estimated.items.single().durationSeconds)

        val gemini = QuotaItem("Gemini weekly", 15.0, reset, group = "gemini-shared", durationSeconds = 604_800L, observedReset = 500_000L)
        val both = estimated.copy(items = estimated.items + gemini)
        AppPrefs(app).saveQuotas(serverId, mapOf("agy" to both))
        val restored = AppPrefs(app).quotas(serverId)["agy"]!!
        assertEquals(estimated.at, restored.at)
        assertEquals(both, restored)
        val item = restored.items.first()
        assertTrue(item.estimated)
        assertEquals(30.0, item.realPercent!!, 1e-6)
        assertEquals(604_800L, item.durationSeconds)
        assertEquals("claude-gpt-shared", item.group)
        assertEquals("Claude and GPT", quotaGroupName(item.group!!))

        // The active model group still selects this window, and the real figure behind the estimate
        // is unchanged, with the same window length.
        assertEquals(listOf(item), restored.itemsForModel("claude"))
        assertEquals(listOf(item), restored.itemsForModel("gpt"))
        assertEquals(listOf(gemini), restored.itemsForModel("gemini"))
        val real = restored.real()
        assertEquals(30.0, real.itemsForModel("gpt").single().usedPercent, 1e-6)
        assertEquals(604_800L, real.itemsForModel("gpt").single().durationSeconds)
        assertEquals("claude-gpt-shared", real.itemsForModel("gpt").single().group)
    }
}
