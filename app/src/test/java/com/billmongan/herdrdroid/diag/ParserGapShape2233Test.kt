package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.33: a menu the app can't read is in the log as a shape, with nothing of what it said. */
class ParserGapShape2233Test {
    private val rows = listOf("● I sent your answer to more people, no more about this", "", "  Ask  Plan 1.7 ✔   Größe   Submit", "  │ Deploy to alpha.example.org at 10:45?", "  ❯ 1. Yes, use code AB12",
        "       See /srv/data/secret.txt 😀", "    2. Type something else", "  ↑/↓ to navigate · ←/→ to switch · enter to select · esc to cancel")

    @Test fun onlyTheMenusOwnWordsAreKept() = assertEquals(listOf("  Ask  xxxx 0.0 ✔   xxxxx   Submit", "  │ xxxxxx xx xxxxx.xxxxxxx.xxx xx 00:00?",
        "  ❯ 1. xxx, xxx xxxx xx00", "       xxx /xxx/xxxx/xxxxxx.xxx xx", "    2. Type something else",
        "  ↑/↓ to navigate · ←/→ to switch · enter to select · esc to cancel"), ParserGap(0, "claude", "1", rows).shape())

    @Test fun theLogHasTheServerTagTheVersionAndTheSize() {
        DiagLog.clear(); ParserGaps.kept.clear()
        ParserGaps.add(ParserGap(0, "claude", "2.1.354", rows, LinkDiag.serverTag("one"), columns = 94, height = 29))
        val text = DiagLog.text()
        for (s in listOf("claude 2.1.354", LinkDiag.serverTag("one"), "94x29", "↑/↓ to navigate")) assertTrue("$s in $text", s in text)
        for (s in listOf("Deploy", "alpha", "AB12", "secret", "Größe")) assertFalse("$s in $text", s in text)
        DiagLog.clear(); ParserGaps.kept.clear()
    }
}
