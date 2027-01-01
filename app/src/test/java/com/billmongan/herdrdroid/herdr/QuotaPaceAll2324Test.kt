package com.billmongan.herdrdroid.herdr

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.quota.resolvePaceWindows
import com.billmongan.herdrdroid.store.AppPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** 2.3.24 (hd-pace-all-agents-0101): pace for every agent, with Vibe and Kiro on the calendar month. */
@RunWith(AndroidJUnit4::class)
class QuotaPaceAll2324Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val zone = ZoneId.of("America/New_York")
    private val day = 86_400_000L

    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0) =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    @After fun tearDown() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        for (id in listOf("srv", "srv2")) prefs.forgetQuotas(id)
    }

    @Test fun vibeAndKiroUseTheCalendarMonthWhenNoResetIsKnown() {
        val now = at(2026, 1, 15, 12)
        val vibe = paceWindowFor(QuotaItem("Vibe usage", 40.0, null), "vibe", zone, now, now)!!
        assertEquals(at(2026, 1, 1), vibe.start)
        assertEquals(at(2026, 2, 1), vibe.end)
        assertTrue("the agent default is an estimate", vibe.estimated)
        val kiro = paceWindowFor(QuotaItem("Kiro usage", 40.0, null), "kiro", zone, now, now)!!
        assertEquals(at(2026, 1, 1), kiro.start)
        assertEquals(at(2026, 2, 1), kiro.end)
        assertNull("a free route has no plan to pace", paceWindowFor(QuotaItem("Flagship free", 40.0, null), "pi", zone, now, now))
    }

    @Test fun theDefaultMonthFollowsTheCalendar() {
        val january = paceWindowFor(QuotaItem("Vibe usage", 40.0, null), "vibe", zone, at(2026, 1, 15, 12), at(2026, 1, 15, 12))!!
        assertEquals(31 * day, january.end - january.start)
        val february = paceWindowFor(QuotaItem("Vibe usage", 40.0, null), "vibe", zone, at(2026, 2, 10, 12), at(2026, 2, 10, 12))!!
        assertEquals(28 * day, february.end - february.start)
    }

    @Test fun twoResetsSeenForOneWindowGiveItsLength() {
        val now = at(2026, 1, 20, 12)
        val jan = at(2026, 1, 1)
        val feb = at(2026, 2, 1)
        val seen = listOf(SeenReset(jan, jan), SeenReset(now, feb))
        val item = QuotaItem("Mystery usage", 30.0, Instant.ofEpochMilli(feb).toString())
        val win = paceWindowFor(item, "codex", zone, now, now, seen)!!
        assertEquals(jan, win.start)
        assertEquals(feb, win.end)
        assertTrue("a length read from history is an estimate", win.estimated)
    }

    @Test fun aSeenCadenceReplacesTheMonthDefaultAtOnce() {
        val now = at(2026, 1, 14, 12)
        val seen = listOf(SeenReset(at(2026, 1, 1), at(2026, 1, 1)), SeenReset(now, at(2026, 1, 8)))
        val item = QuotaItem("Vibe usage", 40.0, Instant.ofEpochMilli(at(2026, 1, 8)).toString())
        val win = paceWindowFor(item, "vibe", zone, now, now, seen)!!
        assertEquals(7 * day, win.end - win.start)
        assertEquals(at(2026, 1, 8), win.start)
        assertTrue("a cadence seen from resets is an estimate", win.estimated)
    }

    @Test fun aSharpDropStartsTheNextWindowAtTheDrop() {
        val now = at(2026, 1, 15, 12)
        val before = QuotaReading(now - 6 * 3_600_000L,
            listOf(QuotaItem("Claude weekly", 80.0, null, durationSeconds = 604_800L)))
        val item = QuotaItem("Claude weekly", 5.0, null, durationSeconds = 604_800L)
        val win = paceWindowFor(item, "claude", zone, now, now, emptyList(), before)!!
        assertEquals(now, win.start)
        assertEquals(now + 7 * day, win.end)
        assertTrue(win.estimated)
    }

    @Test fun anotherWindowOrAccountCannotInventAReset() {
        val now = at(2026, 1, 15, 12)
        val before = QuotaReading(now - 6 * 3_600_000L,
            listOf(QuotaItem("Other window", 80.0, null, durationSeconds = 604_800L)))
        val item = QuotaItem("Claude weekly", 5.0, null, durationSeconds = 604_800L)
        assertNull("a different window's drop says nothing about this one",
            paceWindowFor(item, "claude", zone, now, now, emptyList(), before))
        val otherAccount = before.copy(items = listOf(QuotaItem("Claude weekly", 80.0, null, group = "gemini-shared")))
        assertNull("another account's drop says nothing about this one",
            paceWindowFor(item.copy(group = "claude-gpt-shared"), "agy", zone, now, now, emptyList(), otherAccount))
    }

    @Test fun aStaleReadingInfersNoPace() {
        val now = at(2026, 1, 20, 12)
        val jan = at(2026, 1, 1)
        val feb = at(2026, 2, 1)
        val seen = listOf(SeenReset(jan, jan), SeenReset(now, feb))
        val item = QuotaItem("Mystery usage", 30.0, Instant.ofEpochMilli(feb).toString())
        assertNull(paceWindowFor(item, "codex", zone, now, now - 3 * day, seen))
    }

    @Test fun aResolvedWindowDrivesTheStatusAndSaysItIsEstimated() {
        val now = at(2026, 1, 15, 12)
        val win = PaceWindow(now - 3 * day, now + 4 * day, estimated = true)
        val item = QuotaItem("Vibe usage", 50.0, null, pace = win)
        val pace = paceStatus(listOf(item), now, agent = "vibe")!!
        assertEquals("Above pace", pace.word)
        assertTrue(pace.estimated)
        val status = com.billmongan.herdrdroid.ui.quotaStatus(
            PaneQuotaReading(50.0, Instant.ofEpochMilli(now)), QuotaReading(now, listOf(item)), null,
            Instant.ofEpochMilli(now), agent = "vibe",
        )
        assertEquals("Above pace (week) (estimated)", status)
    }

    @Test fun noBasisKeepsTheFigureAndSaysWhatIsMissing() {
        val now = at(2026, 1, 15, 12)
        val instant = Instant.ofEpochMilli(now)
        val noReset = QuotaReading(now, listOf(QuotaItem("Claude weekly", 35.0, null, durationSeconds = 604_800L)))
        assertEquals("35% used · no reset known",
            com.billmongan.herdrdroid.ui.quotaStatus(PaneQuotaReading(35.0, instant), noReset, null, instant))
        val noLength = QuotaReading(now, listOf(QuotaItem("Unknown window", 35.0, Instant.ofEpochMilli(now + 3_600_000L).toString())))
        assertEquals("35% used · no window length known",
            com.billmongan.herdrdroid.ui.quotaStatus(PaneQuotaReading(35.0, instant), noLength, null, instant))
    }

    @Test fun theResolvedWindowAndSeenResetsSurviveOnThePhone() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.forgetQuotas("srv")
        val now = at(2026, 1, 20, 12)
        val jan = at(2026, 1, 1)
        val feb = at(2026, 2, 1)
        val first = QuotaReading(jan, listOf(QuotaItem("Mystery usage", 10.0, Instant.ofEpochMilli(jan).toString())))
        resolvePaceWindows(prefs, "srv", "codex", first, null, zone, jan)
        val second = resolvePaceWindows(prefs, "srv", "codex",
            QuotaReading(now, listOf(QuotaItem("Mystery usage", 30.0, Instant.ofEpochMilli(feb).toString()))), null, zone, now)
        val win = second.items.single().pace!!
        assertEquals(jan, win.start)
        assertEquals(feb, win.end)
        prefs.saveQuotas("srv", mapOf("codex" to second))

        val restored = AppPrefs(app)
        val item = restored.quotas("srv")["codex"]!!.items.single()
        assertEquals(win, item.pace)
        assertTrue("both resets are kept for the next restart",
            restored.quotaResets.contains("\"reset\":$jan") && restored.quotaResets.contains("\"reset\":$feb"))
    }
}
