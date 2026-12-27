package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * speed-f79e585824: the relay secret scan still finds a token broken by a space or a line break,
 * after the suffix search was made linear with matcher regions instead of rebuilt strings.
 */
class RelayTextSplit237Test {
    @Test fun aTokenBrokenByASpaceIsStillFound() {
        assertTrue(RelayText.split("sk-abcdef01 23456789"))
        assertTrue(RelayText.split("ghp_" + "a".repeat(20) + " " + "b".repeat(5)))
    }

    @Test fun ordinaryWordsAreNotAToken() {
        assertFalse(RelayText.split("hello world"))
        assertFalse(RelayText.split("fix the build\nand run the tests"))
    }
}
