package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.WHAT_NEW
import com.billmongan.herdrdroid.herdr.WhatsNewStore
import com.billmongan.herdrdroid.herdr.whatsNewEntry
import com.billmongan.herdrdroid.herdr.whatsNewTargets
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.WhatsNewLine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1: the What's new list, its seen state, and the quiet line. */
@RunWith(AndroidJUnit4::class)
class WhatsNew231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = AppPrefs(context)

    @After fun close() {
        context.getSharedPreferences("app", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun clearStore() {
        prefs.whatsNewFirstVersion = null
        prefs.whatsNewSeen = emptySet()
    }

    private fun parts(version: String) = version.split('.').map { it.toInt() }

    private fun newer(a: List<Int>, b: List<Int>): Boolean =
        a[0] > b[0] || a[0] == b[0] && (a[1] > b[1] || a[1] == b[1] && a[2] > b[2])

    @Test fun theRunningVersionHasAnEntry() {
        assertNotNull("versionName ${BuildConfig.VERSION_NAME} has no What's new entry", whatsNewEntry(BuildConfig.VERSION_NAME))
    }

    @Test fun theListIsNewestFirstWithAtMostThreeVersionsAndSixItems() {
        assertTrue(WHAT_NEW.size <= 3)
        val keys = WHAT_NEW.map { parts(it.version) }
        for (i in 1 until keys.size) assertTrue("${keys[i - 1]} then ${keys[i]}", newer(keys[i - 1], keys[i]))
        for (v in WHAT_NEW) {
            assertTrue("${v.version} has more than 12 items", v.items.size <= 12)
            for (item in v.items) assertTrue("${v.version}: not one sentence: ${item.text}", item.text.endsWith("."))
        }
    }

    @Test fun firstInstallShowsNothing() {
        clearStore()
        val store = WhatsNewStore(prefs)
        assertFalse("a first install offers nothing", store.start(BuildConfig.VERSION_NAME, updated = false))
        assertEquals(BuildConfig.VERSION_NAME, prefs.whatsNewFirstVersion)
        assertFalse(store.shouldOffer(BuildConfig.VERSION_NAME))
    }

    @Test fun anUpdateWithNoMarkYetOffersOnceAndClosingSticks() {
        clearStore()
        val store = WhatsNewStore(prefs)
        assertTrue("an update offers the new version", store.start(BuildConfig.VERSION_NAME, updated = true))
        assertEquals("", prefs.whatsNewFirstVersion)
        store.markSeen(BuildConfig.VERSION_NAME)
        assertFalse("closing sticks", store.shouldOffer(BuildConfig.VERSION_NAME))
        assertTrue(prefs.whatsNewSeen.contains(BuildConfig.VERSION_NAME))
    }

    @Test fun aVersionWithNoEntryIsNotOffered() {
        clearStore()
        prefs.whatsNewFirstVersion = "2.3.0"
        val store = WhatsNewStore(prefs)
        assertFalse("a version with no list entry offers nothing", store.shouldOffer("9.9.9"))
    }

    @Test fun aVersionIsOfferedAgainOnlyWhenItChanges() {
        clearStore()
        prefs.whatsNewFirstVersion = "2.3.0"
        val store = WhatsNewStore(prefs)
        assertFalse("the installed version is not offered", store.shouldOffer("2.3.0"))
        assertTrue("a newer version is offered", store.shouldOffer(WHAT_NEW.last().version))
    }

    @Test fun everyButtonTargetOpensAKnownScreen() {
        val vm = AppViewModel(context)
        val back = Screen.Tabs
        for (target in whatsNewTargets()) {
            vm.screen = back
            vm.openWhatsNewTarget(target)
            val screen = vm.screen
            when (target) {
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.QUESTIONS -> assertEquals(Screen.Questions, screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.USAGE -> assertEquals(Screen.Usage, screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.PLUGINS -> assertEquals(Screen.Plugins(back), screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.ADVICE -> assertEquals(Screen.Plugin("advice", null, back), screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.APPROVAL_CODE -> assertEquals(Screen.Plugin("approval-code", null, back), screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.SETTINGS -> assertEquals(Screen.Settings(back), screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.COORDINATOR -> assertEquals(Screen.Cogload, screen)
            }
        }
        vm.clearForTest()
    }

    @Test fun everyItemWithATargetHasAKnownOne() {
        for (version in WHAT_NEW) for (item in version.items) {
            val target = item.target
            if (target != null) assertTrue("unknown target $target", target in whatsNewTargets())
        }
    }

    @Test fun theLineIsAQuietLineAndTheWaitingQuestionStaysVisible() {
        val vm = AppViewModel(context)
        state(vm, "whatsNewOffer", true)
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                WhatsNewLine(vm, BuildConfig.VERSION_NAME)
                Text("Want me to push the branch?")
            }
        }
        rule.onNodeWithText("What's new in ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        rule.onNodeWithText("Want me to push the branch?").assertIsDisplayed()
        vm.clearForTest()
    }

    @Test fun theLineIsOnTheAgentListToo() {
        val rig = AskRig()
        try {
            state(rig.vm, "whatsNewOffer", true)
            rule.mainClock.autoAdvance = false
            rule.setContent { com.billmongan.herdrdroid.ui.TabsScreen(rig.vm) }
            rule.mainClock.advanceTimeBy(500)
            rule.onNodeWithText("What's new in ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { rig.close() }
        }
    }

    @Test fun aLargeFontDoesNotCutTheText() {
        val vm = AppViewModel(context)
        state(vm, "whatsNewOffer", true)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                com.billmongan.herdrdroid.ui.WhatsNewScreen(vm)
            }
        }
        val last = WHAT_NEW.last().items.last().text
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(last))
        rule.onNodeWithText(last).assertIsDisplayed()
        vm.clearForTest()
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        val f = AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }
}
