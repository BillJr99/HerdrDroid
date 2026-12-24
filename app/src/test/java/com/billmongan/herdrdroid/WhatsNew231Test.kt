package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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

    @Test fun theRunningVersionHasAnEntry() {
        assertNotNull("versionName ${BuildConfig.VERSION_NAME} has no What's new entry", whatsNewEntry(BuildConfig.VERSION_NAME))
    }

    @Test fun theListIsNewestFirstWithAtMostThreeVersionsAndSixItems() {
        assertTrue(WHAT_NEW.size <= 3)
        val versions = WHAT_NEW.map { it.version }
        assertEquals(versions.sortedDescending(), versions)
        for (v in WHAT_NEW) {
            assertTrue("${v.version} has more than 6 items", v.items.size <= 6)
            for (item in v.items) assertTrue("${v.version}: not one sentence: ${item.text}", item.text.endsWith("."))
        }
    }

    @Test fun firstInstallShowsNothing() {
        clearStore()
        val store = WhatsNewStore(prefs)
        assertFalse("a first install offers nothing", store.start(BuildConfig.VERSION_NAME))
        assertEquals(BuildConfig.VERSION_NAME, store.firstVersion())
        assertFalse(store.shouldOffer(BuildConfig.VERSION_NAME))
    }

    @Test fun anUpdateShowsOnceAndClosingSticks() {
        clearStore()
        prefs.whatsNewFirstVersion = "2.2.33"
        val store = WhatsNewStore(prefs)
        assertTrue("an update offers the new version", store.start(BuildConfig.VERSION_NAME))
        store.markSeen(BuildConfig.VERSION_NAME)
        assertFalse("closing sticks", store.shouldOffer(BuildConfig.VERSION_NAME))
        assertTrue(store.seen().contains(BuildConfig.VERSION_NAME))
    }

    @Test fun aVersionIsOfferedAgainOnlyWhenItChanges() {
        clearStore()
        prefs.whatsNewFirstVersion = "2.3.0"
        val store = WhatsNewStore(prefs)
        assertFalse("the installed version is not offered", store.shouldOffer("2.3.0"))
        assertTrue("a newer version is offered", store.shouldOffer("2.3.1"))
    }

    @Test fun everyButtonTargetOpensAKnownScreen() {
        val vm = AppViewModel(context)
        val back = Screen.Tabs
        vm.screen = back
        for (target in whatsNewTargets()) {
            vm.screen = back
            vm.openWhatsNewTarget(target)
            val screen = vm.screen
            when (target) {
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.QUESTIONS -> assertEquals(Screen.Questions, screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.USAGE -> assertEquals(Screen.Usage, screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.PLUGINS -> assertEquals(Screen.Plugins(back), screen)
                com.billmongan.herdrdroid.herdr.WhatsNewTarget.SETTINGS -> assertEquals(Screen.Settings(back), screen)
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

    @Test fun aLargeFontDoesNotCutTheText() {
        val vm = AppViewModel(context)
        state(vm, "whatsNewOffer", true)
        val big = Configuration().apply { fontScale = 2.0f }
        rule.setContent {
            CompositionLocalProvider(LocalConfiguration provides big) {
                com.billmongan.herdrdroid.ui.WhatsNewScreen(vm)
            }
        }
        val first = WHAT_NEW.first().items.first().text
        rule.onNodeWithText(first).assertIsDisplayed()
        rule.onAllNodesWithText(first).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        vm.clearForTest()
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        val f = AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }
}
