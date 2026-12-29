package com.billmongan.herdrdroid.store

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd2313-reset: the 2.3.13 `observedReset` migration in
 * `AppPrefs.quotas`. Readings saved by 2.3.12 carry no
 * `observedReset`; on load it is backfilled from the saved chart
 * history (`quotaHistory`, keyed `"$serverId|$agent"`) at the latest
 * observed refill, then persisted by the next save. Synthetic prefs
 * only: no server, no network, no real history.
 */
@RunWith(AndroidJUnit4::class)
class QuotaHistoryMigration2313Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val t1 = 1_000_000L
    private val t2 = 2_000_000L
    private val t3 = 3_000_000L
    private val label = "Gemini weekly"
    private val reset = "2027-01-01T00:00:00Z"

    @After fun tearDown() {
        val prefs = AppPrefs(app)
        prefs.forgetQuotas("srvA")
        prefs.forgetQuotas("srvB")
        prefs.quotaHistory = "{}"
    }

    /** Old-format reading: every item lacks `observedReset`, as 2.3.12 saved it. */
    private fun oldReading(at: Long, used: Double) = QuotaReading(at, listOf(
        QuotaItem(label, used, reset, "gemini-shared", durationSeconds = 604_800L),
    ))

    private fun writeOldQuotas(server: String, agent: String, reading: QuotaReading) {
        val items = JSONArray()
        reading.items.forEach {
            items.put(JSONObject().put("label", it.label).put("used", it.usedPercent)
                .put("reset", it.resets ?: "").put("group", it.group ?: "")
                .put("estimated", it.estimated).put("manual", it.manual)
                .put("duration", it.durationSeconds))
        }
        val raw = JSONObject().put(agent,
            JSONObject().put("at", reading.at).put("estimated", reading.estimated).put("items", items))
        app.getSharedPreferences("app", Context.MODE_PRIVATE).edit()
            .putString("quota_$server", raw.toString()).apply()
    }

    private fun point(at: Long, used: Double) =
        JSONObject().put("at", at).put("used", JSONObject().put(label, used))

    private fun writeHistory(vararg entries: Pair<String, JSONArray>) {
        val o = JSONObject()
        entries.forEach { (key, points) -> o.put(key, points) }
        AppPrefs(app).quotaHistory = o.toString()
    }

    @Test fun oldReadingBackfillsLatestRefillFromOwnHistory() {
        writeOldQuotas("srvA", "agy", oldReading(t3, 30.0))
        writeHistory("srvA|agy" to JSONArray(listOf(
            point(400_000L, 90.0), point(500_000L, 0.0), point(t1, 80.0), point(t2, 30.0),
        )))
        val item = AppPrefs(app).quotas("srvA")["agy"]!!.items.single()
        // Newest refill first: the 80 -> 30 drop at t2, not the older 90 -> 0 one.
        assertEquals(t2, item.observedReset)
    }

    @Test fun historyIsKeyedByServerAndAgent() {
        writeOldQuotas("srvA", "agy", oldReading(t3, 79.0))
        writeOldQuotas("srvB", "agy", oldReading(t3, 30.0))
        writeHistory(
            "srvB|agy" to JSONArray(listOf(point(t1, 80.0), point(t2, 30.0))),
            "srvA|other" to JSONArray(listOf(point(t1, 80.0), point(t2, 30.0))),
            // Same server, other agent: refill-shaped, must not leak into agy.
            "srvA|agy" to JSONArray(listOf(point(t1, 80.0), point(t2, 79.0))),
        )
        // 80 -> 79 is a correction, not a refill: no reset for srvA's agy reading ...
        assertNull(AppPrefs(app).quotas("srvA")["agy"]!!.items.single().observedReset)
        // ... while srvB's own history backfills normally.
        assertEquals(t2, AppPrefs(app).quotas("srvB")["agy"]!!.items.single().observedReset)
    }

    @Test fun malformedHistoryFallsBackToNullReset() {
        writeOldQuotas("srvA", "agy", oldReading(t3, 30.0))
        AppPrefs(app).quotaHistory = "[[broken"
        val restored = AppPrefs(app).quotas("srvA")["agy"]!!
        assertEquals(oldReading(t3, 30.0).items.single().usedPercent, restored.items.single().usedPercent, 1e-9)
        assertNull(restored.items.single().observedReset)
    }

    @Test fun malformedPointsAreSkippedWithoutFalseRefill() {
        writeOldQuotas("srvA", "agy", oldReading(t3, 79.0))
        writeHistory("srvA|agy" to JSONArray(listOf(
            JSONObject().put("at", "soon").put("used", JSONObject().put(label, 80.0)),
            JSONObject().put("used", JSONObject().put(label, 30.0)),
            JSONObject().put("at", t2).put("used", JSONObject().put(label, 999.0)),
            JSONObject().put("at", t3 + 1_000_000L).put("used", JSONObject().put(label, 0.0)),
            JSONObject().put("at", 0L).put("used", JSONObject().put(label, 0.0)),
            JSONObject().put("at", t2).put("used", JSONObject()),
            point(t2, 79.0),
        )))
        // One valid point is no pair; every refill-shaped point above is
        // unusable (bad stamp, out-of-range percent, future stamp, no value).
        assertNull(AppPrefs(app).quotas("srvA")["agy"]!!.items.single().observedReset)
    }

    @Test fun storedResetSurvivesRoundTripAndZeroMeansNone() {
        val withReset = QuotaReading(t3, listOf(
            QuotaItem(label, 30.0, reset, "gemini-shared", durationSeconds = 604_800L, observedReset = t2),
        ))
        val withoutReset = QuotaReading(t3, listOf(
            QuotaItem(label, 30.0, reset, "gemini-shared", durationSeconds = 604_800L),
        ))
        AppPrefs(app).saveQuotas("srvA", mapOf("agy" to withReset, "other" to withoutReset))
        val restored = AppPrefs(app).quotas("srvA")
        assertEquals(t2, restored["agy"]!!.items.single().observedReset)
        assertNull(restored["other"]!!.items.single().observedReset)
    }

    @Test fun backfilledResetPersistsAfterSave() {
        writeOldQuotas("srvA", "agy", oldReading(t3, 30.0))
        writeHistory("srvA|agy" to JSONArray(listOf(point(t1, 80.0), point(t2, 30.0))))
        val loaded = AppPrefs(app).quotas("srvA")
        assertEquals(t2, loaded["agy"]!!.items.single().observedReset)
        // The next save persists the backfilled marker, so the history is no longer needed.
        AppPrefs(app).saveQuotas("srvA", loaded)
        AppPrefs(app).quotaHistory = "{}"
        assertEquals(t2, AppPrefs(app).quotas("srvA")["agy"]!!.items.single().observedReset)
    }
}
