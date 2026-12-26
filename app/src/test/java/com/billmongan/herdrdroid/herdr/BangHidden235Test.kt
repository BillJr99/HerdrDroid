package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.questions.BangCard
import org.junit.Assert.*
import org.junit.Test

class BangHidden235Test {
    private val value = "aZ7p9q".repeat(10)
    private fun card(arg: String) = BangCard("s", Pane("p", "t", "w", "claude", Status.IDLE, "", "/work"),
        BangCommands.plain("inspect $arg"), 1)

    @Test fun publicIdentifiersStayVisible() {
        for (id in listOf("ocid1.user.oc1.." + value.lowercase(), "deadbeef".repeat(5), "sha256:" + "abcdef01".repeat(8),
            "12345678-1234-1234-1234-123456789abc", "arn:example:iam::123456789012:user/$value", "i-1234567890abcdef0",
            "ssh-ed25519 $value", "ssh-rsa $value")) {
            val c = card(id)
            assertEquals(id, c.displayed, c.preview)
            assertNull(id, BangCommands.warning(c.displayed))
        }
    }

    @Test fun anUnlabelledLongArgumentHasAWarningAndCanRun() {
        val c = card(value)
        assertFalse(c.masked)
        assertTrue(c.runnable)
        assertEquals("This has a long value that may be a key.", BangCommands.warning(c.displayed))
    }

    @Test fun aKnownSecretStillBlocksRunEvenBesideAPublicId() {
        for (secret in listOf("gh" + "p_" + value.take(36), "password=$value", "Bearer $value", "answer " + "123" + "456")) {
            val c = card("ocid1.user.oc1.." + value.lowercase() + " " + secret)
            assertTrue(c.masked)
            assertFalse(c.preview.contains(secret))
        }
    }
}
