package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5 (hd235-usage): the one price table prices a reply by kind, and never guesses. */
class PriceTableTest {
    private fun row(provider: String, model: String, input: Long = 1_000_000, cacheRead: Long = 0, cacheWrite: Long = 0, output: Long = 0) =
        UseRow(provider, provider, model, 0, 1, input, output, 0, cacheRead, cacheWrite, 0.0, 0)

    private fun priceOf(provider: String, model: String) = PriceTable.forRef(ModelRef("", provider, model))

    @Test fun knownModelHasAFourKindPrice() {
        val p = priceOf("anthropic", "claude-sonnet-4-5")!!
        val k = kindDollars(row("anthropic", "claude-sonnet-4-5", cacheRead = 1_000_000, cacheWrite = 1_000_000, output = 1_000_000), p)!!
        assertTrue(k.allKnown)
        assertEquals(3.0, k.dollars.input, 0.0001)
        assertEquals(0.30, k.dollars.cachedInput, 0.0001)
        assertEquals(3.75, k.dollars.cacheWrite, 0.0001)
        assertEquals(15.0, k.dollars.output, 0.0001)
    }

    @Test fun freeLocalModelIsZero() {
        val k = kindDollars(row("ollama", "llama3.2"), priceOf("ollama", "llama3.2"))!!
        assertTrue(k.allKnown)
        assertEquals(0.0, k.dollars.total, 0.0001)
    }

    @Test fun unknownModelHasNoPrice() {
        assertNull(priceOf("acme", "mystery-1"))
        assertNull(kindDollars(row("acme", "mystery-1"), null))
        assertNull(dollarsFor(row("acme", "mystery-1"), UseSettings()))
    }

    @Test fun onlyTheExactModelOrADateSuffixIsPriced() {
        assertEquals(1.25, priceOf("openai", "gpt-5")!!.input!!, 0.0001)
        assertEquals(0.25, priceOf("openai", "gpt-5-mini")!!.input!!, 0.0001)
        assertEquals(1.25, priceOf("openai", "gpt-5-20261201")!!.input!!, 0.0001)
        assertEquals(1.25, priceOf("openai", "gpt-5-2026-12-01")!!.input!!, 0.0001)
        assertEquals(1.25, priceOf("openai", "gpt-5@2026-12-01")!!.input!!, 0.0001)
        assertEquals(0.25, priceOf("openai", "gpt-5-mini-20261201")!!.input!!, 0.0001)
        // A newer or different model is not priced by guesswork.
        assertNull(priceOf("openai", "gpt-5-pro"))
        assertNull(priceOf("openai", "gpt-5.6"))
        assertNull(priceOf("anthropic", "claude-sonnet-4-5-6"))
    }

    @Test fun zeroTokensAtAMissingPriceIsZeroAndTokensAreNotKnown() {
        val zero = kindDollars(row("openai", "gpt-5"), priceOf("openai", "gpt-5"))!!
        assertTrue(zero.allKnown)
        assertEquals(0.0, zero.dollars.cacheWrite, 0.0001)
        val some = kindDollars(row("openai", "gpt-5", cacheWrite = 1_000_000, output = 1_000_000), priceOf("openai", "gpt-5"))!!
        assertFalse(some.allKnown)
        assertEquals(0.0, some.dollars.cacheWrite, 0.0001)
        assertEquals(1.25, some.dollars.input, 0.0001)
        assertEquals(10.0, some.dollars.output, 0.0001)
    }

    @Test fun aUserPriceWinsOverTheRecordedCostAndTheTable() {
        val settings = UseSettings(prices = listOf(ModelPrice("acme", "acme", "mystery-1", 2.0, 4.0, 0.0, 0.0)))
        val d = useDollars(listOf(row("acme", "mystery-1", output = 1_000_000)), settings)
        assertTrue(d.known)
        assertTrue(d.estimated)
        assertEquals(2.0, d.kinds!!.input, 0.0001)
        assertEquals(4.0, d.kinds!!.output, 0.0001)
    }

    @Test fun aRecordedCostBeatsTheTableAndIsNotEstimated() {
        val recorded = row("anthropic", "claude-sonnet-4-5").copy(cost = 1.25, uncosted = 0)
        val d = useDollars(listOf(recorded), UseSettings())
        assertEquals(1.25, d.total, 0.0001)
        assertNull(d.kinds)
        assertFalse(d.estimated)
        assertTrue(d.known)
    }

    @Test fun aRecordedCostWithUncostedRowsIsNotUsed() {
        val recorded = row("anthropic", "claude-sonnet-4-5").copy(cost = 1.25, uncosted = 3)
        val d = useDollars(listOf(recorded), UseSettings())
        assertEquals(3.0, d.total, 0.0001)
        assertTrue(d.estimated)
    }

    @Test fun anUnknownModelWithTokensMakesTheRealCostHigher() {
        val d = useDollars(listOf(row("openai", "gpt-5"), row("acme", "mystery-1")), UseSettings())
        assertTrue(d.known)
        assertTrue(d.missing)
        assertEquals(listOf("mystery-1"), d.unpriced)
    }

    @Test fun theLimitBarAndTheLineUseTheSameTotal() {
        val rows = listOf(row("anthropic", "claude-sonnet-4-5"), row("acme", "mystery-1"))
        val settings = UseSettings()
        val d = useDollars(rows, settings)
        val amount = useAmount(rows, LimitUnit.DOLLARS, settings)
        assertEquals(d.total, amount.value, 0.0001)
        assertEquals(d.estimated, amount.estimated)
        assertEquals(d.unpriced, amount.unpriced)
    }

    @Test fun tableCarriesADateAndASource() {
        assertEquals("2026-12-25", PriceTable.DATE)
        assertEquals("https://www.anthropic.com/pricing", PriceTable.sourceFor("anthropic"))
    }
}
