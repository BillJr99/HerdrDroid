package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.0: nothing of the plugins is left in Settings; the menus lead to them. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1600dp")
class SettingsWithoutPlugins2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun settingsHasNoPluginsSectionAndNothingOfWhatMoved() {
        val rig = AskRig()
        rule.setContent { SettingsScreen(rig.vm, Screen.Home) }
        try {
            for (moved in listOf("Agent cross-server messaging", "Tell agents about cross-server messaging", "Tell agents how you answer", "Pause messages for 15 minutes"))
                rule.onNodeWithText(moved).assertDoesNotExist()
            rule.onNodeWithTag("plugins-server").assertDoesNotExist()
            for (gone in listOf("Approval code", "Questions and approvals", "Run as me")) rule.onNodeWithText(gone).assertDoesNotExist()
            rule.onAllNodesWithText("Plugins", substring = true).assertCountEquals(0)
        } finally { rule.runOnUiThread { rig.close() } }
    }
}
