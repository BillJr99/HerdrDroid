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
    @get:Rule(order = OUTERMOST_RULE + 1) val probe = org.junit.rules.TestRule { base, _ -> object : org.junit.runners.model.Statement() { override fun evaluate() = watch(base) } }
    @get:Rule val rule = createComposeRule()
    @Volatile private var at = "body"
    private fun watch(base: org.junit.runners.model.Statement) {
        val main = Thread.currentThread()
        val stacks = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val writes = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val from = System.nanoTime()
        fun late() = System.nanoTime() - from > 20_000_000_000L
        val sampler = Thread {
            try { while (true) {
                Thread.sleep(20)
                if (late()) main.stackTrace.filter { "herdrdroid" in it.className || "androidx.compose" in it.className }.take(7)
                    .joinToString("<") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }.let { stacks.merge(it, 1, Int::plus) }
            } } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }
        try { base.evaluate() } catch (e: Throwable) {
            fun top(m: Map<String, Int>, n: Int) = m.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { "${it.value} ${it.key}" }
            throw AssertionError("AT $at ${e.javaClass.simpleName}\nWRITES\n${top(writes, 8)}\nSTACKS\n${top(stacks, 14)}", e)
        } finally { sampler.interrupt() }
    }


    private val rig = NewTaskRig()
    private var shown by mutableStateOf(true)

    @After fun clean() { at = "clean"; rig.vm.clearForTest(); at = "cleaned" }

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
    @Test fun aFolder0() = aFolderOutsideGitGreysTheSwitchAndSaysWhy()
    @Test fun fromDrawer0() = fromTheDrawerToOneStartedTaskKeepingTheGoalAcrossARebuild()
    @Test fun aFolder1() = aFolderOutsideGitGreysTheSwitchAndSaysWhy()
    @Test fun fromDrawer1() = fromTheDrawerToOneStartedTaskKeepingTheGoalAcrossARebuild()
    @Test fun aFolder2() = aFolderOutsideGitGreysTheSwitchAndSaysWhy()
    @Test fun fromDrawer2() = fromTheDrawerToOneStartedTaskKeepingTheGoalAcrossARebuild()
    @Test fun aFolder3() = aFolderOutsideGitGreysTheSwitchAndSaysWhy()
    @Test fun fromDrawer3() = fromTheDrawerToOneStartedTaskKeepingTheGoalAcrossARebuild()
}
