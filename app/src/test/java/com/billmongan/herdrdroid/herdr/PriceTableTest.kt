package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3.5 (hd235-usage): the one price table prices a reply by kind, and never guesses. */
class PriceTableTest {
    private fun row(provider: String, model: String, input: Long = 1_000_000, cacheRead: Long = 0, cacheWrite: Long = 0, output: Long = 0) =
        UseRow(provider, provider, model, 0, 1, input, output, 0, cacheRead, cacheWrite, 0.0, 0)

    @Test fun knownModelHasAFourKindPrice() {
        val k = kindDollars(row("anthropic", "claude-sonnet-4-5", input = 1_000_000, cacheRead = 1_000_000, cacheWrite = 1_000_000, output = 1_000_000), PriceTable.forRef(ModelRef("", "anthropic", "claude-sonnet-4-5")))
        assertNotNull(k)
        assertEquals(3.0, k!!.input, 0.0001)
        assertEquals(0.30, k.cachedInput, 0.0001)
        assertEquals(3.75, k.cacheWrite, 0.0001)
        assertEquals(15.0, k.output, 0.0001)
    }

    @Test fun freeLocalModelIsZero() {
        val price = PriceTable.forRef(ModelRef("", "ollama", "llama3.2"))
        assertNotNull(price)
        val k = kindDollars(row("ollama", "llama3.2"), price)!!
        assertEquals(0.0, k.input + k.cachedInput + k.cacheWrite + k.output, 0.0001)
    }

    @Test fun unknownModelHasNoPrice() {
        assertNull(PriceTable.forRef(ModelRef("", "acme", "mystery-1")))
        assertNull(dollarsFor(row("acme", "mystery-1"), UseSettings()))
    }

    @Test fun tableCarriesADateAndASource() {
        assertEquals("2026-12-25", PriceTable.DATE)
        assertEquals("https://www.anthropic.com/pricing", PriceTable.sourceFor("anthropic"))
    }
}