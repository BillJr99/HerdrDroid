package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hd235: a span is not a command just because the sentence says "run". A CI run number, a commit hash, a version, a
 * branch, a path and a URL are all values; "run" is a verb only when it asks you something.
 */
class BangNounHd235Test {
    private fun cards(text: String) = BangCommands.find(text).map { it.command }

    /** The user's own text, word for word. */
    @Test fun theReportedTextOpensNoCard() {
        val text = "Both records sent. State at tip `3d4302a` on `feat/simulation`, run `51811550180`:"
        assertEquals(emptyList<String>(), cards(text))
    }

    @Test fun runWithAValueAfterItIsNoRequest() {
        for (text in listOf(
            "CI run `51811550180` is green",
            "run `3d4302a` again",
            "see run `feat/simulation`",
            "the full run `v2.3.4`",
            "run=51808059191",
            "Please run `51808059191`",
            "Run this: `3D4302A`",
            "Run: `README.md`",
            "Status, run `make test`",
            "Please run `feat/simulation`",
        )) assertEquals("no card for: $text", emptyList<String>(), cards(text))
    }

    @Test fun aRealCommandStillOpensACard() {
        assertEquals(listOf("pwd"), cards("Please run `pwd`"))
        assertEquals(listOf("make test"), cards("Please run `make test`"))
        assertEquals(listOf("./setup.sh"), cards("Run `./setup.sh` once"))
        assertEquals(listOf("npm ci"), cards("you can run `npm ci`"))
    }

    @Test fun everyExplicitBangFormStillOpensACard() {
        for (text in listOf("! make test", "Run this: `! make test`", "```\n! make test\n```", "please run `! make test`")) {
            assertTrue("a card for: $text", cards(text).contains("make test"))
        }
    }

    /**
     * "run" followed by a value is a noun. The six shapes from the report, plus "run=id". A bare order before a real
     * command ("Please run `make test`") is not among them and still opens a card.
     */
    @Test fun runWithAValueIsNoRequest() {
        for (text in listOf("State at tip `3d4302a`, run `51811550180`:",
            "CI run `51811550180` is green", "see run `feat/simulation`", "run=51808059191")) {
            assertEquals("no card for: $text", emptyList<String>(), cards(text))
        }
    }

    /** 2.3.7: the user's report, word for word but for the names, and its near shapes. */
    @Test fun aStepForSomeoneElseIsNoRequest() {
        for (text in listOf(
            "Next step is claude's: review the confirmations, then run `make quick lows` once 2.3.6 is on main.",
            "No background shells of mine are running. Next step is claude\u2019s: review the confirmations, then run `make quick lows` once 2.3.6 is on main.",
            "The next step is for codex: run `make test` now.",
            "Next steps for the coordinator: read the log, then run `make test`.",
            "The next step is codex's: run this:\n\n```sh\nmake test\n```",
        )) assertEquals("no card for: $text", emptyList<String>(), cards(text))
    }

    @Test fun aStepForTheReaderStillOpensACard() {
        val before = com.billmongan.herdrdroid.ui.TextQuestion.readers
        try {
            com.billmongan.herdrdroid.ui.TextQuestion.readers = setOf("dev")
            for (text in listOf(
                "The next step is yours: check the plan, then run `make test`.",
                "The next step is Dev's: check the plan, then run `make test`.",
                "The next step is simple: run `make test`.",
                "The next step is claude's. Please run `make test`.",
                "Next step for you: run `make test`.",
            )) assertEquals("a card for: $text", listOf("make test"), cards(text))
        } finally { com.billmongan.herdrdroid.ui.TextQuestion.readers = before }
    }
}
