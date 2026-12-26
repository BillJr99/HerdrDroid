package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.SettingsPart
import com.billmongan.herdrdroid.ui.settingsSummary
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
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())

    @Test fun theChatsSummaryUsesCommasNotBullets() {
        // The list gives the note one line at 13 sp. At 320 dp " · " broke it
        // word by word ("checkpoints / on"); commas keep each part whole.
        val summary = vm.settingsSummary(SettingsPart.CHATS)
        assertEquals(
            "0 saved messages, proof on, checkpoints on",
            summary,
        )
    }
}
