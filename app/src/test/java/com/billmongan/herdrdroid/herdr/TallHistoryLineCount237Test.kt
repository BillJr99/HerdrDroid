package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * races-6c4835b944: the "no more history" check counted [screenRows], which drops trailing blanks,
 * so a full read ending in blank rows looked short and stopped tall-dialog recovery early. The count
 * keeps them.
 */
class TallHistoryLineCount237Test {
    @Test fun trailingBlankRowsStillCountAsLines() {
        assertEquals(4, screenRowCount("one\ntwo\n\n"))
    }

    @Test fun aFullReadIsNotMistakenForTheEndOfHistory() {
        val history = (1..199).joinToString("\n") { "row $it" } + "\n\n"
        assertEquals(201, screenRowCount(history))
        assertTrue("a 200-line read with two trailing blanks is still full", screenRowCount(history) >= 200 - 1)
    }
}
