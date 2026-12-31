package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 2.2.34 (LongCat sweep, Herdr.kt:8026): a screen with a NUL byte never matches, not even its own
 * stored guard. A NUL read stores the [com.billmongan.herdrdroid.herdr] no-match sentinel, and a
 * later NUL read used to compare equal to it, so two different unreadable screens matched. The shell
 * check refuses a NUL screen (card-check.sh); the app-side matcher must agree with it.
 */
class NulGuardCard2234Test {
    private val unreadable = "some question?\u0000" + "x".repeat(20)

    @Test fun aNulScreenStoresTheNoMatchSentinel() {
        assertEquals("0".repeat(64), cardGuardScreen(unreadable, null, "claude"))
    }

    @Test fun aNulScreenNeverMatchesItsOwnGuard() {
        val guard = cardGuardScreen(unreadable, null, "claude")
        assertFalse(cardGuardScreenMatches(unreadable, guard, "claude"))
    }

    @Test fun aNulScreenNeverMatchesAnotherNulGuard() {
        val other = "a different question?\u0000" + "y".repeat(20)
        val guard = cardGuardScreen(other, null, "claude")
        assertFalse(cardGuardScreenMatches(unreadable, guard, "claude"))
    }

    /** hd-held-key-1231: two dialogs the app cannot read never count as the same one, so a key is held, not sent. */
    @Test fun twoUnreadableDialogsAreNeverTheSameOne() {
        val a = checkNotNull(javaClass.getResource("/screens/codex/sim/question.ansi")).readText() + "\u0000"
        val b = checkNotNull(javaClass.getResource("/screens/codex/sim/approval.ansi")).readText() + "\u0000"
        assertNotNull(detectPrompt(a, blocked = false, agent = "codex"))
        assertNotNull(detectPrompt(b, blocked = false, agent = "codex"))
        assertFalse(heldKeyMatches(a, b, "codex"))
    }
}
