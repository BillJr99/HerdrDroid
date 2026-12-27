package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.questions.ADVICE_FROM
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.adviceForPrompt
import com.billmongan.herdrdroid.questions.adviceRequestOut
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.AgentScreen
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * hd237-advice-in-place: the coordinator asks about its own question by typing the request into the pane that
 * asked it. That message is the app's own and must not take the question away until the agent really answers,
 * works on or asks something else.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class AdviceInPlace237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("question-advice", 0).edit().clear().commit()
    }

    private val box = "──────────────────────────────\n❯ \n──────────────────────────────\n  ⏵⏵ auto mode on"
    private val ask = "The beds are dug. Want me to plant the beans now?"
    private val notice = ADVICE_FROM +
        """{"v":1,"id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","digest":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","answer":"Yes","reason":"The soil is warm.","by":"lead"}"""

    @Suppress("UNCHECKED_CAST")
    private fun AppViewModel.set(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<Any?>).value = value
    }

    private fun chat(screen: String, status: Status, log: List<Item>, test: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                f.status(status)
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = { f.vm.readPane(it) }) }
            rule.waitForIdle()
            rule.runOnIdle {
                f.reconnected()
                f.vm.transcriptPane = "p1"
                f.vm.set("transcriptItems", log)
                f.vm.set("transcriptState", TranscriptMode.ON)
            }
            rule.waitForIdle()
            test(f)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun cards() = rule.onAllNodesWithTag("text-question").fetchSemanticsNodes().size

    private fun step(f: SuccessiveCardAnswerTest.Fixture, status: Status, log: List<Item>, screen: String) {
        rule.runOnIdle {
            f.status(status)
            f.reconnected()
            f.vm.transcriptPane = "p1"
            f.vm.set("transcriptItems", log)
            f.vm.set("transcriptState", TranscriptMode.ON)
        }
        f.readSelectedPane()
        rule.waitForIdle()
        rule.waitUntil(5_000) { true }
    }

    /** A1b: the Waiting row for the coordinator's own dialog survives the request typed into that pane. */
    @Test fun theCoordinatorsOwnDialogSurvivesTheRequestTypedIntoThatPane() = adviceRig {
        a.settings = JSONObject("""{"order":["lead"]}""")
        a.lead.status = "blocked"
        a.lead.frame = cleanupMenu.replace("(Recommended)", "")
        look()
        val before = vm.questionsFeed.entries.single { it.source.pane.id == "p9" }
        assertEquals(EntryState.READY, before.state)
        // The phone filed its request for exactly this question: the card must stay while the answer is out.
        val asked = adviceForPrompt(a.server.id, a.panes().single { it.id == "p9" }, checkNotNull(before.prompt)).single()
        val prefs = vm.getApplication<Application>().getSharedPreferences("question-advice", 0)
        prefs.edit().putStringSet(a.server.id, setOf("${asked.id}:${asked.digest}")).putString("${a.server.id}:${asked.id}:${asked.digest}", "lead").apply()
        assertTrue("prefs hold the key", "${asked.id}:${asked.digest}" in prefs.getStringSet(a.server.id, null).orEmpty())
        val direct = adviceForPrompt(a.server.id, a.panes().single { it.id == "p9" }, before.prompt)
        assertTrue("adviceForPrompt is not empty: $direct", direct.isNotEmpty())
        assertEquals("${asked.id}:${asked.digest}", "${direct.single().id}:${direct.single().digest}")
        assertNull("a kept reply already? ${vm.questionAdvice(a.server.id, "p9", before.prompt)}",
            vm.questionAdvice(a.server.id, "p9", before.prompt))
        assertTrue("the question is pending before the flip", vm.adviceRequestOut(a.server.id, "p9", before.prompt))
        // The request goes into the very pane whose question it is about; herdr then says it works.
        a.lead.status = "working"
        a.lead.frame = "❯ [FROM:herdrdroid] $notice"
        look()
        val after = vm.questionsFeed.entries.filter { it.source.pane.id == "p9" }
        assertEquals("states after the request: ${after.map { it.state }}, pending=${after.map { it.source.advicePending }}", 1, after.size)
        assertEquals(EntryState.READY, after.single().state)
        assertEquals("same card", before.generation, after.single().generation)
        // Its reply repeats the question word for word: the same card, now with the suggestion in place.
        a.lead.status = "blocked"
        a.lead.frame = cleanupMenu.replace("(Recommended)", "")
        java.io.File(a.hints, "coordinator/${asked.id}.json").apply { parentFile.mkdirs() }
            .writeText(JSONObject().put("v", 1).put("id", asked.id).put("digest", asked.digest)
                .put("answer", "Keep everything").put("reason", "It fits the plan.").put("by", "lead").toString())
        later()
        val again = vm.questionsFeed.entries.single { it.source.pane.id == "p9" }
        assertEquals("same card", before.generation, again.generation)
        assertEquals(EntryState.READY, again.state)
        assertEquals("Keep everything", vm.questionAdvice(a.server.id, "p9", checkNotNull(again.prompt))?.answer)
    }

    /** The same hold in Chat: the coordinator's own dialog stays while its request is out. */
    @Test fun theChatCardStaysWhileTheRequestIsOut() {
        val frame = cleanupMenu.replace("(Recommended)", "")
        chat(frame, Status.NEEDS_YOU, emptyList()) { f ->
            rule.onAllNodesWithTag("card-title").assertCountEquals(1)
            val prompt = checkNotNull(detectPrompt(frame, true, "claude")).forCard()
            val asked = adviceForPrompt(f.vm.current!!.id, checkNotNull(f.vm.pane("p1")), prompt).single()
            val prefs = f.vm.getApplication<Application>().getSharedPreferences("question-advice", 0)
            prefs.edit().putStringSet(f.vm.current!!.id, setOf("${asked.id}:${asked.digest}")).apply()
            // The notice goes into that pane; herdr says it works, the dialog is off the screen.
            rule.runOnUiThread { f.frame = "❯ [FROM:herdrdroid] $notice"; f.status(Status.WORKING) }
            f.readSelectedPane()
            f.readSelectedPane()
            rule.waitForIdle()
            val after = f.vm.getApplication<Application>().getSharedPreferences("question-advice", 0)
            assertTrue("prefs hold after the flip",
                "${asked.id}:${asked.digest}" in after.getStringSet(f.vm.current!!.id, null).orEmpty())
            val again = adviceForPrompt(f.vm.current!!.id, checkNotNull(f.vm.pane("p1")), prompt).single()
            assertEquals("same key after the flip", "${asked.id}:${asked.digest}", "${again.id}:${again.digest}")
            assertTrue("pending with the original prompt",
                f.vm.adviceRequestOut(f.vm.current!!.id, "p1", prompt))
            assertTrue("pending after the flip",
                f.vm.adviceRequestOut(f.vm.current!!.id, "p1", null))
            rule.onAllNodesWithTag("card-title").assertCountEquals(1)
        }
    }

    /** A1: the app's own request in the coordinator's pane leaves the plain-text question card in place. */
    @Test fun theAppsOwnRequestInThatPaneDoesNotTakeItsQuestionAway() {
        chat("● $ask\n\n$box", Status.DONE, listOf(UserItem("u", "go on"), TextItem("t", ask))) { f ->
            assertEquals("the card shows at first", 1, cards())
            // The plugin types the request into the very pane whose question it is about. The agent takes it and works.
            step(f, Status.WORKING, listOf(UserItem("u", "go on"), TextItem("t", ask), UserItem("n", notice)), "● $ask\n\n❯ [FROM:herdrdroid] $notice\n\n$box")
            assertEquals("still there while the coordinator works on the request", 1, cards())
            // Its reply asks the very same words again, and now the suggestion file has the answer.
            step(f, Status.DONE, listOf(UserItem("u", "go on"), TextItem("t", ask), UserItem("n", notice), TextItem("t2", ask)), "● $ask\n\n$box")
            assertEquals("still there when the question comes back word for word", 1, cards())
            rule.onAllNodesWithTag("text-question-title").assertCountEquals(1)
        }
    }
}
