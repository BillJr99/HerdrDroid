package com.billmongan.herdrdroid.providerusage

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExchangeRates2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val day = LocalDate.parse("2026-12-29")
    private val xml = """<g:Envelope xmlns:g="urn:test" xmlns="urn:rates"><Cube><Cube time="2026-12-29">
        <Cube currency="USD" rate="1.25"/><Cube currency="CNY" rate="8.0"/>
        <Cube currency="JPY" rate="150"/></Cube></Cube></g:Envelope>"""

    @Test fun displayPreferencesPersistAndManualRatesStayWithTheirPair() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(context)
        assertEquals("USD", prefs.currencyCode)
        assertEquals(false, prefs.dayFirst)
        prefs.currencyCode = "CAD"
        prefs.dayFirst = true
        prefs.setManualRate("USD", "CAD", "1.35")
        val reopened = AppPrefs(context)
        assertEquals("CAD", reopened.currencyCode)
        assertEquals(true, reopened.dayFirst)
        assertEquals("1.35", reopened.manualRate("USD", "CAD"))
        assertEquals("", reopened.manualRate("EUR", "CAD"))
        assertEquals("", reopened.manualRate("USD", "AUD"))
        reopened.setManualRate("USD", "CAD", "")
        assertEquals("", AppPrefs(context).manualRate("USD", "CAD"))
    }

    @Test fun lookupWinsAndKeepsItsOwnDate() {
        val rates = requireNotNull(readRates(xml, day.plusDays(2)))
        val costs = CostDisplay("EUR", rates, mapOf("USD" to "0.5"))
        assertEquals("Est. EUR 8.00 · ECB Tue 12/29", costs.estimate(10.0, "USD"))
        assertEquals("Est. EUR 1.00 · ECB Tue 29/12", costs.copy(dayFirst = true).estimate(8.0, "CNY"))
        assertEquals("Est. JPY 120 · ECB Tue 12/29", costs.copy(target = "JPY").estimate(1.0, "USD"))
        assertEquals("Est. USD 1.25 · ECB Tue 12/29", CostDisplay(rates = rates).estimate(1.0, "EUR"))
        assertNull(costs.estimate(10.0, "EUR"))
        assertNull(costs.estimate(10.0, "tokens"))
    }

    @Test fun noLookupUsesOnlyTheMatchingManualRateOrDatedCache() {
        val fallback = CostDisplay("EUR", manual = mapOf("USD" to "0.5"))
        assertEquals("Est. EUR 5.00 · manual", fallback.estimate(10.0, "USD"))
        assertNull(fallback.estimate(10.0, "CNY"))
        val cached = fallback.copy(rates = readRates(xml, day), offline = true)
        assertEquals("Est. EUR 5.00 · manual", cached.estimate(10.0, "USD"))
        assertEquals("Est. EUR 1.00 · cached ECB Tue 12/29", cached.estimate(8.0, "CNY"))
        for (bad in listOf("0", "-1", "Infinity", "NaN", "1e9", "", "0.0")) {
            assertNull(fallback.copy(manual = mapOf("USD" to bad)).estimate(10.0, "USD"))
        }
    }

    @Test fun invalidRepliesDoNotSupplyPrices() {
        assertNull(readRates(xml, day.minusDays(1)))
        assertNull(readRates(xml.replace("1.25", "0"), day))
        assertNull(readRates(xml.replace("CNY", "USD"), day))
        assertNull(readRates(xml.dropLast(5), day))
        assertNull(readRates("<!DOCTYPE foo>" + xml, day))
    }
}
