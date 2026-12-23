package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.SavedMessage
import com.billmongan.herdrdroid.SavedMessages
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 2.2.33: the Saved messages list, its editor, and what a tap and a long press do.
 * Runs at 320 dp wide: under Robolectric a dialog with a wider text field never goes idle.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h760dp")
class SavedMessages2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val store = SavedMessages({ "[]" }) {}
    private val used = mutableListOf<Pair<String, Boolean>>()
    private var vm: AppViewModel? = null

    @After fun close() { rule.runOnUiThread { vm?.clearForTest() } }

    private fun add(text: String, agent: String? = null) = SavedMessage(text, id = text, agent = agent).also { assertEquals(null, store.save(it)) }
    private fun list(box: String = "") = rule.setContent {
        SavedMessagesList(store, listOf("srv" to "Desk"), "claude", "srv", box, {}, fill = { m, v -> m.fill("Claude", "/srv", 0, v) }) { t, send -> used += t to send }
    }

    @Test fun aTapPutsItInTheBoxAndALongPressSends() {
        add("Go on, {agent}"); add("Only codex", agent = "codex")
        list()
        rule.onNodeWithText("Only codex").assertDoesNotExist()
        rule.onNodeWithTag("saved-Go on, {agent}").performClick()
        rule.onNodeWithTag("saved-Go on, {agent}").performTouchInput { longClick() }
        rule.runOnIdle { assertEquals(listOf("Go on, Claude" to false, "Go on, Claude" to true), used) }
        val actions = rule.onNodeWithTag("saved-Go on, {agent}").fetchSemanticsNode().config
        assertEquals("Put in the message box", actions[SemanticsActions.OnClick].label)
        assertEquals("Send now", actions[SemanticsActions.OnLongClick].label)
    }

    @Test fun aBlankIsAskedForFirst() {
        add("Read {{file}}")
        list()
        rule.onNodeWithTag("saved-Read {{file}}").performTouchInput { longClick() }
        rule.runOnIdle { assertTrue(used.isEmpty()) }
        rule.onNodeWithText("file").performTextInput("a.kt")
        rule.onNodeWithText("Send").performClick()
        rule.runOnIdle { assertEquals(listOf("Read a.kt" to true), used) }
    }

    @Test fun theExampleIsOnlyAHint() {
        list()
        rule.onNodeWithTag("saved-hint").assertIsDisplayed()
        assertTrue(store.all.isEmpty())
    }

    @Test fun moveDeleteAndUndoAreInANamedMenu() {
        add("first"); add("second")
        list()
        rule.onNodeWithContentDescription("Options for second").performClick()
        rule.onNodeWithText("Move down").assertDoesNotExist()
        rule.onNodeWithText("Move up").performClick()
        rule.runOnIdle { assertEquals(listOf("second", "first"), store.all.map { it.text }) }
        rule.onNodeWithContentDescription("Options for second").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.runOnIdle { assertEquals(listOf("first"), store.all.map { it.text }) }
        rule.onNodeWithText("Undo").performClick()
        rule.runOnIdle { assertEquals(listOf("second", "first"), store.all.map { it.text }) }
    }

    @Test fun theBoxCanBeSavedAndASecretIsRefused() {
        list(box = "password=Tr0ub4dor-and-3-horses")
        rule.onNodeWithText("Save box text").performClick()
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithTag("saved-problem").assertExists()
        rule.onNodeWithText(SavedMessages.SECRET).assertExists()
        assertTrue(store.all.isEmpty())
    }

    @Test fun theEditorSurvivesARestart() {
        var done = false
        val restoration = StateRestorationTester(rule)
        restoration.setContent { SavedMessageEditor(store, SavedMessage("Run the tests", id = "new"), emptyList()) { done = true } }
        rule.onNodeWithTag("saved-name").performScrollTo().performTextInput("Tests")
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle {
            assertTrue(done)
            assertEquals("Tests" to "Run the tests", store.all.single().let { it.name to it.text })
            assertTrue(store.all.single().id != "new")
        }
    }

    @Test fun longTextInLargeLettersKeepsTheButtons() {
        RuntimeEnvironment.setFontScale(2f)
        repeat(12) { add("message $it " + "word ".repeat(600)) }
        list()
        rule.onNodeWithText("New message").assertIsDisplayed()
        rule.onNodeWithText("Close").assertIsDisplayed()
        rule.onNodeWithContentDescription("Options for " + store.all.last().name).performScrollTo().assertIsDisplayed()
    }

    @Test fun aMessagesMenuOffersToSaveIt() {
        val saved = mutableListOf<String>()
        rule.setContent { CompositionLocalProvider(LocalSaveMessage provides { saved += it }) {
            Box { DropdownMenu(expanded = true, onDismissRequest = {}) { SaveMessageItem("Bubble text") {} } }
        } }
        rule.onNodeWithText("Save message").performClick()
        rule.runOnIdle { assertEquals(listOf("Bubble text"), saved) }
    }

    /** What the composer does with a long press: [box] is what was typed, [answering] that it holds an answer. */
    private fun composer(text: String, box: String = "", answering: Boolean = false, folder: String = "/srv"): Pair<List<String>, Int> {
        val v = rule.runOnUiThread { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }.also { vm = it }
        rule.runOnUiThread { v.savedMessages.all.forEach { v.savedMessages.delete(it.id) }; v.savedMessages.save(SavedMessage(text, id = "m")) }
        val pane = Pane("p1", "t", "w", "claude", Status.IDLE, "", folder)
        rule.runOnUiThread { v.panes = listOf(pane) }
        val inserted = mutableListOf<String>()
        var sends = 0
        rule.setContent {
            SavedMessagesDialog(v, pane, box, { inserted += it },
                if (answering) null else ({ sends++ }), {})
        }
        rule.onNodeWithTag("saved-m").performTouchInput { longClick() }
        rule.waitForIdle()
        return inserted to sends
    }

    /** Fills in a held message's blank after [change] to the pane it was picked for. */
    private fun fillInAfter(change: (Pane) -> Pane): List<String> {
        val v = rule.runOnUiThread { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }.also { vm = it }
        val pane = Pane("p1", "t", "w", "claude", Status.IDLE, "", "/srv", terminalId = "one")
        fun panes(p: Pane) = rule.runOnUiThread { v.panes = listOf(p) }
        panes(pane)
        rule.runOnUiThread { v.savedMessages.all.forEach { v.savedMessages.delete(it.id) }; v.savedMessages.save(SavedMessage("Read {{file}}", id = "m", agent = "claude")) }
        val did = mutableListOf<String>()
        rule.setContent { SavedMessagesDialog(v, v.pane("p1"), "", { did += it }, { did += "sent" }, { did += "closed" }) }
        rule.onNodeWithTag("saved-m").performTouchInput { longClick() }
        rule.onNodeWithText("file").performTextInput("a.kt")
        panes(change(pane))
        rule.onNodeWithText("Send").performClick()
        rule.waitForIdle()
        return did
    }

    @Test fun aFillInIsNotUsedForTheAgentThatCameAfter() = assertEquals(listOf("closed"), fillInAfter { it.copy(agent = "codex") })
    @Test fun norForANewOneOfTheSameKind() = assertEquals(listOf("closed"), fillInAfter { it.copy(terminalId = "two") })
    @Test fun theSameAgentStillGetsItWhenItsStatusChanges() =
        assertEquals(listOf("Read a.kt", "closed", "sent"), fillInAfter { it.copy(status = Status.WORKING) })

    @Test fun aListDrawnForAnotherAgentIsNotUsed() {
        add("Go on"); add("Read {{file}}")
        var now = "A"
        var replaced = 0
        // The screen was not drawn again after the change, so the list is still A's.
        rule.setContent {
            SavedMessagesList(store, emptyList(), "claude", "srv", "", {}, drawnFor = "A", target = { now }, onReplaced = { replaced++ }) { t, send -> used += t to send }
        }
        now = "B"
        rule.onNodeWithTag("saved-Go on").performClick()
        rule.onNodeWithTag("saved-Go on").performTouchInput { longClick() }
        rule.onNodeWithTag("saved-Read {{file}}").performClick()
        rule.runOnIdle { assertEquals(3, replaced); assertTrue(used.isEmpty()) }
        rule.onNodeWithText("Insert").assertDoesNotExist()
    }

    @Test fun aPressThatBeganForAnotherAgentIsDropped() {
        add("Go on")
        var now by mutableStateOf("A")
        rule.setContent {
            SavedMessagesList(store, emptyList(), "claude", "srv", "", {}, drawnFor = now, target = { now }) { t, send -> used += t to send }
        }
        rule.onNodeWithTag("saved-Go on").performTouchInput { down(center) }
        rule.runOnIdle { now = "B" }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(2_000)
        rule.runOnIdle { assertTrue("$used", used.isEmpty()) }
        rule.onNodeWithTag("saved-Go on").performTouchInput { up() }
        rule.runOnIdle { assertTrue("$used", used.isEmpty()) }
        rule.onNodeWithTag("saved-Go on").performClick()
        rule.runOnIdle { assertEquals(listOf("Go on" to false), used) }
    }

    @Test fun anOldLongNameStaysUnlessItIsChanged() {
        val long = "n".repeat(SavedMessages.MAX_NAME + 50)
        store.save(SavedMessage("Go on", long, id = "m"))
        var open by mutableStateOf(true)
        rule.setContent { if (open) SavedMessageEditor(store, store.all.single(), emptyList()) { open = false } }
        rule.onNodeWithTag("saved-name-kept").assertExists()
        rule.onNodeWithTag("saved-text").performTextReplacement("Go on now")
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals("Go on now" to long, store.all.single().let { it.text to it.name }); open = true }
        rule.onNodeWithTag("saved-name").performScrollTo().performTextReplacement("Short")
        rule.onNodeWithTag("saved-name-kept").assertDoesNotExist()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals("Short", store.all.single().name) }
    }

    @Test fun theEditorTakesNoMoreThanItsLimits() {
        rule.setContent { SavedMessageEditor(store, SavedMessage("Go on", id = "new"), emptyList()) {} }
        rule.onNodeWithTag("saved-text").performTextReplacement("x".repeat(SavedMessages.MAX + 1))
        rule.onNodeWithText(SavedMessages.TOO_LONG).assertExists()
        rule.onNodeWithTag("saved-name").performScrollTo().performTextReplacement("x".repeat(SavedMessages.MAX_NAME + 1))
        rule.onNodeWithText(SavedMessages.NAME_TOO_LONG).assertExists()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals("Go on" to "Go on", store.all.single().let { it.name to it.text }) }
    }

    @Test fun aLongerBoxIsCutAndTheEditorSaysSo() {
        rule.setContent { SavedMessageEditor(store, SavedMessage("word ".repeat(5_000), id = "new"), emptyList()) {} }
        rule.onNodeWithText(SavedMessages.CUT).assertExists()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertTrue(store.all.single().text.length in 19_990..SavedMessages.MAX) }
    }

    @Test fun aHeldMessageGoesThroughTheBoxsOwnSend() = assertEquals(listOf("Look in /srv") to 1, composer("Look in {folder}"))
    @Test fun aDraftIsNeverSentWithIt() = assertEquals(listOf("My draft\nGo on") to 0, composer("Go on", box = "My draft"))
    @Test fun aCommandIsNotRunByAHold() = assertEquals(listOf("! ls") to 0, composer("! ls"))
    @Test fun anAnswerIsNotSentByAHold() = assertEquals(listOf("Go on") to 0, composer("Go on", answering = true))
    @Test fun aFillInWithNoValueIsNotSent() = assertEquals(listOf("Look in {folder}") to 0, composer("Look in {folder}", folder = ""))
}
