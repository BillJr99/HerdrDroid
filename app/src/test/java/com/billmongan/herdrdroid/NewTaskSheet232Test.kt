package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.billmongan.herdrdroid.ui.SessionDrawer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.2 New task through the drawer and the sheet. */
@RunWith(AndroidJUnit4::class)
class NewTaskSheet232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val rig = NewTaskRig()
    private var shown by mutableStateOf(true)

    @After fun clean() = rig.vm.clearForTest()

    private fun settle() {
        repeat(5) {
            rule.mainClock.advanceTimeBy(500)
            rig.idle()
            rule.waitForIdle()
        }
    }

    private fun tap(text: String) {
        rule.onNodeWithText(text).performClick()
        settle()
    }

    @Test fun openingAndDecliningASplitCreatesNothingAndKeepsTheOriginalJob() {
        rule.setContent { if (shown) SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rule.onNodeWithText("Goal").performScrollTo().performTextInput("Add a search filter")
        rig.vm.newTaskFolder("/home/demo/repo")
        settle()
        rule.onNodeWithText("Split into three parts").performScrollTo().performClick()
        settle()
        rule.onNodeWithText("Part 1").assertExists()
        rule.onNodeWithText("Part 2").assertExists()
        rule.onNodeWithText("Part 3").assertExists()
        rule.onNodeWithText("Start task").assertDoesNotExist()
        assertEquals(emptyList<String>(), rig.writes)
        tap("Keep as one job")
        rule.onNodeWithText("Add a search filter").assertExists()
        rule.onNodeWithText("Review").assertExists()
        assertEquals(emptyList<String>(), rig.writes)
    }

    @Test fun splitReviewRejectsDependenciesMissingAgentsAndOverlappingPathsWithoutWrites() {
        rule.setContent { if (shown) SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rule.onNodeWithText("Goal").performScrollTo().performTextInput("Add a search filter")
        settle()
        rule.onNodeWithText("Split into three parts").performScrollTo().performClick()
        settle()
        val form = rig.vm.newTask
        val draft = requireNotNull(form.split)
        val names = listOf("one", "two", "three")
        rule.runOnIdle {
            draft.parts.forEachIndexed { i, row ->
                row.title = "Part ${i + 1}"
                row.agent = names[i]
                row.paths = "src/$i"
                row.deliverable = "Example $i"
                row.acceptance = "Check $i"
            }
            form.agents = names.take(2)
        }
        fun refused(reason: String) {
            tap("Review split")
            rule.onNodeWithText(reason).assertExists()
            rule.onNodeWithText("Start task").assertDoesNotExist()
            assertEquals(emptyList<String>(), rig.writes)
        }
        refused("Confirm that the parts can start independently.")
        rule.runOnIdle { draft.independent = true }
        refused("Choose three different installed agents.")
        rule.runOnIdle {
            form.agents = names
            draft.parts[2].agent = names[0]
        }
        refused("Choose three different installed agents.")
        rule.runOnIdle {
            draft.parts[2].agent = names[2]
            draft.parts[2].paths = "docs\nsrc/0/file.kt"
        }
        refused("Choose separate files and folders for each part.")
        rule.runOnIdle { draft.parts[2].paths = "../src" }
        refused("Give paths relative to the repository without wildcards or parent folders.")
    }

    @Test fun aReviewedSplitCannotStartAfterReconnectOrAnAssignmentChange() {
        rule.setContent { if (shown) SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rule.onNodeWithText("Goal").performScrollTo().performTextInput("Add a search filter")
        rig.vm.newTaskFolder("/home/demo/repo")
        settle()
        rule.onNodeWithText("Split into three parts").performScrollTo().performClick()
        settle()
        val form = rig.vm.newTask
        val draft = requireNotNull(form.split)
        rule.runOnIdle {
            val names = listOf("one", "two", "three")
            form.agents = names
            draft.independent = true
            draft.parts.forEachIndexed { i, row ->
                row.title = "Task $i"
                row.agent = names[i]
                row.paths = "src/$i"
                row.deliverable = "Example $i"
                row.acceptance = "Check $i"
            }
        }
        tap("Review split")
        val labels = (1..3).map { "${draft.token}-$it" }
        assertEquals(labels, draft.review?.map { it.label })
        assertEquals(emptyList<String>(), rig.writes)
        rule.runOnIdle { draft.parts[2].deliverable = "Updated example" }
        tap("Start three parts")
        assertEquals(null, draft.review)
        assertEquals(emptyList<String>(), rig.writes)
        tap("Review split")
        assertEquals(labels, draft.review?.map { it.label })
        rule.runOnIdle { rig.connection = Any() }
        tap("Start three parts")
        assertEquals(null, draft.review)
        assertEquals(emptyList<String>(), rig.writes)
    }

    @Test fun interruptedSplitShowsUncertainWorkAfterRestartWithoutReplayingIt() {
        val app = rig.vm.getApplication<android.app.Application>()
        val journal = app.getSharedPreferences("split-progress", android.content.Context.MODE_PRIVATE)
        val token = "job-12345678-123"
        val record = org.json.JSONObject().put("server", "fixture")
            .put("states", org.json.JSONArray(listOf("DONE", "DONE", "DONE", "RUNNING") + List(8) { "WAITING" }))
            .put("cards", org.json.JSONObject().put("$token-1", "c1"))
        journal.edit().putString(token, record.toString())
            .putString("job-99999999-999", record.put("server", "other").toString()).commit()
        rig.splitServer = true
        rig.boardRows = """[{"id":"c1","title":"Filter","owner":"$token-1","status":"review","notes":[{"text":"Old"},{"text":"Ready for review"}],"extra":{"job":"$token"}},
            {"id":"c2","title":"Unrelated","owner":"other","status":"done","extra":{"job":"other"}}]"""
        rule.setContent { if (shown) SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rule.onNodeWithText("Check $token").performScrollTo().performClick()
        settle()
        rule.onNodeWithText("Filter · review\nReady for review").assertExists()
        rule.onNodeWithText("$token-1 · Message: May have happened").assertExists()
        rule.onNodeWithText("Unrelated", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Start three parts").assertDoesNotExist()
        assertEquals(emptyList<String>(), rig.writes)
        assertEquals(0, rig.vm.queued.size)
        tap("Close")
        tap("＋ New task")
        rule.onNodeWithText("Check job-99999999-999").assertDoesNotExist()
    }

    @Test fun anAgentProposalOnlyFillsEditableRowsAndCannotConfirmIndependence() {
        rule.setContent { if (shown) SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rule.onNodeWithText("Goal").performScrollTo().performTextInput("Original goal")
        settle()
        val proposal = listOf("one", "two", "three").mapIndexed { i, agent ->
            "Task $i | $agent | src/$i | Deliverable $i | Check $i"
        }.joinToString("\n")
        rule.onNodeWithText("Agent proposal").performScrollTo().performTextInput(proposal)
        rule.onNodeWithText("Review split").performScrollTo().performClick()
        settle()
        val draft = requireNotNull(rig.vm.newTask.split)
        assertEquals(false, draft.independent)
        assertEquals(null, draft.review)
        assertEquals(listOf("one", "two", "three"), draft.parts.map { it.agent })
        assertEquals("src/1", draft.parts[1].paths)
        assertEquals("Deliverable 2", draft.parts[2].deliverable)
        rule.onNodeWithText("Task 0").performScrollTo().performTextInput(" revised")
        tap("Keep as one job")
        assertEquals("Original goal", rig.vm.newTask.goal)
        assertEquals(null, rig.vm.newTask.split)
        assertEquals(emptyList<String>(), rig.writes)
    }

    @Test fun fromTheDrawerToOneStartedTaskKeepingTheGoalAcrossARebuild() {
        rule.setContent { if (shown) SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rule.onNodeWithText("Goal").performScrollTo().performTextInput("Fix the login")
        rig.vm.newTaskFolder("/home/demo/repo")
        settle()
        // As when the phone is turned: the screen is built again.
        shown = false
        settle()
        shown = true
        settle()
        rule.onNode(hasText("Fix the login")).assertExists()
        rule.onNode(isToggleable() and hasText("Separate working copy")).assertIsOn()
        rule.onNode(isToggleable() and hasText("Make a card")).assertIsOn()
        tap("Review")
        rule.onNodeWithText("Fix the login\nSay so when it is done.").assertExists()
        rule.onNodeWithText("Start task").performClick()
        settle()
        assertEquals(listOf("copy", "folder", "tab", "agent", "card"), rig.writes)
        rule.onNode(hasTestTag("new-task")).assertDoesNotExist()
    }

    @Test fun aFolderOutsideGitGreysTheSwitchAndSaysWhy() {
        rule.setContent { SessionDrawer(rig.vm, opening = false) }
        tap("＋ New task")
        rig.vm.newTask.git = com.billmongan.herdrdroid.herdr.GitFolder.No("That folder is not in a git repository.")
        rule.waitForIdle()
        rule.onNode(isToggleable() and hasText("Separate working copy")).assertIsOff()
        rule.onNodeWithText("Off: That folder is not in a git repository.", useUnmergedTree = true).assertExists()
    }
}
