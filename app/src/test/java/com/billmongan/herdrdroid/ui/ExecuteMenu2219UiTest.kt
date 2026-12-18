package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE

/** The long-press menu of an agent's message offers to run each command in it (2.2.19; every command since 2.2.20). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ExecuteMenu2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val ran = mutableListOf<String>()
    private val checked = mutableListOf<String>()
    private fun menu(text: String, certain: Boolean = true, offer: RunOffer? = RunOffer({ ran += it.command }, { checked += it })) = rule.setContent {
        androidx.compose.runtime.CompositionLocalProvider(LocalRunOffer provides offer) {
            CopyMenu(true, text, emptyList(), onDismiss = {}, commands = com.billmongan.herdrdroid.herdr.BangCommands.offered(text), certain = certain)
        }
    }

    @Test fun eachCommandIsAnItemThatRunsExactlyTheTextItShows() {
        menu("! pwd\n\n```sh\nls -la  \"a  b\"\n```\n\nand `git log -3`")
        rule.onNodeWithText("pwd").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("git log -3").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("ls -la  \"a  b\"").performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf("ls -la  \"a  b\""), ran); assertEquals(emptyList<String>(), checked) }
    }

    @Test fun textOffAScreenGoesToTheEditorFirst() {
        menu("! pwd", certain = false)
        rule.onNodeWithText("Check and run command…").performClick()
        rule.runOnIdle { assertEquals(listOf("pwd"), checked); assertEquals(emptyList<String>(), ran) }
    }

    @Test fun aHiddenPartIsNeverOffered() {
        menu("```\necho token=" + "sampleValue\n```")
        rule.onAllNodesWithTag("run-item").assertCountEquals(0)
    }

    @Test fun noItemWithoutACommandOrAPaneToRunItIn() {
        menu("! pwd", offer = null)
        rule.onAllNodesWithTag("run-item").assertCountEquals(0)
    }
}
