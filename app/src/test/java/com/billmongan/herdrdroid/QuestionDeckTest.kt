package com.billmongan.herdrdroid

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.plugins.*
import com.billmongan.herdrdroid.questions.*
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.QuestionDeck
import com.billmongan.herdrdroid.ui.QuestionDraft
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class QuestionDeckTest {
    @get:Rule(order = OUTERMOST_RULE) val idle = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private class Tool(id: String) : AskSide(id) {
        val calls = mutableListOf<String>()
        var replyBody = ""
        var modern = true
        var waitList: CompletableDeferred<Unit>? = null
        var onWrite: suspend () -> Unit = {}
        fun item(n: Int = 1, digit: String = "a", state: String = "open") = """{"id":"QN-0000000$n",
            "digest":"${digit.repeat(64)}","state":"$state","created":$n,"expires":200,"pane":"p1",
            "private":true,"questions":[{"text":"Private prompt","options":[{"label":"A"},{"label":"B"}],"free_text":true}]}"""
        fun list(vararg items: String) = """{"v":1,"now":100,"items":[${items.joinToString()}]}"""
        var page = list(item())
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (" question-queue " !in command) return super.immediate(command, timeoutSeconds, expectedConnection)
            calls += command
            if ("'info'" in command) return ExecResult(0, """{"v":1,"ok":true,"plugin_id":"herdrdroid.questions","answer_stdin":$modern}""", "")
            if ("'list'" in command) { waitList?.await(); return ExecResult(0, page, "") }
            onWrite()
            return ExecResult(2, "", "usage")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if (" question-queue " !in command) return super.input(command, input, expectedConnection)
            calls += command
            replyBody = input.decodeToString()
            onWrite()
            return ExecResult(0, "QN-00000001 answered by app", "")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun AskRig.enable(tool: Tool, on: Boolean) {
        val field = PluginChecks::class.java.getDeclaredField("states").apply { isAccessible = true }
        val states = field.get(vm.pluginChecks) as MutableMap<String, Map<AppPlugin, PluginState>>
        states[tool.server.id] = mapOf(AppPlugin.QUESTIONS to PluginState.Installed("1.0.0", on))
    }

    private fun rig(test: AskRig.(Tool, Tool) -> Unit) {
        val first = Tool("fixture-a")
        val second = Tool("fixture-b").apply { page = list() }
        val rig = AskRig(first, second)
        try {
            rig.enable(first, true)
            rig.enable(second, true)
            rig.test(first, second)
        } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.load(tool: Tool) = runBlocking { vm.waiting.questionRows.round(vm, tool.server.id, tool.server.label) }
    private val AskRig.deck get() = vm.waiting.questionRows
    private val answer = listOf(QuestionAnswer(0, null, "typed reply"))

    @Test fun listAloneSetsReadiness() = rig { tool, _ ->
        load(tool)
        val list = tool.calls.single { "'list'" in it }
        assertTrue("'--private'" in list && "HERDRDROID_QUESTION_CARDS=1" in list)
        assertTrue(tool.calls.filterNot { "'list'" in it }.none { "HERDRDROID_QUESTION_CARDS" in it })
    }

    @Test fun stdinOnlyCarriesPrivateAnswers() = rig { tool, _ ->
        load(tool)
        val row = deck.visible().single()
        runBlocking { vm.sendQuestionAnswer(row.serverId, row.item, answer) }
        val cmd = tool.calls.single { "'answer'" in it }
        assertFalse("typed reply" in cmd || "HERDRDROID_QUESTION_CARDS" in cmd)
        assertTrue("'--stdin'" in cmd && row.item.digest in cmd)
        assertEquals("typed reply", JSONObject(tool.replyBody).getJSONArray("answers").getJSONObject(0).getString("text"))
    }

    @Test fun oldToolOffersUpdateInsteadOfAnswer() = rig { tool, _ ->
        tool.modern = false
        load(tool)
        rule.setContent { QuestionDeck(vm) }
        rule.onNodeWithText("Update the Questions plugin", substring = true).assertExists()
        rule.onNodeWithTag("question-answer-QN-00000001").assertDoesNotExist()
        assertFalse(tool.calls.any { "'answer'" in it })
    }

    @Test fun identityIncludesServerRequestAndDigest() = rig { first, second ->
        first.page = first.list(first.item(), first.item(2))
        second.page = second.list(second.item())
        load(first); load(second)
        val keys = deck.visible().map { it.identity }.toSet()
        assertEquals(3, keys.size)
        first.page = first.list(first.item(digit = "b"))
        load(first)
        assertFalse(deck.visible().first { it.serverId == first.server.id }.identity in keys)
        val line = vm.waiting.cardLine.line(cardLineKey(first.server.id, "p1"))
        assertEquals("", line.item(line.identities().single())!!.title)
    }

    @Test fun oneAttemptAfterLostReply() = rig { tool, _ ->
        load(tool)
        val row = deck.visible().single()
        val release = CompletableDeferred<Unit>()
        tool.onWrite = { release.await(); tool.page = tool.list(tool.item(state = "answered")); throw java.io.IOException() }
        runBlocking {
            val first = async(start = CoroutineStart.UNDISPATCHED) { vm.sendQuestionAnswer(row.serverId, row.item, answer) }
            val second = async(start = CoroutineStart.UNDISPATCHED) { vm.sendQuestionAnswer(row.serverId, row.item, answer) }
            release.complete(Unit)
            first.await(); second.await()
        }
        assertEquals(1, tool.calls.count { "'answer'" in it })
        assertTrue(deck.visible().isEmpty())
    }

    @Test fun laterRotatesAndRetainsOnlyMatchingDraft() = rig { tool, _ ->
        tool.page = tool.list(tool.item(), tool.item(2))
        load(tool)
        val restore = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restore.setContent { QuestionDeck(vm) }
        rule.onNodeWithText("1 more waiting").assertExists()
        rule.onNodeWithTag("question-card-QN-00000002").assertDoesNotExist()
        rule.onNodeWithTag("question-text-0").performTextInput("my reply")
        rule.onNodeWithTag("question-later-QN-00000001").performClick()
        rule.onNodeWithTag("question-later-QN-00000002").performClick()
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("my reply").assertExists()
        tool.page = tool.list(tool.item(digit = "b"))
        rule.runOnIdle { load(tool) }
        rule.onNodeWithText("my reply").assertDoesNotExist()
        rule.onNodeWithText("1 more waiting").assertDoesNotExist()
    }

    @Test fun draftSurvivesLeavingAndNewArrivalDoesNotCoverIt() = rig { tool, _ ->
        load(tool)
        val showing = androidx.compose.runtime.mutableStateOf(true)
        rule.setContent { if (showing.value) QuestionDeck(vm) }
        rule.onNodeWithTag("question-text-0").performTextInput("unfinished")
        rule.runOnIdle { showing.value = false }
        rule.onNodeWithTag("question-deck").assertDoesNotExist()
        rule.runOnIdle {
            tool.page = tool.list(tool.item(), tool.item(2).replace("\"created\":2", "\"created\":0"))
            load(tool)
            showing.value = true
        }
        rule.onNodeWithText("unfinished").assertExists()
        rule.onNodeWithText("1 more waiting").assertExists()
    }

    @Test fun endedOrMalformedRowsLeaveTheLastPane() = rig { tool, _ ->
        val line = vm.waiting.cardLine.line(cardLineKey(tool.server.id, "p1"))
        for (page in listOf(tool.list(), tool.list(tool.item(state = "withdrawn")), tool.list(tool.item(state = "answered")),
            tool.list(tool.item().replace("200", "100")), tool.list(tool.item().replace("{", "{\"status\":\"expired\",")), "bad")) {
            tool.page = tool.list(tool.item()); load(tool)
            assertEquals(1, line.identities().size)
            tool.page = page; load(tool)
            assertTrue(deck.visible().isEmpty() && line.identities().isEmpty())
        }
    }

    @Test fun disabledOrOfflineStopsPolling() = rig { tool, _ ->
        load(tool)
        enable(tool, false)
        tool.calls.clear(); load(tool)
        assertTrue(tool.calls.isEmpty() && deck.visible().isEmpty())
        enable(tool, true); load(tool)
        tool.connection = null
        read()
        assertTrue(deck.visible().isEmpty())
    }

    @Test fun fastServerPublishesBeforeSlowServerFinishes() = rig { first, second ->
        first.waitList = CompletableDeferred()
        second.page = second.list(second.item())
        runBlocking {
            val poll = launch { vm.waiting.round() }
            try {
                withTimeout(3000) { while (deck.visible().none { it.serverId == second.server.id }) delay(10) }
            } finally { first.waitList!!.complete(Unit); poll.join() }
        }
    }

    @Test fun choicesAndFreeTextUseSeparateEntries() = rig { tool, _ ->
        load(tool)
        val item = deck.visible().single().item
        val multi = item.copy(questions = listOf(item.questions.single().copy(multi = true)))
        val ticks = QuestionDraft(mapOf(0 to setOf("A","B")))
        assertEquals(2, ticks.answers(multi)?.size)
        val mixed = ticks.copy(texts = mapOf(0 to "typed"))
        assertEquals(3, mixed.answers(multi)?.size)
        assertTrue(mixed.answers(multi)!!.all { (it.label == null) != (it.text == null) })
        assertNull(QuestionDraft(mapOf(0 to setOf("A")), mixed.texts).answers(item))
    }

    @Test fun missingDefaultSaysSkipped() = rig { tool, _ ->
        tool.page = tool.list(tool.item(state = "defaulted"))
        load(tool)
        rule.setContent { QuestionDeck(vm) }
        rule.onNodeWithText("skipped", substring = true).assertExists()
    }
}
