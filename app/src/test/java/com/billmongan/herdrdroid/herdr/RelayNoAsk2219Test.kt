package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19: agent-to-agent relay
 * messages go without a Yes/No question. The checks that stay: a secret in the message blocks it,
 * and one agent can't flood another.
 */
class RelayNoAsk2219Test {
    @Test fun secretsInAMessageAreFound() {
        for (s in listOf(
            "deploy with token=abc123def456",
            "the key is ghp_" + "a".repeat(36),
            "use sk-" + "Z9".repeat(12) + " for the API",
            "AKIA" + "ABCDEFGHIJKLMNOP",
            "Authorization: Bearer " + "x".repeat(24),
            "-----BEGIN RSA " + "PRIVATE KEY-----\nabc\n-----END RSA " + "PRIVATE KEY-----",
            "password: hunter22",
            "slack xoxb-1234567890-abcdef",
            "eyJhbGciOiJI.eyJzdWIiOiIx.SflKxwRJSMeK",
        )) assertTrue(s, RelaySecretScan.found(s))
    }

    /** A key broken over lines or spaces, cut short, in a web address, or with no label at all. */
    @Test fun splitCutOrUnlabelledSecretsAreFound() {
        val mixed = "Zk3vQ9xT7bLm2RwP8sYd" + "4HfN6cJg1KaE5uXo"
        for (s in listOf(
            "use ghp_" + "a".repeat(12) + "\n" + "b".repeat(12) + " for it",
            "use ghp_" + "a".repeat(12) + " " + "b".repeat(12) + " for it",
            "sk-" + "Z9".repeat(4) + "\n  " + "Y8".repeat(6),
            "-----BEGIN " + "PRIVATE KEY-----\nabc",
            "clone https://someone:" + "hunter22" + "@example.com/x.git",
            "Authorization: Basic " + "dXNlcjpwYXNz" + "d29yZDE=",
            "AI" + "za" + "Sy".repeat(17) + "x",
            "AS" + "IA" + "ABCDEFGHIJKLMNOP",
            "bot 123456789:" + "AbCdE".repeat(7),
            "it is " + mixed,
            "it is " + mixed.take(18) + "\n" + mixed.drop(18),
            "it is " + "0f9a".repeat(16),
        )) assertTrue(s, RelaySecretScan.found(s))
    }

    @Test fun ordinaryMessagesAreNotSecrets() {
        for (s in listOf(
            "Please review the build.\nKeep  both spaces.",
            "CODED 09baf5d4c36f1e2a3b4c5d6e7f8091a2b3c4d5e6 lane ready",
            "the token here is fine to talk about",
            "see https://example.com/docs and mail me at a" + "@" + "example.org",
            "server 192.0.2.19:2222 is up",
            "a basic understanding of the parser is enough",
            "see app/src/main/java/com/example/relay/AgentMessageRelayTest.kt",
            "branch hd2219/relay-no-ask, run theSettingIsKeptAcrossARestartAndAServerSwitch",
            "base " + "09baf5d4".repeat(5) + ", then ask again",
        )) assertFalse(s, RelaySecretScan.found(s))
    }

    @Test fun aLoopingAgentIsHeldAfterFiveMessagesInTenMinutes() {
        val limit = RelayFloodLimit()
        val start = 1_000_000L
        repeat(RelayFloodLimit.MAX) { assertTrue("message ${it + 1}", limit.take("s|p1", "C$it", start + it * 1_000)) }
        assertFalse("the sixth in ten minutes is held", limit.take("s|p1", "C5", start + 5_000))
        // Another pane has its own allowance.
        assertTrue(limit.take("s|p2", "C5", start + 5_000))
        // A held try does not use up the allowance: once the first one is ten minutes old, one more goes.
        assertTrue(limit.take("s|p1", "C6", start + RelayFloodLimit.WINDOW_MS))
        assertFalse(limit.take("s|p1", "C7", start + RelayFloodLimit.WINDOW_MS))
        assertEquals(5, RelayFloodLimit.MAX)
    }

    @Test fun theLimitAndTheLastTrySurviveARestart() {
        var saved = ""
        fun limit() = RelayFloodLimit({ saved }, { saved = it })
        limit().let { l ->
            repeat(5) { assertTrue(l.take("s|p1", "C$it", 1_000L)) }
            l.tried("s|p1", "C0", 2_000L)
        }
        val again = limit()
        assertFalse("still held after a restart", again.take("s|p1", "C5", 3_000L))
        assertTrue("a proposal already counted is not counted twice", again.take("s|p1", "C0", 3_000L))
        assertEquals(2_000L, again.lastTry("s|p1", "C0"))
        assertEquals(0L, again.lastTry("s|p1", "C5"))
        saved = "not json"
        assertTrue("a damaged record starts over", limit().take("s|p1", "C9", 3_000L))
    }

    @Test fun relayedTextIsOneLineThatNamesItsSource() {
        assertEquals("[Relay from Claude on A] !id", RelayText.framed("Claude on A", "!id"))
        assertEquals("[Relay from Claude on A] a \u23CE /clear", RelayText.framed("Claude on A", "\r\n a\r\n\n\u2028/clear\u0085"))
        // A name can't close the bracket, break the line or leave it empty.
        assertEquals("[Relay from x) !id (y] hi", RelayText.framed("x] !id\n[y", "hi").replace("  ", " "))
        assertEquals("[Relay from another agent] hi", RelayText.framed(" \n", "hi"))
        assertEquals("a line separator in a pane name", "[Relay from a b c] hi", RelayText.framed("a\u2028b\u2029c", "hi"))
        assertFalse(RelayText.framed("a", "x\u0007y\u001B[2Jz\tq").any { it.isISOControl() })
    }

    @Test fun aBodyOfOnlyInvisibleCharactersHasNoBody() {
        for (t in listOf("\u200B", "\u2060\u200B", " \u2028 \u2029 ", "\u200B\n\u200B", "\u0007")) assertFalse(t, RelayText.hasBody(t))
        for (t in listOf("ok", "\u200Bok", "a\n\u200B")) assertTrue(t, RelayText.hasBody(t))
    }

    @Test fun otherInvisibleCharactersAreNotABody() {
        val invisible = listOf("\uDB40\uDC01" to "tag language", "\uDB40\uDC41" to "tag letter", "\uDB40\uDC7F" to "tag cancel",
            "\u3164" to "hangul filler", "\u115F" to "hangul choseong filler", "\u1160" to "hangul jungseong filler",
            "\uFFA0" to "halfwidth hangul filler", "\u2800" to "braille blank", "\uFE0F" to "variation selector",
            "\uDB40\uDD00" to "variation selector supplement", "\u034F" to "grapheme joiner", "\u3164\u2800\uFE0F \uDB40\uDC41" to "mixed")
        for ((t, name) in invisible) assertFalse(name, RelayText.hasBody(t))
    }

    @Test fun visibleTextOfEveryKindIsABody() {
        val visible = listOf("\uD83D\uDE00" to "emoji", "\u2764\uFE0F" to "emoji with a variation selector",
            "\uD83D\uDC69\u200D\uD83D\uDCBB" to "emoji with a joiner",
            "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F" to "flag made of tag characters",
            "\uD55C\uAE00" to "real hangul", "\u2801" to "real braille", "\u05E9\u05DC\u05D5\u05DD" to "hebrew",
            "\u0645\u0631\u062D\u0628\u0627" to "arabic", "\u200Fa" to "right-to-left mark then a letter")
        for ((t, name) in visible) assertTrue(name, RelayText.hasBody(t))
    }

    @Test fun onlyTheAgentsWholeMessageInItsLatestTurnIsStandalone() {
        val frame = CrossServerFrame("K7P3QX", "Hermes on server1", "Check it")
        val raw = fixtureMessageFrame(frame.code, frame.text)
        fun shown(vararg items: Item) = standaloneFrame(frame, items.toList())
        assertTrue(shown(UserItem("u", "send"), TextItem("t", raw)))
        assertTrue(shown(UserItem("u", "send"), TextItem("t", "```\n$raw\n```"), TextItem("t2", "Done.")))
        assertTrue(shown(UserItem("u", "send"), TextItem("t", "```text\n\n$raw\n\n```\n")))
        assertFalse("other text around it", shown(UserItem("u", "send"), TextItem("t", "The test has:\n$raw")))
        assertFalse("other text after it", shown(UserItem("u", "send"), TextItem("t", "$raw\nas an example")))
        assertFalse("two frames", shown(UserItem("u", "send"), TextItem("t", "$raw\n" + fixtureMessageFrame("M4N5P6", "b"))))
        assertFalse("an older turn", shown(UserItem("u", "send"), TextItem("t", raw), UserItem("u2", "thanks")))
        assertFalse("the user's own text", shown(UserItem("u", raw)))
        assertFalse("another message under the same code", shown(UserItem("u", "send"), TextItem("t", fixtureMessageFrame(frame.code, "Else"))))
        assertFalse(shown(TextItem("t", "```\n\n\n```")))
        assertFalse(standaloneFrame(frame, emptyList()))
    }

    @Test fun theCardNeverShowsTheSecret() {
        val token = "ghp_" + "Ab1".repeat(12)
        for (s in listOf("use $token now", "use ${token.take(20)}\n${token.drop(20)} now", "use ${token.take(12)} ${token.drop(12)} now")) {
            val shown = RelaySecretScan.hidden(s)
            assertFalse(shown, "Ab1Ab1" in shown)
            assertFalse(shown, RelaySecretScan.found(shown))
        }
    }
}
