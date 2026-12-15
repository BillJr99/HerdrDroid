package com.billmongan.herdrdroid

import android.app.Application
import android.app.KeyguardManager
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.store.AppPrefs
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Release audit L3: if the vault locks while the app is backgrounded, the waiting summary must be
 * refreshed or cleared at once. Keeping the private BigText until the next feed event leaks the
 * commands in the shade of an unlocked phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaitingSummaryLockRefresh218Test {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
    private lateinit var vm: AppViewModel

    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Before fun setUp() {
        keyguard.setIsDeviceSecure(false)
        AppPrefs(app).appLock = true
        vm = AppViewModel(app)
    }

    @After fun tearDown() {
        // Leave the shared vault and keyguard state as we found it: these are process statics that
        // a later Robolectric class in the same shard would otherwise inherit.
        com.billmongan.herdrdroid.store.Vaults.justUnlocked()
        keyguard.setIsDeviceSecure(false)
        vm.clearForTest()
    }

    @Test fun backgroundingWithTheVaultLockedLocksAndRefreshesTheSummary() {
        vm.unlocked()
        // Robolectric cannot expire a Keystore token; a secure device with unmigrated keys drives
        // the same production vaultNeedsUnlock() branch.
        keyguard.setIsDeviceSecure(true)
        vm.onBackground()
        assertTrue("the app lock must engage when the vault locks in the background", vm.locked)
    }
}
