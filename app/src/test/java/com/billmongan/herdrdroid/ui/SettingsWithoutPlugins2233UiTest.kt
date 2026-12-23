package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: the plugins and their settings left Settings, which keeps one line that leads there. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1600dp")
class SettingsWithoutPlugins2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun settingsHasOneLineThatLeadsToPluginsAndNothingOfWhatMoved() {
        val rig = AskRig()
        rule.setContent { SettingsScreen(rig.vm, Screen.Home) }
        try {
            for (moved in listOf("Agent cross-server messaging", "Tell agents about cross-server messaging", "Tell agents how you answer", "Pause messages for 15 minutes"))
                rule.onNodeWithText(moved).assertDoesNotExist()
            rule.onNodeWithTag("plugins-server").assertDoesNotExist()
            rule.onNodeWithText("Approval code").performScrollTo().assertExists()
            rule.onNodeWithTag("settings-plugins").performScrollTo().performClick()
            rule.runOnIdle { assertTrue(rig.vm.screen.toString(), rig.vm.screen.toString().startsWith("Plugins(back=Settings(back=Home")) }
        } finally { rule.runOnUiThread { rig.close() } }
    }
}
