package com.billmongan.herdrdroid.herdr

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.quota.resolvePaceWindows
import com.billmongan.herdrdroid.quota.seenResets
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.paceStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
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
        prefs.quotaMonths = "{}"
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

    @Test fun movingRelativeResetsAreOneResetNotACadenceOfMinutes() {
        val base = at(2026, 1, 1, 12)
        val seen = listOf(SeenReset(base, base), SeenReset(base + 60_000L, base + 60_000L), SeenReset(at(2026, 1, 8, 12), at(2026, 1, 8, 12)))
        val item = QuotaItem("Mystery usage", 30.0, Instant.ofEpochMilli(at(2026, 1, 8, 12)).toString())
        val win = paceWindowFor(item, "codex", zone, at(2026, 1, 9, 12), at(2026, 1, 9, 12), seen)!!
        assertEquals(7 * day, win.end - win.start)
    }

    @Test fun aMissedResetIsADoubleNotTheCadence() {
        val jan = at(2026, 1, 1)
        val jan8 = at(2026, 1, 8)
        val jan22 = at(2026, 1, 22)
        val seen = listOf(SeenReset(jan, jan), SeenReset(jan8, jan8), SeenReset(jan22, jan22))
        val item = QuotaItem("Mystery usage", 30.0, Instant.ofEpochMilli(jan22).toString())
        val win = paceWindowFor(item, "codex", zone, jan22 + day, jan22 + day, seen)!!
        assertEquals(7 * day, win.end - win.start)
    }

    @Test fun aProviderResetEndsTheMonthDefaultThere() {
        val now = at(2026, 1, 10, 12)
        val reset = at(2026, 1, 15, 12)
        val item = QuotaItem("Vibe usage", 40.0, Instant.ofEpochMilli(reset).toString())
        val win = paceWindowFor(item, "vibe", zone, now, now)!!
        assertEquals(at(2025, 12, 15, 12), win.start)
        assertEquals(reset, win.end)
        assertTrue(win.estimated)
    }

    @Test fun aKnownLengthWithNoResetHasNoPaceAtAll() {
        val now = at(2026, 1, 15, 12)
        assertNull(paceWindowFor(QuotaItem("Vibe weekly", 40.0, null), "vibe", zone, now, now))
        assertNull(paceWindowFor(QuotaItem("Kiro 5-hour", 40.0, null), "kiro", zone, now, now))
    }

    @Test fun aRiseAcrossTheMonthBoundaryMeansItWasNoReset() {
        val now = at(2026, 1, 1, 12)
        val before = QuotaReading(at(2025, 12, 30, 12), listOf(QuotaItem("Vibe usage", 60.0, null)))
        val item = QuotaItem("Vibe usage", 65.0, null)
        assertNull(paceWindowFor(item, "vibe", zone, now, now, emptyList(), before))
        val fallen = item.copy(usedPercent = 20.0)
        assertNotNull(paceWindowFor(fallen, "vibe", zone, now, now, emptyList(), before))
    }

    @Test fun aFirstReadingAlreadyMostUsedInTheMonthsFirstDaysHasNoBasis() {
        val now = at(2026, 1, 1, 12)
        assertNull(paceWindowFor(QuotaItem("Vibe usage", 65.0, null), "vibe", zone, now, now))
        assertNotNull(paceWindowFor(QuotaItem("Vibe usage", 20.0, null), "vibe", zone, now, now))
    }

    @Test fun aMissedResetStillUsesTheSeenCadenceWhenTheLengthIsKnown() {
        val now = at(2026, 2, 5, 12)
        val jan1 = at(2026, 1, 1)
        val jan8 = at(2026, 1, 8)
        val seen = listOf(SeenReset(jan1, jan1), SeenReset(jan8, jan8))
        val item = QuotaItem("Mystery usage", 30.0, null, durationSeconds = 604_800L)
        val win = paceWindowFor(item, "codex", zone, now, now, seen)!!
        assertEquals(7 * day, win.end - win.start)
        assertTrue(win.estimated)
        assertTrue("now must lie inside the window", now in win.start until win.end)
    }

    @Test fun aMonthAnchoredToSeenResetsIsStillEstimated() {
        val now = at(2026, 2, 15, 12)
        val feb1 = at(2026, 2, 1)
        val mar1 = at(2026, 3, 1)
        val seen = listOf(SeenReset(feb1, feb1), SeenReset(now, mar1))
        val item = QuotaItem("Gemini monthly", 40.0, null)
        val win = paceWindowFor(item, "agy", zone, now, now, seen)!!
        assertTrue("the reset was inferred, so the window is an estimate", win.estimated)
    }

    @Test fun aProviderCorrectionIsNotAReset() {
        val now = at(2026, 1, 15, 12)
        val before = QuotaReading(now - 6 * 3_600_000L,
            listOf(QuotaItem("Claude 3 day", 80.0, null, durationSeconds = 259_200L)))
        val item = QuotaItem("Claude 3 day", 35.0, null, durationSeconds = 259_200L)
        assertNull("a sharp correction with no reset is not a refill",
            paceWindowFor(item, "claude", zone, now, now, emptyList(), before))
    }

    @Test fun aZoneChangeDoesNotBecomeACadence() {
        val old = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            val a = resetMillis("2026-02-01", at(2026, 1, 15, 12))!!
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            val b = resetMillis("2026-02-01", at(2026, 1, 15, 13))!!
            assertTrue("same text, different zone", a != b)
            val now = at(2026, 2, 1, 6)
            val win = paceWindowFor(QuotaItem("Kiro usage", 20.0, null), "kiro", ZoneId.of("UTC"), now, now,
                listOf(SeenReset(at(2026, 1, 15, 12), a, "2026-02-01"), SeenReset(at(2026, 1, 15, 13), b, "2026-02-01")))!!
            assertTrue("one reset named in two zones stays a month default, marked estimated", win.estimated)
            assertTrue(win.end - win.start in 28 * day..31 * day)
        } finally {
            java.util.TimeZone.setDefault(old)
        }
    }

    @Test fun aSharpDropStartsTheNextWindowAtTheDrop() {
        val now = at(2026, 1, 15, 12)
        val before = QuotaReading(now - 6 * 3_600_000L,
            listOf(QuotaItem("Claude weekly", 80.0, null, durationSeconds = 604_800L)))
        val item = QuotaItem("Claude weekly", 0.0, null, durationSeconds = 604_800L)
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

    @Test fun aLongCadenceIsNotNamedAfterAShortLabel() {
        val now = at(2026, 2, 5, 12)
        val seen = listOf(SeenReset(at(2026, 1, 1), at(2026, 1, 1)), SeenReset(at(2026, 1, 15), at(2026, 1, 15)))
        val item = QuotaItem("Mystery weekly", 60.0, null, pace = paceWindowFor(
            QuotaItem("Mystery weekly", 60.0, null), "codex", zone, now, now, seen)!!)
        val status = com.billmongan.herdrdroid.ui.quotaStatus(
            PaneQuotaReading(60.0, Instant.ofEpochMilli(now)), QuotaReading(now, listOf(item)), null,
            Instant.ofEpochMilli(now),
        )
        assertEquals("Above pace (14 day) (estimated)", status)
    }

    @Test fun aRefillIsKeptAsASeenResetAndStartsTheNextMonth() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.forgetQuotas("srv2")
        val jan = at(2026, 1, 1, 12)
        val jan8 = at(2026, 1, 8, 12)
        val first = QuotaReading(jan, listOf(QuotaItem("Vibe usage", 60.0, null)))
        val second = QuotaReading(jan8, listOf(QuotaItem("Vibe usage", 0.0, null)))
        resolvePaceWindows(prefs, "srv2", "vibe", first, null, zone, jan)
        val resolved = resolvePaceWindows(prefs, "srv2", "vibe", second, first, zone, jan8)
        val win = resolved.items.single().pace!!
        assertEquals(jan8, win.start)
        assertEquals(at(2026, 2, 8, 12), win.end)
        assertTrue(win.estimated)
    }

    @Test fun twoRefillsAWeekApartMakeTheWindowWeekly() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.forgetQuotas("srv2")
        fun resolve(at: Long, used: Double, previous: QuotaReading?) =
            resolvePaceWindows(prefs, "srv2", "vibe", QuotaReading(at, listOf(QuotaItem("Vibe usage", used, null))), previous, zone, at)
        val jan1 = at(2026, 1, 1, 12)
        val jan8 = at(2026, 1, 8, 12)
        val jan10 = at(2026, 1, 10, 12)
        val jan15 = at(2026, 1, 15, 12)
        val r1 = resolve(jan1, 80.0, null)
        val r2 = resolve(jan8, 0.0, r1)
        val r3 = resolve(jan10, 70.0, r2)
        val r4 = resolve(jan15, 0.0, r3)
        val win = r4.items.single().pace!!
        assertEquals(7 * day, win.end - win.start)
        assertTrue(win.estimated)
    }

    @Test fun aRefutedMonthStaysOffAcrossARestartUntilARefill() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.quotaMonths = "{}"
        prefs.forgetQuotas("srv")
        fun resolve(at: Long, used: Double, previous: QuotaReading?) =
            resolvePaceWindows(prefs, "srv", "vibe", QuotaReading(at, listOf(QuotaItem("Vibe usage", used, null))), previous, zone, at)
        val dec31 = at(2025, 12, 31, 12)
        val r1 = resolve(dec31, 64.0, null)
        assertNotNull("a December reading still fits its own month", r1.items.single().pace)
        val jan1 = at(2026, 1, 1, 12)
        assertNull("a rise across the boundary refutes the month", resolve(jan1, 65.0, r1).items.single().pace)
        val jan2 = at(2026, 1, 2, 12)
        val r3 = resolve(jan2, 66.0, resolve(jan1, 65.0, r1))
        assertNull(r3.items.single().pace)
        val jan5 = at(2026, 1, 5, 12)
        val r4 = resolve(jan5, 67.0, r3)
        assertNull("the refutation is kept, not re-guessed each reading", r4.items.single().pace)
        val restarted = AppPrefs(app)
        val jan20 = at(2026, 1, 20, 12)
        val r5 = resolvePaceWindows(restarted, "srv", "vibe",
            QuotaReading(jan20, listOf(QuotaItem("Vibe usage", 68.0, null))), r4, zone, jan20)
        assertNull("the refutation survives a restart", r5.items.single().pace)
        val jan22 = at(2026, 1, 22, 12)
        val r6 = resolvePaceWindows(restarted, "srv", "vibe",
            QuotaReading(jan22, listOf(QuotaItem("Vibe usage", 0.0, null))), r5, zone, jan22)
        val win = r6.items.single().pace!!
        assertEquals("a refill starts one month from its moment", jan22, win.start)
        assertEquals(at(2026, 2, 22, 12), win.end)
    }

    @Test fun aDayOnlyLabelReadAgainIsOneStoredReset() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.quotaMonths = "{}"
        prefs.forgetQuotas("srv")
        val start = at(2026, 1, 1, 8)
        for (i in 0 until 25) {
            val at = start + i * 2 * 3_600_000L
            resolvePaceWindows(prefs, "srv", "codex",
                QuotaReading(at, listOf(QuotaItem("Mystery usage", 10.0, "2026-01-08"))), null, zone, at)
        }
        assertEquals("the same truncated label read again replaces, never adds", 1,
            seenResets(prefs, "srv", "codex", null, "Mystery usage").size)
    }

    @Test fun twoRealWeeklyResetsKeptApartGiveACadence() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.quotaMonths = "{}"
        prefs.forgetQuotas("srv")
        val jan1 = at(2026, 1, 1, 12)
        val jan8 = at(2026, 1, 8, 12)
        for (i in 0 until 15) {
            val at = jan1 + i * 3_600_000L
            resolvePaceWindows(prefs, "srv", "codex",
                QuotaReading(at, listOf(QuotaItem("Mystery usage", 10.0, Instant.ofEpochMilli(jan1).toString()))), null, zone, at)
        }
        for (i in 0 until 15) {
            val at = jan8 + i * 3_600_000L
            resolvePaceWindows(prefs, "srv", "codex",
                QuotaReading(at, listOf(QuotaItem("Mystery usage", 10.0, Instant.ofEpochMilli(jan8).toString()))), null, zone, at)
        }
        val seen = seenResets(prefs, "srv", "codex", null, "Mystery usage")
        assertEquals("two real resets stay apart through repeated reads", 2, seen.size)
        val win = paceWindowFor(QuotaItem("Mystery usage", 10.0, null), "codex", zone, jan8 + day, jan8 + day, seen)!!
        assertEquals(7 * day, win.end - win.start)
    }

    @Test fun aCadenceOfAMonthUsesTheCalendarNotFlatDays() {
        val jan31 = at(2026, 1, 31, 12)
        val feb28 = at(2026, 2, 28, 12)
        val mar31 = at(2026, 3, 31, 12)
        val feb = paceWindowFor(QuotaItem("Mystery usage", 20.0, null), "codex", zone, feb28 - 3_600_000L, feb28 - 3_600_000L,
            listOf(SeenReset(jan31, jan31), SeenReset(feb28, feb28)))!!
        assertEquals(feb28, feb.end)
        assertEquals("one calendar month before the end", at(2026, 1, 28, 12), feb.start)
        val mar = paceWindowFor(QuotaItem("Mystery usage", 20.0, null), "codex", zone, mar31 - 3_600_000L, mar31 - 3_600_000L,
            listOf(SeenReset(jan31, jan31), SeenReset(feb28, feb28), SeenReset(mar31, mar31)))!!
        assertEquals(mar31, mar.end)
        assertEquals("February 28 is one month before March 31", feb28, mar.start)
    }

    @Test fun aReadingFromTheLastDayOfTheMonthIsNotJudgedAgainstTheNextOne() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.quotaMonths = "{}"
        prefs.forgetQuotas("srv")
        val jan31 = at(2026, 1, 31, 23, 50)
        val feb1 = at(2026, 2, 1, 0, 5)
        val old = resolvePaceWindows(prefs, "srv", "vibe",
            QuotaReading(jan31, listOf(QuotaItem("Vibe usage", 80.0, null))), null, zone, feb1)
        assertNull("an old-month reading shows no month pace", old.items.single().pace)
        assertTrue("and sets no refutation", JSONObject(prefs.quotaMonths).length() == 0)
        val feb2 = at(2026, 2, 2, 12)
        val fresh = resolvePaceWindows(prefs, "srv", "vibe",
            QuotaReading(feb2, listOf(QuotaItem("Vibe usage", 2.0, null))), old, zone, feb2)
        val win = fresh.items.single().pace!!
        assertEquals(at(2026, 2, 1), win.start)
        assertEquals(at(2026, 3, 1), win.end)
    }

    @Test fun leapFebruaryHasTwentyNineDays() {
        val leap = paceWindowFor(QuotaItem("Vibe usage", 40.0, null), "vibe", zone, at(2024, 2, 10, 12), at(2024, 2, 10, 12))!!
        assertEquals(29 * day, leap.end - leap.start)
    }

    @Test fun screenReadingsFromDifferentAccountsDoNotShareAResetHistory() {
        val prefs = AppPrefs(app)
        prefs.quotaResets = "{}"
        prefs.forgetQuotas("srv")
        val jan8 = at(2026, 1, 8)
        val jan9 = at(2026, 1, 9)
        val a = QuotaReading(at(2026, 1, 1, 12), listOf(QuotaItem("Antigravity usage", 10.0, Instant.ofEpochMilli(jan8).toString())))
        val b = QuotaReading(at(2026, 1, 2, 12), listOf(QuotaItem("Antigravity usage", 10.0, Instant.ofEpochMilli(jan9).toString())))
        resolvePaceWindows(prefs, "srv", "agy", a, null, zone, a.at)
        resolvePaceWindows(prefs, "srv", "agy", b, null, zone, b.at)
        assertTrue("group-less Antigravity readings keep no shared cadence",
            seenResets(prefs, "srv", "agy", null, "Antigravity usage").isEmpty())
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
