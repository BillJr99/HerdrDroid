package com.billmongan.herdrdroid.notify

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd2218 L4: the quick-settings tile hides the waiting count while the device is locked or secure,
 * so the lock screen leaks no count.
 */
@RunWith(AndroidJUnit4::class)
class WaitingTile2218Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun aLockedDeviceHidesTheCount() {
        assertEquals("Waiting", WaitingTile.tileLabel(2, true))
        assertEquals("Waiting", WaitingTile.tileLabel(1, true))
        assertEquals("Waiting", WaitingTile.tileLabel(0, true))
    }

    @Test fun anUnlockedDeviceKeepsTheCount() {
        assertEquals("2 waiting", WaitingTile.tileLabel(2, false))
        assertEquals("1 waiting", WaitingTile.tileLabel(1, false))
        assertEquals("0 waiting", WaitingTile.tileLabel(0, false))
    }
}
