package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (Bill: "Please stop asking this slop third time I've had to ask"): agent-to-agent relay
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

    @Test fun ordinaryMessagesAreNotSecrets() {
        for (s in listOf(
            "Please review the build.\nKeep  both spaces.",
            "CODED 09baf5d4c36f1e2a3b4c5d6e7f8091a2b3c4d5e6 lane ready",
            "the token here is fine to talk about",
            "see https://example.com/docs and mail me at a" + "@" + "example.org",
            "server 192.0.2.19:2222 is up",
        )) assertFalse(s, RelaySecretScan.found(s))
    }

    @Test fun aLoopingAgentIsHeldAfterFiveMessagesInTenMinutes() {
        val limit = RelayFloodLimit()
        var now = 1_000_000L
        repeat(RelayFloodLimit.MAX) { assertTrue("message ${it + 1}", limit.take("s|p1", now)); now += 1_000 }
        assertFalse("the sixth in ten minutes is held", limit.take("s|p1", now))
        assertFalse(limit.take("s|p1", now + 1))
        // Another pane has its own allowance.
        assertTrue(limit.take("s|p2", now))
        // A held try does not use up the allowance: once the first one is ten minutes old, one more goes.
        assertTrue(limit.take("s|p1", 1_000_000L + RelayFloodLimit.WINDOW_MS))
        assertFalse(limit.take("s|p1", 1_000_000L + RelayFloodLimit.WINDOW_MS))
        assertEquals(5, RelayFloodLimit.MAX)
    }
}
