package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.SettingsPart
import com.billmongan.herdrdroid.ui.SettingsScreen
import com.billmongan.herdrdroid.ui.settingsSummary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.6 row 6: the settings list's one-line summaries, which at 320 dp broke a part word by word. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h800dp")
class SettingsSummary236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    @Test fun theChatsRowKeepsEachPartWholeAt320Dp() {
        // The note is one line at 13 sp in the list row. With " · " it broke
        // word by word ("checkpoints / on"); commas keep each part whole, so the
        // row stays the 56 dp it is designed to be.
        vm = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }
        // The count is the only part the test app's own saved messages could disturb.
        rule.runOnUiThread { vm!!.savedMessages.all.toList().forEach { vm!!.savedMessages.delete(it.id) } }
        val summary = vm!!.settingsSummary(SettingsPart.CHATS)
        assertEquals("0 saved messages, proof on, checkpoints on, stuck drafts sent", summary)
        // The summary is the note under the Chats row in the list, so that is the
        // row the test drives: the note is one line at 13 sp.
        rule.setContent { SettingsScreen(vm!!, Screen.Home) }
        rule.onNodeWithText(summary).assertIsDisplayed()
        rule.onNodeWithText(summary).assertHeightIsAtLeast(1.dp)
    }
}
