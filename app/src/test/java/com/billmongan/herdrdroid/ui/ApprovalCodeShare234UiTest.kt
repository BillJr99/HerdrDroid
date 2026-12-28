package com.billmongan.herdrdroid.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.questions.codeAt
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.4: the choice beside Create, and the copy that starts at the server with the code, as they are drawn and tapped. */
@RunWith(AndroidJUnit4::class)
// Robolectric never comes to rest with a text field in a wider dialog (robolectric#8460).
@Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
class ApprovalCodeShare234UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun settings(setup: AskRig.() -> Unit, test: AskRig.() -> Unit) {
        // What the phone kept from an earlier look, read when the app starts.
        androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSharedPreferences("plugins", android.content.Context.MODE_PRIVATE).edit().putString("code_set", """{"third":true}""").commit()
        val rig = AskRig()
        rig.setup()
        try {
            rule.setContent { HerdrTheme(dark = false) { Column(Modifier.verticalScroll(rememberScrollState())) { ApprovalCodeSettings(rig.vm) { _, _, done -> done(true) } } } }
            rule.waitForIdle()
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }
    private fun own(tag: String, id: String = "fixture-a") = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("approval-code-$id")))
    private fun tap(tag: String) { rule.onNodeWithTag(tag).performScrollTo().performClick(); rule.waitForIdle() }
    private fun press(tag: String) { rule.onNodeWithTag(tag).performClick(); rule.waitForIdle() }

    @Test fun withoutAnotherCodeThereIsOnlyCreate() = settings({}) {
        own("code-create").performScrollTo().assertTextEquals("Create")
        own("code-use").assertDoesNotExist(); own("code-share").assertDoesNotExist()
    }

    @Test fun oneServerWithACodeIsNamedFirstAndCreateStays() = settings({ b.codeTool.active = "s3"; a.codeTool.alsoTakes = b.codeTool.codeOf("s3") }) {
        own("code-use").performScrollTo().assertTextEquals("Use the code from ${b.server.label} (recommended)")
        assertTrue(own("code-use").getUnclippedBoundsInRoot().bottom <= own("code-create").getUnclippedBoundsInRoot().top)
        own("code-create").assertIsEnabled()
        own("code-use").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Use the code from ${b.server.label}").assertExists()
        rule.onNodeWithText("If somebody steals the key", substring = true).assertExists()
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(b.codeTool.codeOf("s3")); press("code-make")
        assertEquals("one code", "c1", a.codeTool.active)
        press("code-done")
    }

    @Test fun thereIsNoCancelWhileTheNewServerChecksTheCode() = settings({
        b.codeTool.active = "s3"; a.codeTool.alsoTakes = b.codeTool.codeOf("s3"); a.codeTool.gateAt = "confirm"; a.codeTool.gate = kotlinx.coroutines.CompletableDeferred()
    }) {
        own("code-use").performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("code-stop").assertExists()
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(b.codeTool.codeOf("s3")); press("code-make")
        rule.onNodeWithText("Copying the code to ${a.server.label}…").assertExists()
        rule.onNodeWithTag("code-stop").assertIsNotEnabled()
        rule.runOnUiThread { a.codeTool.gate!!.complete(Unit) }; rule.waitForIdle()
        assertEquals("c1", a.codeTool.active); press("code-done")
    }

    /** 2.3.5 (the user: "Two dialog boxes ... appeared and flickered rapidly over each other"): one wait, then the result in the same place. */
    @Test fun aCopyIsOneWaitAndThenItsResultInPlace() = settings({
        b.codeTool.active = "s3"; a.codeTool.alsoTakes = b.codeTool.codeOf("s3"); a.codeTool.gateAt = "confirm"; a.codeTool.gate = kotlinx.coroutines.CompletableDeferred()
    }) {
        val steps = mutableListOf<com.billmongan.herdrdroid.questions.CodeStep?>()
        val seen = rule.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.registerApplyObserver { _, _ -> steps += vm.waiting.code.setup?.step } }
        own("code-use").performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(b.codeTool.codeOf("s3")); press("code-make")
        rule.onNodeWithTag("code-setup-field").assertDoesNotExist()
        fun dialog() = rule.onNode(androidx.compose.ui.test.hasContentDescription("Approval code")).fetchSemanticsNode().size
        val waiting = dialog()
        rule.runOnUiThread { a.codeTool.gate!!.complete(Unit) }; rule.waitForIdle()
        rule.onNodeWithTag("code-done").assertExists()
        assertEquals("the same size", waiting, dialog())
        seen.dispose()
        assertEquals("$steps", listOf("START", "WORKING", "DONE"), steps.mapNotNull { it?.name }.fold(emptyList<String>()) { all, s -> if (all.lastOrNull() == s) all else all + s })
    }

    @Test fun severalServersAreAListInTheDialog() = settings({
        b.codeTool.active = "s3"
        // A third server that had a code at the last look, and is away now.
        state("servers", listOf(a.server, b.server, Server(id = "third", name = "third", host = "127.0.0.1", port = 1, user = "third", herdrPath = "/fixture/herdr")))
    }) {
        own("code-use").performScrollTo().assertTextEquals("Use the code from another server (recommended)").assertIsEnabled()
        own("code-connect").assertTextEquals("Connect third first to use the code from there.")
        own("code-use").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("code-from-${b.server.id}").assertTextEquals("Use the code from ${b.server.label} (recommended)")
        rule.onNodeWithTag("code-away").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("code-make").assertTextEquals("Create a new code")
    }

    @Test fun aServerThatIsAwayIsNamedAndCantBeTappedYet() = settings({ b.codeTool.active = "s3" }) {
        rule.runOnUiThread { seed(error = "Connection refused") }; rule.waitForIdle()
        own("code-use").performScrollTo().assertTextEquals("Use the code from ${b.server.label} (recommended)").assertIsNotEnabled()
        own("code-connect").assertTextEquals("Connect ${b.server.label} first to use the code from there.")
        own("code-create").assertIsEnabled()
    }

    @Test fun aServersOwnToolAsksForItsKeyFile() = settings({ b.codeTool.active = "s3"; b.codeTool.ours = false }) {
        val key = b.codeTool.keyOf("s3"); val now = 1_800_000_015_000L
        vm.waiting.code.clock = { now }; b.codeTool.file = ExecResult(0, key, ""); a.codeTool.alsoTakes = codeAt(key, now / 30_000)
        own("code-use").performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("code-key-file").performScrollTo().performTextInput("~/keys/code")
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(codeAt(key, now / 30_000)); press("code-make")
        assertEquals("c1", a.codeTool.active); assertEquals(1, b.codeTool.fileReads.size)
    }

    @Test fun aServerWithACodeCopiesItToAnother() = settings({ b.codeTool.active = "s3"; a.codeTool.alsoTakes = b.codeTool.codeOf("s3") }) {
        own("code-share", b.server.id).performScrollTo().performClick(); rule.waitForIdle()
        tap("code-to-${a.server.id}")
        rule.onNodeWithText("${a.server.label} gets the key of ${b.server.label}", substring = true).assertExists()
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(b.codeTool.codeOf("s3")); press("code-make")
        assertEquals("c1", a.codeTool.active)
    }

    @Test fun aServerWithoutThePluginGetsAnInstallOffer() = settings({ b.codeTool.active = "s3"; a.codeTool.there = false }) {
        own("code-share", b.server.id).performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("code-not-to-${a.server.id}").assertExists()
        rule.onNodeWithTag("code-install-${a.server.id}").performScrollTo().assertIsEnabled()
        rule.onNodeWithTag("code-to-${a.server.id}").assertDoesNotExist()
    }
}
