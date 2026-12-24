package com.billmongan.herdrdroid.ui

import android.content.ClipboardManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.33: the approval code (under Plugins since 2.3.1) as it is drawn and tapped. The pictures land in build/reports/tests/queue-cards. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
// Robolectric never comes to rest with a text field in a wider dialog (robolectric#8460).
@Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApprovalCode2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var dark by mutableStateOf(false)
    private var scale by mutableStateOf(1f)
    private var opens = true
    private var asked = 0

    private fun settings(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try {
            rule.setContent {
                HerdrTheme(dark = dark) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                        Column(Modifier.fillMaxSize().background(Palette.Ground).verticalScroll(rememberScrollState())) {
                            ApprovalCodeSettings(rig.vm) { _, failed, done -> asked++; if (!opens) failed("No screen lock on this phone"); done(opens) }
                        }
                    }
                }
            }
            rule.waitForIdle()
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }
    /** On the first server's own row. */
    private fun own(tag: String) = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("approval-code-fixture-a")))
    private fun tapOwn(tag: String) { own(tag).performScrollTo().performClick(); rule.waitForIdle() }
    private fun tap(tag: String) { rule.onNodeWithTag(tag).performScrollTo().performClick(); rule.waitForIdle() }
    /** The buttons of a dialog are outside what scrolls. */
    private fun press(tag: String) { rule.onNodeWithTag(tag).performClick(); rule.waitForIdle() }
    private fun picture(name: String) {
        for ((d, s) in listOf(false to 1f, false to 1.6f, true to 1f)) {
            rule.runOnIdle { dark = d; scale = s }; rule.waitForIdle()
            captureScreenRoboImage("build/reports/tests/queue-cards/$name${if (d) "-dark" else ""}${if (s > 1f) "-large" else ""}.png", roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        }
        rule.runOnIdle { dark = false; scale = 1f }; rule.waitForIdle()
    }
    private fun secure() = rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test fun aCodeIsCreatedBehindThePhonesLockAndTurnedOnWithTheFirstCode() = settings {
        val tool = a.codeTool
        picture("approval-code")
        assertFalse(secure())
        rule.onNodeWithTag("approval-code-${a.server.id}").assertExists()
        tapOwn("code-create")
        assertTrue("no screenshot and no picture in the recents", secure())
        picture("approval-code-start")
        opens = false; press("code-make")
        rule.onNodeWithTag("code-problem").assertTextEquals("No screen lock on this phone")
        assertEquals("without the lock no key is made", 0, tool.made)
        opens = true; press("code-make")
        assertEquals(2, asked); assertEquals(1, tool.made)
        rule.onNodeWithTag("code-qr").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("code-key").assertTextEquals("ABCD EFGH 2345 67BA BCDE FGHJ KLMN PQRS")
        picture("approval-code-key")
        tap("code-copy")
        val clipboard = rule.activity.getSystemService(ClipboardManager::class.java)
        val clip = checkNotNull(clipboard.primaryClip)
        assertEquals(tool.keyOf("s1"), clip.getItemAt(0).text)
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        rule.runOnUiThread { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(KEY_COPY_MS + 1000)) }
        assertNotEquals(tool.keyOf("s1"), clipboard.primaryClip?.getItemAt(0)?.text)
        rule.onNodeWithTag("code-confirm").assertIsNotEnabled()
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput("000000"); press("code-confirm")
        rule.onNodeWithTag("code-problem").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(tool.codeOf("s1")); press("code-confirm")
        assertEquals("s1", tool.active)
        rule.onNodeWithTag("code-key").assertDoesNotExist()
        press("code-done")
        assertFalse(secure())
        rule.onNodeWithText("Set up").assertExists()
        own("code-create").assertDoesNotExist()
        own("code-replace").assertExists()
    }

    @Test fun theCodeOfAnotherServerIsAChoiceBesideANewOne() = settings {
        val from = b.codeTool; val to = a.codeTool
        from.active = "s3"
        tapOwn("code-create")
        rule.onNodeWithTag("code-make").assertTextEquals("Create a new code")
        rule.onNodeWithTag("code-from-${b.server.id}").assertTextEquals("Use the code from ${b.server.label} (recommended)")
        assertTrue("above a new code", rule.onNodeWithTag("code-from-${b.server.id}").getUnclippedBoundsInRoot().bottom <=
            rule.onNodeWithText("makes a new key", substring = true).getUnclippedBoundsInRoot().top)
        picture("approval-code-choice")
        tap("code-from-${b.server.id}")
        rule.onNodeWithText("If somebody steals the key", substring = true).assertExists()
        rule.onNodeWithTag("code-make").assertTextEquals("Copy").assertIsNotEnabled()
        picture("approval-code-copy")
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(from.codeOf("s3"))
        opens = false; press("code-make"); assertEquals("not without the phone's lock", null, to.copied)
        opens = true; press("code-make"); assertEquals(2, asked); assertEquals(vm.waiting.code.setup?.error, "s3", to.copied)
        rule.onNodeWithTag("code-key").assertDoesNotExist(); rule.onNodeWithTag("code-qr").assertDoesNotExist()
        picture("approval-code-copy-next")
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(from.nextCodeOf("s3")); press("code-confirm")
        assertEquals("c1", to.active)
        rule.onNodeWithText("They are the same as for ${b.server.label}.", substring = true).assertExists()
        press("code-done")
    }

    @Test fun aServerToConnectFirstIsNamedAndLookedAtAgain() = settings {
        b.codeTool.active = "s3"
        rule.runOnUiThread { vm.waiting.code.refresh(b.server.id) }; rule.waitForIdle()
        rule.runOnUiThread { seed(error = "Connection refused") }
        tapOwn("code-create")
        rule.onNodeWithTag("code-from-${b.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("code-away").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Connect ${b.server.label} first to use a code from there.", substring = true).assertExists()
        rule.runOnUiThread { seed(error = null) }
        tap("code-look-again")
        rule.onNodeWithTag("code-away").assertDoesNotExist()
        rule.onNodeWithTag("code-from-${b.server.id}").assertExists()
    }

    @Test fun replaceAsksForACurrentCodeFirst() {
        settings {
            a.codeTool.active = "s7"
            rule.runOnUiThread { vm.waiting.code.refresh(a.server.id) }; rule.waitForIdle()
            tapOwn("code-replace")
            rule.onNodeWithTag("code-make").assertIsNotEnabled()
            rule.onNodeWithTag("code-setup-field").performTextInput(a.codeTool.codeOf("s7"))
            press("code-make")
            rule.onNodeWithTag("code-qr").assertExists()
            press("code-stop")
            assertEquals("s7", a.codeTool.active)
            assertFalse(secure())
        }
    }

    @Test fun aMissingCodeToolNamesThePluginAndOnlyLetsRunAsMeBeTurnedOff() = settings {
        a.codeTool.there = false
        rule.runOnUiThread { vm.waiting.code.refresh(a.server.id) }; rule.waitForIdle()
        own("run-as-me-switch").performScrollTo().assertIsOff().assertIsNotEnabled()
        rule.onNode(hasText("A code here needs the Approval code plugin.") and hasAnyAncestor(hasTestTag("approval-code-fixture-a"))).assertExists()
        own("code-create").assertDoesNotExist()
        picture("approval-code-missing")
        rule.runOnUiThread { vm.changeRunAsMe(a.server.id, true) }; rule.waitForIdle()
        own("run-as-me-switch").performScrollTo().assertIsOn().assertIsEnabled().performClick()
        assertEquals(emptySet<String>(), vm.runAsMeServers)
    }

    @Test fun noToolIsNamedAndNothingIsTypedThere() = settings {
        for (word in listOf("Tool names", "Approval tool:", "Code tool:", "user-totp", "user-ask-queue", "/bin/"))
            rule.onNodeWithText(word, substring = true).assertDoesNotExist()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-xhdpi") fun largeTextKeepsTheButtonsOnScreen() = settings {
        rule.runOnIdle { scale = 2f }; rule.waitForIdle()
        tapOwn("code-create"); press("code-make")
        val b = rule.onNodeWithTag("code-confirm").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$b", b.right <= 320.dp && b.bottom <= 640.dp)
        rule.onNodeWithTag("code-qr").performScrollTo().assertIsDisplayed()
    }
}
