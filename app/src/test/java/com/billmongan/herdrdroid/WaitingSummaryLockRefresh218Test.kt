package com.billmongan.herdrdroid

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Vaults
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        Vaults.justUnlocked()
        keyguard.setIsDeviceSecure(false)
        vm.clearForTest()
    }

    private fun summaryText() = app.getSystemService(NotificationManager::class.java)
        .activeNotifications.single { it.id == Notify.WAITING_NOTIFICATION_ID }
        .notification.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT).toString()

    private fun postUnlockedSummary() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        vm.unlocked()
        val pane = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/work")
        val source = QuestionSource("srv", "Server", true, pane)
        val prompt = Prompt("List files?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)))
        vm.questionsFeed.aggregator.update(listOf(source))
        vm.questionsFeed.aggregator.applyRead(source, QuestionRead(prompt, Any()))
        vm.refreshWaitingSummaryAndTile()
        assertTrue("the unlocked summary shows the question", summaryText().contains(prompt.question))

    }

    @Test fun aVaultThatExpiresWhileAwayCannotLeaveThePrivateQuestionPosted() {
        postUnlockedSummary()
        vm.onBackground()
        assertFalse(vm.locked)
        keyguard.setIsDeviceSecure(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(Vaults.WINDOW_SECONDS.toLong() + 1))
        assertEquals(Notify.LOCKED_TEXT, summaryText())
    }

    @Test fun aBackgroundFeedRefreshStaysPrivateUntilAnUnlockedReturn() {
        postUnlockedSummary()
        vm.onBackground()
        vm.refreshWaitingSummaryAndTile()
        assertEquals(Notify.LOCKED_TEXT, summaryText())
        vm.onForeground()
        assertTrue(summaryText().contains("List files?"))
    }

    @Test fun backgroundingWithTheVaultLockedLocksAndRefreshesTheSummary() {
        postUnlockedSummary()
        // Robolectric cannot expire a Keystore token; a secure device with unmigrated keys drives
        // the same production vaultNeedsUnlock() branch.
        keyguard.setIsDeviceSecure(true)
        vm.onBackground()
        assertTrue("the app lock must engage when the vault locks in the background", vm.locked)
        assertEquals(Notify.LOCKED_TEXT, summaryText())
    }
}
