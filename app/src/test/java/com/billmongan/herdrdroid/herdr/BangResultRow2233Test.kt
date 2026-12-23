package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Test

/** 2.2.33: with no "! " row in view, words in a result row (after Claude's U+23BF) are not the command shown as run. */
class BangResultRow2233Test {
    private val rule = "\u2500".repeat(60)

    @Test fun aResultRowThatHoldsTheCommandsWordsIsNotTheCommand() {
        val screen = listOf("\u25CF Bash(cat notes)", "  \u23BF  rm -rf build", "", rule, "\u276F ", rule, "  ? for shortcuts")
            .joinToString("\n")
        assertFalse(bangCommandShown(screen, "rm -rf build", "claude"))
    }
}
