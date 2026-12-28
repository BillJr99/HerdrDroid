package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.questions.ADVICE_WAITING
import com.billmongan.herdrdroid.questions.NONE_SET
import com.billmongan.herdrdroid.questions.NO_COORDINATOR
import com.billmongan.herdrdroid.questions.OwnWhy
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.recommendations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.2: one button for the coordinator's recommendations, a quieter one for the agents' own. */
@RunWith(AndroidJUnit4::class)
class Answers232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** The coordinator leaves its suggestion in its own folder, as [by]. */
    private fun AskRig.coordinatorSays(id: String, answer: String = "yes", by: String = "lead") {
        a.suggest(id, answer, by = by)
        val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
        java.io.File(a.hints, "$id.json").copyTo(java.io.File(folder, "$id.json"), overwrite = true)
        java.io.File(a.hints, "$id.json").delete()
    }

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rig.close(); rig.a.home.deleteRecursively(); rig.b.home.deleteRecursively() }
    }

    private fun AskRig.bar() = rule.setContent {
        Column(Modifier.verticalScroll(rememberScrollState())) { com.billmongan.herdrdroid.ui.RecommendedBar(vm, vm.recommendations(), "list") }
    }

    @Test fun theCoordinatorButtonShowsFromOneAndSendsOnlyTheCoordinators() = rig {
        coordinator()
        a.ask("Q-1"); coordinatorSays("Q-1")
        b.ask("Q-2"); b.suggest("Q-2", "no")
        read()
        val r = vm.recommendations()
        assertEquals(listOf("Q-1"), r.coordinator.map { it.row!!.item.id })
        assertEquals(listOf("Q-2"), r.agents.map { it.row!!.item.id })
        bar()
        rule.onNodeWithText("Answer all with the coordinator's recommendations (1 of 2, 1 left for you)").assertExists()
        rule.onNodeWithText("Answer 1 as the agents recommend").assertExists()
        // A list that just changed takes no tap.
        rule.onNodeWithTag("answer-coordinator").performScrollTo()
        rule.mainClock.advanceTimeBy(600); rule.waitForIdle()
        rule.onNodeWithTag("answer-coordinator").performClick()
        rule.waitForIdle(); idle()
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        assertEquals(0, b.decided.size)
    }

    @Test fun oneAgentsOwnAloneStaysOnItsCard() = rig {
        a.ask("Q-1"); a.suggest("Q-1")
        read()
        vm.recommendations().let { assertEquals(listOf(0, 0, 1), listOf(it.coordinator.size, it.agents.size, it.total)) }
    }

    @Test fun theCoordinatorCanRecommendOnItsOwnFiledRequestWithoutAnsweringIt() = rig {
        coordinator("lead")
        a.ask("Q-1", tab = "t9", agent = "codex"); coordinatorSays("Q-1", by = "lead")
        read()
        assertEquals(true, vm.waiting.hintOf(row("Q-1"))!!.coordinator)
        assertEquals(1, vm.recommendations().coordinator.size)
        assertEquals(0, a.decided.size)
    }

    /** Any agent can write into the folder, so it alone says nothing. */
    @Test fun onlyTheNameOfTheCoordinatorNamedNowCounts() = rig {
        a.ask("Q-1"); coordinatorSays("Q-1", by = "helper")
        read()
        fun counts() = (vm.waiting.hintOf(row("Q-1"))?.coordinator == true) to vm.recommendations().coordinator.size
        assertEquals("no coordinator file", false to 0, counts())
        coordinator("lead")
        assertEquals("another name in the folder", false to 0, counts())
        coordinator("helper")
        assertEquals(true to 1, counts())
    }

    @Test fun aSuggestionOfAFormerCoordinatorNoLongerCountsAlsoForWhatWasDrawn() = rig {
        coordinator()
        a.ask("Q-1"); coordinatorSays("Q-1")
        read()
        val drawn = vm.recommendations().coordinator
        assertEquals(1, drawn.size)
        coordinator("other")
        assertEquals(0, vm.recommendations().coordinator.size)
        vm.answerRecommended(drawn); idle()
        assertEquals(0, a.decided.size)
    }

    @Test fun itSaysHowManyNeedAnOwnAnswerAndWhy() = rig {
        coordinator()
        a.ask("Q-1"); coordinatorSays("Q-1")
        a.ask("Q-2", undo = "no"); coordinatorSays("Q-2")
        a.ask("Q-3")
        read()
        assertEquals(listOf(OwnWhy.NONE, OwnWhy.RISKY), vm.recommendations().why.sorted())
        bar()
        rule.onNodeWithTag("recommended-others")
            .assertTextContains("2 left for you:", substring = true)
            .assertTextContains("Makes Q-3. (no recommendation)", substring = true).assertTextContains("Makes Q-2. (can't be undone, or could do harm)", substring = true)
    }

    @Test fun theButtonSaysWhenNoCoordinatorCanBeReached() = rig {
        a.ask("Q-1")
        read()
        assertEquals(NONE_SET, vm.recommendations().note)
        vm.coordinatorSync.files[a.server.id] = CoordinatorFile(name = "lead")
        assertEquals(NO_COORDINATOR, vm.recommendations().note)
        bar()
        rule.onNodeWithTag("recommended-advice").assertTextContains(NO_COORDINATOR)
    }

    @Test fun theButtonAndTheCardSayWhileAdviceIsAwaited() = rig {
        coordinator()
        a.ask("Q-1")
        read()
        val open = row("Q-1")
        assertEquals(com.billmongan.herdrdroid.questions.ADVICE_SOON, vm.waiting.batch.advice.note(open))
        vm.waiting.batch.advice.asked(a.server.id, setOf(open.key))
        assertEquals(ADVICE_WAITING, vm.waiting.batch.advice.note(open))
        assertEquals(ADVICE_WAITING, vm.recommendations().note)
        coordinatorSays("Q-1")
        read()
        assertNull(vm.waiting.batch.advice.note(row("Q-1")))
    }
}
