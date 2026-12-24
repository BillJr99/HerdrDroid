package com.billmongan.herdrdroid.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.UndoSheet
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UndoFiles
import com.billmongan.herdrdroid.herdr.UndoLook
import com.billmongan.herdrdroid.herdr.UndoMark
import com.billmongan.herdrdroid.herdr.UndoResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1, Undo to here: the menu on a message, and the sheet before and after the undo. */
@RunWith(AndroidJUnit4::class)
class UndoSheet231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val taps = mutableListOf<String>()
    private val pane = Pane("p1", "t", "w", "claude", Status.IDLE, "", "/work/repo")
    private val mark = UndoMark("s", "p1", "0", 1_000, "c1", "/work/repo")
    private val none = UndoFiles(0, emptyList())
    private val look = UndoLook("plan", UndoFiles(1, listOf("a.txt")), UndoFiles(2, listOf("b.txt", "c.txt")), UndoFiles(1, listOf("new.txt")),
        listOf("big.bin" to "larger than 20 MB"), 1, 2, moved = false)

    private fun show(s: UndoSheet, working: List<Pane> = emptyList(), shared: Boolean = false) = rule.setContent {
        UndoSheetView(s, "10:30", working, shared, background = false, onStop = { taps += "stop ${it.id}" }, onUndo = { taps += "undo" }, onLook = { taps += "look" },
            onAgain = { taps += "again" }, onClose = { taps += "close" })
    }

    private fun seen(text: String) = rule.onNodeWithText(text, substring = true).assertExists()
    private fun button(text: String) = rule.onNode(hasText(text) and hasClickAction())

    @Test fun theSheetSaysWhatChangesAndWaitsForTheTap() {
        show(UndoSheet(pane, mark, again = false, look = look))
        listOf("sent this message (10:30)", "1 changed file goes back", "a.txt", "2 deleted files come back", "c.txt", "1 new file is removed", "new.txt", "2 commits made since then stay in git",
            "big.bin: larger than 20 MB", "in databases", "you can undo this too").forEach(::seen)
        assertEquals(emptyList<String>(), taps)
        button("Undo").performClick()
        assertEquals(listOf("undo"), taps)
    }

    private val others = "Other agents work in this repository. Their changes since then go back too."

    @Test fun otherAgentsInTheRepositoryAreNamed() {
        show(UndoSheet(pane, mark, again = false, look = look), shared = true)
        seen(others)
    }

    @Test fun anAgentAloneInTheRepositoryIsToldNothingOfOthers() {
        show(UndoSheet(pane, mark, again = false, look = look))
        rule.onNodeWithText(others).assertDoesNotExist()
    }

    @Test fun aWorkingAgentIsStoppedFirst() {
        val busy = pane.copy(status = Status.WORKING)
        show(UndoSheet(pane, mark, again = false, look = look), listOf(busy))
        button("Undo").assertDoesNotExist()
        button("Stop ${busy.agentName}").performScrollTo().performClick()
        assertEquals(listOf("stop p1"), taps)
    }

    @Test fun nothingToUndoOffersNothing() {
        show(UndoSheet(pane, mark, again = false, look = look.copy(changed = none, deleted = none, new = none)))
        seen("nothing to undo")
        button("Undo").assertDoesNotExist()
        button("Close").assertExists()
    }

    @Test fun afterwardsTheUndoCanBeUndone() {
        show(UndoSheet(pane, mark.copy(undone = "u"), again = false, done = UndoResult("u", 3, 1, listOf("x.txt" to "was changing"), 1)))
        seen("3 files restored, 1 removed.")
        seen("x.txt: was changing")
        button("Undo the undo").performClick()
        assertEquals(listOf("again"), taps)
    }

    @Test fun aProblemIsSaidAndCanBeTriedAgain() {
        show(UndoSheet(pane, mark, again = false, problem = "The folder changed since you looked, so nothing was undone."))
        seen("so nothing was undone")
        button("Look again").performClick()
        assertEquals(listOf("look"), taps)
    }

    @Test fun theMenuOffersItOrSaysWhyNot() {
        rule.setContent {
            Column {
                UndoItems(UndoOffer({ taps += "open" }, again = { taps += "again" })) {}
                UndoItems(UndoOffer(null, "This folder is not in a git repository.")) {}
            }
        }
        rule.onNode(hasText("Shows first what would change", substring = true) and hasClickAction()).performClick()
        rule.onNodeWithText("Undo the undo").performClick()
        rule.onNode(hasText("Not possible. This folder is not in a git repository.") and hasClickAction()).assertIsNotEnabled()
        assertEquals(listOf("open", "again"), taps)
    }

    @Test fun theSettingSwitches() {
        rule.setContent { Column { UndoSetting(true) { taps += "$it" } } }
        rule.onNodeWithText("Make a checkpoint before each message").performClick()
        assertEquals(listOf("false"), taps)
    }
}
