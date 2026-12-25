package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.3.5 (the tour, rows 47 to 50): the lone "More" lines on Notifications, Voice Control and Diagnostics became an
 * (i) at the end of the row's own text, no card title repeats its page or first row, one choice is no setting,
 * the bundle buttons are side by side and the rest opens under More tools. The (i) is 48 dp, named "About ...",
 * opens and closes its text, and nothing that was reachable before is lost.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h6000dp")
class Looks235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var rig: AskRig? = null

    private fun rig(test: AskRig.() -> Unit) {
        val r = AskRig().also { rig = it }
        try { r.test() } finally { rule.runOnUiThread { r.close() } }
    }

    private fun AskRig.screens(font: Float = 2f) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font),
                com.billmongan.herdrdroid.voice.LocalVoiceUi provides com.billmongan.herdrdroid.voice.VoiceUi(false, {}, {}, {}, {}, com.billmongan.herdrdroid.voice.VoiceRoute.PHONE, {})) {
                when (val s = vm.screen) {
                    is Screen.Settings -> SettingsScreen(vm, s.back)
                    is Screen.Part -> SettingsPartScreen(vm, s)
                    is Screen.Plugins -> PluginsScreen(vm, s.back)
                    Screen.Usage -> UsageScreen(vm)
                    Screen.Servers -> ServersScreen(vm)
                    Screen.Questions -> QuestionsScreen(vm)
                    else -> SessionDrawer(vm)
                }
            }
        }
    }

    private fun AskRig.show(screen: Screen) { rule.runOnUiThread { vm.screen = screen }; rule.waitForIdle() }

    private fun said(): List<String> {
        val all = mutableListOf<String>()
        fun walk(n: SemanticsNode) { n.config.getOrNull(SemanticsProperties.Text)?.forEach { all += it.text }; n.children.forEach(::walk) }
        walk(rule.onRoot().fetchSemanticsNode())
        return all
    }

    private val infos = mapOf(
        Screen.Part(SettingsPart.NOTIFICATIONS, Screen.Home) to listOf(
            "About Tell me when an agent needs me",
            "About Watch my other servers too",
            "About sounds",
            "About Morning summary",
        ),
        Screen.Part(SettingsPart.VOICE, Screen.Home) to listOf("About voice commands"),
        Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Home) to listOf("About agent debug tools"),
    )

    /** Every (i) is 48 dp and named "About ...", and opens and closes its text without moving a switch. */
    @Test fun everyInfoIs48DpNamedAndOpensAndCloses() = rig {
        screens()
        for ((page, names) in infos) {
            show(page)
            for (name in names) {
                val node = rule.onNodeWithContentDescription(name).performScrollTo()
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue("$name $bounds is not 48 dp", bounds.width >= 48.dp && bounds.height >= 48.dp)
            }
        }
        show(Screen.Part(SettingsPart.NOTIFICATIONS, Screen.Home))
        // The switch in the same row does not move, and the text opens and closes with the (i).
        val before = rule.runOnIdle { vm.watching }
        rule.onNodeWithContentDescription("About Tell me when an agent needs me").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue("the info text opened", said().any { "Agents are checked every 3 seconds." in it })
        assertEquals("the switch did not move", before, rule.runOnIdle { vm.watching })
        rule.onNodeWithContentDescription("About Tell me when an agent needs me").performClick()
        rule.waitForIdle()
        assertTrue("the info text closed", said().none { "Agents are checked every 3 seconds." in it })
    }

    /** Nothing that was reachable before is lost: every folded sentence still opens from its (i). */
    @Test fun everySentenceOfBeforeIsStillReachable() = rig {
        screens()
        val sentences = mapOf(
            Screen.Part(SettingsPart.NOTIFICATIONS, Screen.Home) to listOf(
                "Agents are checked every 3 seconds.",
                "checked every 5 seconds with alerts on",
                "The rest waits in one silent notification. Notification settings you changed in Android stay as they are.",
                "It says how many wait on you, are stuck and finished.",
            ),
            Screen.Part(SettingsPart.VOICE, Screen.Home) to listOf(
                "Give one command after each “Hey Herdr.”",
            ),
            Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Home) to listOf(
                "It goes only to this phone's clipboard or share sheet.",
            ),
        )
        for ((page, wanted) in sentences) {
            show(page)
            infos[page]?.forEach { rule.onNodeWithContentDescription(it).performScrollTo().performClick() }
            rule.waitForIdle()
            val texts = said()
            for (sentence in wanted) assertTrue("$sentence was not reachable on $page", texts.any { sentence in it })
        }
    }

    /** The two bundle buttons still do what they did, and More tools opens both tools. */
    @Test fun theBundleButtonsWorkAndMoreToolsOpensBoth() = rig {
        screens()
        show(Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Home))
        rule.onNodeWithTag("diag-agent").performScrollTo()
        rule.onNodeWithText("Copy bundle").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue("the copy note appeared", said().any { "Debug bundle copied (" in it })
        rule.onNodeWithText("Share bundle").performScrollTo().performClick()
        rule.waitForIdle()
        val started = rule.runOnIdle { shadowOf(app).nextStartedActivity }
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        rule.onNodeWithContentDescription("More tools").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Export pane screen…").performScrollTo().assertExists()
        rule.onNodeWithText("Pane reads…").performScrollTo().assertExists()
    }

    /** In the largest letters "Quote" was broken in two and "Read" was not on the screen at all. */
    @Test fun everyButtonUnderAReplyIsWholeInTheLargestLetters() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                TranscriptChat(listOf(OneRow(TextItem("r1", "The build is running."))), working = false, workingLabel = "", agentName = "Claude", pending = emptyList(),
                    more = false, size = 15f, family = FontFamily.Default, actions = ChatActions(onQuote = {}, onOpen = {}), state = androidx.compose.foundation.lazy.rememberLazyListState())
            }
        }
        for (label in listOf("Expand", "Copy", "Share", "Quote", "Read")) {
            val at = rule.onNodeWithText(label).getUnclippedBoundsInRoot()
            assertTrue("$label is not whole: $at", at.right <= 320.dp && at.width > 30.dp && at.height < 60.dp)
        }
    }
}
