package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.limitFromForm
import com.billmongan.herdrdroid.ui.limitTargets
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import com.billmongan.herdrdroid.ui.priceFromForm
import com.billmongan.herdrdroid.ui.quotaStatus
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.1: limits the user sets, on OpenCode use made up here. The provider texts are made up too; no real one is known yet. */
class ManualLimit231Test {
    private val hour = 3_600_000L
    private val zone = "America/New_York"
    private fun ms(text: String) = LocalDateTime.parse(text).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
    private val now = ms("2026-12-23T12:00")
    private val acme = LimitTarget("", "acme")

    private fun row(input: Long = 1_000_000, tier: Long = 0, cost: Double = 0.0, model: String = "m-1", provider: String = "acme", output: Long = 0, reasoning: Long = 0, read: Long = 0, write: Long = 0) =
        UseRow("", provider, model, tier, 1, input, output, reasoning, read, write, cost, if (cost > 0) 0 else 1)
    private fun price(input: Double = 2.0, above: Long? = null, high: Double? = null) = ModelPrice("", "acme", "m-1", input, 10.0, 0.5, 4.0, above, high)
    private fun limit(amount: Double = 10.0, unit: LimitUnit = LimitUnit.DOLLARS, target: LimitTarget = acme, hold: Boolean = false, id: String = "l1", anchor: LocalDateTime? = null,
        every: Int = 24, period: LimitPeriod = LimitPeriod.HOURS) = ManualLimit(id, target, amount, unit, every, period, anchor, zone, hold)
    private fun use(vararg rows: UseRow, id: String = "l1", at: Long = now, okAt: Long = 0, hitAt: Long = 0, screen: Map<String, Long> = emptyMap(), series: List<UseStep> = emptyList()) =
        OpenCodeUse(at, mapOf(id to rows.toList(), DAY_WINDOW to rows.toList()), series, hour, mapOf("p1" to ModelRef("", "acme", "m-1")),
            listOf(ProviderSaid("", "acme", okAt, hitAt)), screenHits = screen)
    private val pane = Pane("p1", "t1", "w1", "opencode", Status.IDLE, "", "/work/a")
    private fun reading(use: OpenCodeUse?, settings: UseSettings, real: QuotaReading? = null, at: Long = now) = manualReading(real, use, settings, "p1", "/work/a", at)
    private fun held(r: QuotaReading?) = quotaHeldLabel(r, Instant.ofEpochMilli(now).atZone(ZoneId.of(zone)))

    @Test fun aRollingWindowEndsNow() {
        assertEquals(now - 24 * hour, limit().startsAt(now))
        assertNull(limit().resetsAt(now))
        assertEquals(ms("2026-11-23T12:00"), limit(every = 1, period = LimitPeriod.MONTHS).startsAt(now))
    }

    @Test fun aFixedWindowRunsFromResetToReset() {
        val weekly = limit(every = 1, period = LimitPeriod.WEEKS, anchor = LocalDateTime.parse("2026-12-28T17:57"))
        assertEquals(ms("2026-12-21T17:57"), weekly.startsAt(now))
        assertEquals(ms("2026-12-28T17:57"), weekly.resetsAt(now))
        assertEquals("a reset starts the next window", ms("2026-12-28T17:57"), weekly.startsAt(ms("2026-12-28T17:57")))
        val past = weekly.copy(anchor = LocalDateTime.parse("2026-01-05T17:57"))
        assertEquals(ms("2026-12-21T17:57"), past.startsAt(now))
    }

    @Test fun aMonthWithoutThe31stDoesNotMoveTheNext() {
        val monthly = limit(every = 1, period = LimitPeriod.MONTHS, anchor = LocalDateTime.parse("2026-01-31T09:00"))
        assertEquals(ms("2026-02-28T09:00"), monthly.startsAt(ms("2026-03-10T00:00")))
        assertEquals(ms("2026-03-31T09:00"), monthly.resetsAt(ms("2026-03-10T00:00")))
    }

    @Test fun aDailyResetKeepsItsClockTimeOverTheHourChange() {
        val daily = limit(every = 1, period = LimitPeriod.DAYS, anchor = LocalDateTime.parse("2026-10-30T08:00"))
        assertEquals(ms("2026-11-01T08:00"), daily.startsAt(ms("2026-11-01T20:00")))
    }

    @Test fun dollarsFromTokensAndTheUsersPrices() {
        val settings = UseSettings(prices = listOf(price()))
        val got = useAmount(listOf(row(input = 1_000_000, output = 100_000, reasoning = 100_000, read = 2_000_000, write = 500_000)), LimitUnit.DOLLARS, settings)
        assertEquals(2.0 + 1.0 + 1.0 + 1.0 + 2.0, got.value, 1e-9)
        assertTrue(got.estimated)
    }

    @Test fun aLongPromptCostsTheHigherPrice() {
        val settings = UseSettings(prices = listOf(price(above = 200_000, high = 6.0)))
        fun dollars(tier: Long) = useAmount(listOf(row(tier = tier)), LimitUnit.DOLLARS, settings).value
        assertEquals(2.0, dollars(0), 1e-9)
        assertEquals(6.0, dollars(200_000), 1e-9)
        assertEquals("another model's step counts the same way", 6.0, dollars(500_000), 1e-9)
        assertEquals("a blank higher price is the usual one", 2.0, useAmount(listOf(row(tier = 200_000)), LimitUnit.DOLLARS, UseSettings(prices = listOf(price(above = 200_000)))).value, 1e-9)
    }

    @Test fun twoHoursOfTheSameUseBothCount() {
        assertEquals(4.0, useAmount(listOf(row(), row()), LimitUnit.DOLLARS, UseSettings(prices = listOf(price()))).value, 1e-9)
    }

    @Test fun aNotedCostIsNoEstimateAndNoPriceIsNoZero() {
        val noted = useAmount(listOf(row(cost = 1.25)), LimitUnit.DOLLARS, UseSettings())
        assertEquals(UseAmount(1.25), noted)
        val none = useAmount(listOf(row()), LimitUnit.DOLLARS, UseSettings())
        assertTrue(none.unknown)
        assertEquals(listOf("m-1"), none.unpriced)
        assertNull(limitUse(limit(), use(row()), UseSettings(listOf(limit())), now).percent)
        assertNull("so the pane shows no 0%", reading(use(row()), UseSettings(listOf(limit()))))
        assertFalse("a price of 0 is a price", useAmount(listOf(row()), LimitUnit.DOLLARS, UseSettings(prices = listOf(price(input = 0.0)))).unknown)
    }

    @Test fun aLimitOnlyWarnsUnlessTheUserTurnsTheHoldOn() {
        val rows = row(input = 6_000_000)
        val warns = reading(use(rows), UseSettings(listOf(limit()), listOf(price())))!!
        val item = warns.items.single()
        assertEquals(120.0, item.usedPercent, 1e-9)
        assertTrue(item.estimated && item.manual && warns.estimated)
        assertNull(held(warns))
        assertFalse(CrossServerNotice.quotaSkips(warns, 95))
        val holds = reading(use(rows), UseSettings(listOf(limit(hold = true)), listOf(price())))
        assertEquals("Held", held(holds))
        assertTrue(CrossServerNotice.quotaSkips(holds, 95))
        val tokens = reading(use(rows), UseSettings(listOf(limit(1_000_000.0, LimitUnit.TOKENS))))!!
        assertFalse("counted tokens are no estimate", tokens.items.single().estimated)
        assertNull("and still hold nothing", held(tokens))
    }

    @Test fun aLimitThatHoldsIsNotHiddenByAFullerOneThatWarns() {
        val settings = UseSettings(listOf(limit(5_000_000.0, LimitUnit.TOKENS, id = "l1"), limit(1_000_000.0, LimitUnit.TOKENS, id = "l2").copy(target = LimitTarget(dir = "/work/a"))
            , limit(6_000_000.0, LimitUnit.TOKENS, id = "l3", hold = true)))
        val read = use(row(input = 6_000_000)).let { it.copy(windows = mapOf("l1" to it.windows.getValue("l1"), "l2" to it.windows.getValue("l1"), "l3" to it.windows.getValue("l1"))) }
        assertEquals("Held", held(reading(read, settings)))
    }

    @Test fun thePaneSaysEstimatedAndSetByYou() {
        val r = reading(use(row(input = 6_000_000)), UseSettings(listOf(limit(every = 1, period = LimitPeriod.DAYS)), listOf(price())))
        val figure = shownPaneQuota(r, pane)!!
        assertEquals("Quota day 120% (estimated, limit set by you)", paneQuotaLabel(figure, Instant.ofEpochMilli(now)))
        assertEquals("Over the limit you set", quotaStatus(figure, r, null, Instant.ofEpochMilli(now), "opencode"))
    }

    @Test fun aRealReadingWins() {
        val real = QuotaReading(now, listOf(QuotaItem("Weekly", 12.0, null)))
        assertEquals(real, reading(use(row(), hitAt = now - hour), UseSettings(listOf(limit()), listOf(price())), real))
    }

    @Test fun theProvidersLimitTextIsARealReadingUntilTheWindowPasses() {
        val settings = UseSettings(listOf(limit()), listOf(price()))
        val r = reading(use(row(), hitAt = now - hour), settings)!!
        assertEquals(100.0, r.items.single().usedPercent, 0.0)
        assertFalse(r.items.single().estimated || r.items.single().manual)
        assertTrue(held(r)!!.startsWith("Held until"))
        assertEquals(now + 23 * hour, spendLimitHit(use(hitAt = now - hour), ModelRef("", "acme", "m-1"), null, settings, now)!!.until)
        assertNull("the window has passed", spendLimitHit(use(hitAt = now - 25 * hour), ModelRef("", "acme", "m-1"), null, settings, now))
        assertNull("a later reply went through", spendLimitHit(use(hitAt = now - hour, okAt = now), ModelRef("", "acme", "m-1"), null, settings, now))
        assertNull("another provider", spendLimitHit(use(hitAt = now - hour), ModelRef("", "other", "m-1"), null, settings, now))
        val noLimit = reading(use(hitAt = now - hour), UseSettings())!!
        assertNull("without a limit nobody knows the end", noLimit.items.single().resets)
        assertEquals("Held", held(noLimit))
    }

    @Test fun theLimitTextOnAScreenCountsForEveryPaneOfTheAccount() {
        val read = use(okAt = now - 2 * hour, screen = mapOf("p2" to now - hour)).let { it.copy(panes = it.panes + ("p2" to ModelRef("", "acme", "m-2"))) }
        assertEquals("Held", held(reading(read, UseSettings())))
        assertNull("the text is older than a reply", reading(read.copy(providers = listOf(ProviderSaid("", "acme", now, 0))), UseSettings()))
    }

    @Test fun onlyAPlainStatementIsALimitText() {
        for (yes in listOf("Spend limit reached. It will reset in 3 hours", "Spend limit reached, try again after 5 PM", "You have hit your spend limit until tomorrow",
            "Error: Spend limit reached", "┃ You have exceeded your spending limit.", "Your spend limit of $10 has been reached", "APIError: monthly spend-limit exceeded [retrying in 5s]"))
            assertTrue(yes, spendLimitOnScreen("some reply\n$yes\n> ask anything"))
        for (no in listOf("Rate limit reached", "Requests stop when the spend limit is reached", "the text \"spend limit reached\" is matched", "The spend limit was not exceeded",
            "Has the spend limit been reached?", "Set a spend limit", "x".repeat(150) + " spend limit reached", ""))
            assertFalse(no, spendLimitOnScreen(no))
    }

    @Test fun anOldReadSaysNothingOfANewWindow() {
        val fixed = limit(1_000_000.0, LimitUnit.TOKENS, every = 1, period = LimitPeriod.DAYS, anchor = LocalDateTime.parse("2026-12-23T13:00"))
        val settings = UseSettings(listOf(fixed))
        assertNotNull(reading(use(row()), settings, at = now + hour / 2))
        assertNull(reading(use(row()), settings, at = now + 2 * hour))
        assertNull(limitUse(fixed, use(row()), settings, now + 2 * hour).percent)
    }

    @Test fun whichPanesALimitCovers() {
        val ref = ModelRef("", "acme", "m-1")
        assertTrue(acme.covers(ref, "/work/a"))
        assertFalse(LimitTarget("work", "acme").covers(ref, "/work/a"))
        assertTrue(LimitTarget("", "acme", "m-1").covers(ref, "/x"))
        assertFalse(LimitTarget("", "acme", "m-2").covers(ref, "/x"))
        assertTrue(LimitTarget(dir = "/work/a").covers(null, "/work/a"))
        assertFalse("a pane whose account is not known", acme.covers(null, "/work/a"))
        assertTrue(LimitTarget().covers(null, "/x"))
    }

    @Test fun settingsComeBackAsSaved() {
        val s = UseSettings(listOf(limit(hold = true), limit(5.0, LimitUnit.REQUESTS, LimitTarget(dir = "/work/a"), id = "l2", anchor = LocalDateTime.parse("2026-12-28T17:57"), period = LimitPeriod.WEEKS, every = 2)),
            listOf(price(above = 200_000, high = 6.0), price().copy(model = "m-2")))
        assertEquals(s, UseSettings.parse(s.toJson()))
        assertEquals(UseSettings(), UseSettings.parse(""))
        val broken = JSONObject(s.toJson()).apply { getJSONArray("limits").getJSONObject(0).put("unit", "PARSECS") }.toString()
        assertEquals(listOf("l2"), UseSettings.parse(broken).limits.map { it.id })
    }

    @Test fun theRequestAndItsReply() {
        val settings = UseSettings(listOf(limit()), listOf(price(above = 200_000)))
        val request = openCodeRequest(settings, listOf(pane.copy(sessionId = "s1")), now)
        assertEquals(now - 8 * 86_400_000L, request.getJSONObject("series").getLong("from"))
        assertEquals(200_000L, request.getJSONArray("tiers").getLong(0))
        assertEquals("acme", request.getJSONArray("windows").getJSONObject(1).getString("provider"))
        val use = parseOpenCodeUse("""{"v":1,"stores":1,"unread":[],"panes":{"p1":["","acme","m-1"]},"windows":{"l1":[["","acme","m-1",200000,2,10,20,3,40,5,0.5,1]]},"series":[[$now,null,"","acme","m-1",0,1,1,1,0,0,0,0,1],[$now,"/work/a","","acme","m-1",0,1,1,1,0,0,0,0,1]],"cut":false,"providers":[["","acme",5,9]]}""", request)!!
        assertEquals(UseRow("", "acme", "m-1", 200_000, 2, 10, 20, 3, 40, 5, 0.5, 1), use.windows.getValue("l1").single())
        assertEquals(listOf(null, "/work/a"), use.series.map { it.dir })
        assertEquals(ProviderSaid("", "acme", 5, 9), use.providers.single())
        assertNull(use.problem)
        assertNull(parseOpenCodeUse("""{"ok":false,"why":"no log"}""", request))
        assertNull(parseOpenCodeUse("", request))
        assertNotNull(use.copy(stores = 0).problem)
        assertNotNull(use.copy(unread = listOf("layout")).problem)
    }

    @Test fun theChartRollsAndMarksWhatIsEstimated() {
        val steps = listOf(UseStep(now - 30 * hour, null, row(input = 1_000_000, cost = 1.0)), UseStep(now - 2 * hour, null, row(input = 2_000_000, model = "m-2")),
            UseStep(now - 2 * hour, "/work/a", row(input = 2_000_000, model = "m-2")))
        val read = use(series = steps)
        val tokens = usePlot(read, acme, null, LimitUnit.TOKENS, UseSettings())
        assertEquals(2_000_000.0, tokens.last().value, 0.0)
        assertEquals(1_000_000.0, tokens.first().value, 0.0)
        assertTrue(tokens.none { it.estimated })
        val settings = UseSettings(listOf(limit(4.0)), listOf(price(input = 1.0).copy(model = "m-2")))
        val percents = usePlot(read, acme, limit(4.0), LimitUnit.DOLLARS, settings)
        assertEquals(25.0, percents.first().value, 1e-9)
        assertFalse(percents.first().estimated)
        assertEquals(50.0, percents.last().value, 1e-9)
        assertTrue(percents.last().estimated)
        assertTrue(usePlot(read.copy(cut = true), acme, null, LimitUnit.TOKENS, UseSettings()).isEmpty())
    }

    @Test fun amountsRead() {
        assertEquals("$10", amountText(10.0, LimitUnit.DOLLARS))
        assertEquals("$3.10", amountText(3.1, LimitUnit.DOLLARS))
        assertEquals("$0.01 or less", amountText(0.004, LimitUnit.DOLLARS))
        assertEquals("1.2M tokens", amountText(1_234_567.0, LimitUnit.TOKENS))
        assertEquals("100k tokens", amountText(100_000.0, LimitUnit.TOKENS))
        assertEquals("1 request", amountText(1.0, LimitUnit.REQUESTS))
        assertEquals("$10 per 24 hours for acme", limit().label)
        assertEquals("$10 a week for m-1 in work", limit(target = LimitTarget("work", "acme", "m-1"), every = 1, period = LimitPeriod.WEEKS).label)
    }

    @Test fun theForms() {
        fun form(amount: String = "10", every: String = "24", period: LimitPeriod = LimitPeriod.HOURS, rolls: Boolean = true, date: String = "", time: String = "", target: LimitTarget? = acme) =
            limitFromForm(target, amount, LimitUnit.DOLLARS, every, period, rolls, date, time, false, ZoneId.of(zone))
        assertEquals(limit(), form().first!!.copy(id = "l1"))
        assertFalse("an edited limit never keeps the use of the old one", form().first!!.id == form().first!!.id)
        for (bad in listOf(form(amount = "0"), form(amount = "ten"), form(every = "0"), form(every = "1.5"), form(target = null), form(rolls = false, date = "soon"),
            form(rolls = false, date = "2026-12-28", time = "25:00"), form(every = "13", period = LimitPeriod.MONTHS))) { assertNull(bad.first); assertNotNull(bad.second) }
        assertNotNull(form(every = "12", period = LimitPeriod.MONTHS).first)
        assertEquals(LocalDateTime.parse("2026-12-28T07:30"), form(rolls = false, date = "2026-12-28", time = "7:30").first!!.anchor)
        val ref = ModelRef("", "acme", "m-1")
        val typed = listOf("2", "10", "0.5", "4", "200,000", "6", "", "", "")
        assertEquals(price(above = 200_000, high = 6.0), priceFromForm(ref, typed).first)
        assertNull(priceFromForm(ref, typed.mapIndexed { i, t -> if (i == 1) "" else t }).first)
        assertNull(priceFromForm(ref, typed.mapIndexed { i, t -> if (i == 4) "" else t }).first)
    }

    @Test fun aLimitCanBeForAPaneAModelAnAccountOrAll() {
        val names = limitTargets(use(row()), listOf(pane.copy(tabLabel = "oc-1"), pane.copy(id = "p2", tabLabel = "oc-2"), pane.copy(id = "p3", agent = "claude"))).map { it.second }
        assertEquals(listOf("Account: acme", "Model: m-1", "Pane: oc-1, oc-2 (every session in its folder)", "All of OpenCode on this server"), names)
    }
}
