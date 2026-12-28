package com.billmongan.herdrdroid.cogload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 2.2.22: pausing automatic messages is a 15-minute action, not a switch that stays on. The hold
 * expires by itself and Resume clears it at once.
 */
@RunWith(RobolectricTestRunner::class)
class CogloadPause2222Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val app = RuntimeEnvironment.getApplication()
    private val now = 1_700_000_000_000L
    private val fifteen = 15 * 60_000L

    @Test fun pauseLastsFifteenMinutesAndThenExpires() {
        CogloadPrefs.setQuietAt(app, true, now)
        assertEquals(now + fifteen, CogloadPrefs.quietUntil(app))
        assertTrue(CogloadPrefs.quietAt(app, now))
        assertTrue(CogloadPrefs.quietAt(app, now + fifteen - 1))
        assertFalse(CogloadPrefs.quietAt(app, now + fifteen))
    }

    @Test fun resumeClearsTheHoldAtOnce() {
        CogloadPrefs.setQuietAt(app, true, now)
        CogloadPrefs.setQuietAt(app, false, now + 60_000L)
        assertEquals(0L, CogloadPrefs.quietUntil(app))
        assertFalse(CogloadPrefs.quietAt(app, now + 60_000L))
    }
}
