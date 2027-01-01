package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginChecks
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionAnswer
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.TypedAnswer
import com.billmongan.herdrdroid.ui.TypedAnswerDialog
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.ApprovalForm
import com.billmongan.herdrdroid.ui.PaneAskCards
import com.billmongan.herdrdroid.ui.QuestionDeck
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp")
class HuntCards0101Test {
    @get:Rule(order = OUTERMOST_RULE) val idle = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var question = false

    private class QTool(id: String) : AskSide(id) {
        var page = ""
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (" question-queue " !in command) return super.immediate(command, timeoutSeconds, expectedConnection)
            if ("'info'" in command) return ExecResult(0, """{"v":1,"ok":true,"plugin_id":"herdrdroid.questions","answer_stdin":true}""", "")
            if ("'list'" in command) return ExecResult(0, page, "")
            return ExecResult(2, "", "usage")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if (" question-queue " !in command) return super.input(command, input, expectedConnection)
            return ExecResult(0, "QN-00000001 answered by app", "")
        }
        fun item(n: Int) = """{"id":"QN-0000000$n","digest":"${"a".repeat(64)}","state":"open","created":$n,"expires":200,
            |"pane":"p1","private":false,"questions":[{"header":"H","text":"Pick one","options":[{"label":"A"},{"label":"B"}],"free_text":true}]}""".trimMargin()
        fun list(vararg items: String) = """{"v":1,"now":100,"items":[${items.joinToString()}]}"""
    }

    @Suppress("UNCHECKED_CAST")
    private fun AskRig.enableQuestions(tool: QTool) {
        val field = PluginChecks::class.java.getDeclaredField("states").apply { isAccessible = true }
        val states = field.get(vm.pluginChecks) as MutableMap<String, Map<AppPlugin, PluginState>>
        states[tool.server.id] = mapOf(AppPlugin.QUESTIONS to PluginState.Installed("1.0.0", true))
    }

    @Test fun rotationKeepsTheCardsPlacedUnderAQuestion() {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1")
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent { PaneAskCards(rig.vm, "p1", rig.a.pane(), questionOpen = question) }
            rule.onNodeWithTag("ask-approve").assertExists()
            question = true
            rig.idle()
            rule.onNodeWithTag("ask-approve").assertExists()
            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithTag("ask-approve").assertExists()
        } finally { rig.close() }
    }

    @Test fun rotationKeepsTheWholeCommandOpen() {
        val rig = AskRig()
        try {
            val long = (1..20).joinToString("\n") { "echo $it" }
            rig.a.ask("Q-1", command = long, cut = true)
            rig.a.whole["Q-1"] = long
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.onNodeWithTag("ask-show").performClick()
            fun lines(): Int {
                val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                rule.onNodeWithTag("ask-command").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(got)
                return got.single().lineCount
            }
            assertEquals(20, lines())
            restore.emulateSavedInstanceStateRestore()
            assertEquals(20, lines())
        } finally { rig.close() }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp")
    fun questionCardButtonsFitANarrowPhoneWithLargeText() {
        val tool = QTool("fixture-a")
        val rig = AskRig(tool)
        try {
            rig.enableQuestions(tool)
            tool.page = tool.list(tool.item(1), tool.item(2))
            runBlocking { rig.vm.waiting.questionRows.round(rig.vm, tool.server.id, tool.server.label) }
            rule.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.size(320.dp, 640.dp)) { QuestionDeck(rig.vm) }
                }
            }
            for (tag in listOf("question-answer-QN-00000001", "question-later-QN-00000001")) {
                val b = rule.onNodeWithTag(tag).performScrollTo().getUnclippedBoundsInRoot()
                assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
            }
        } finally { rig.close() }
    }

    @Test fun rotationKeepsTheTypedAnswerText() {
        val prompt = Prompt("Which one?", listOf(Choice("Red", "1", false)), selected = "1")
        val entry = QuestionEntry(
            QuestionSource("laptop", "Laptop", true, Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "worker", terminalId = "t1")),
            EntryState.READY, System.currentTimeMillis(), prompt = prompt, target = Any())
        val restore = StateRestorationTester(rule)
        restore.setContent { TypedAnswerDialog(TypedAnswer(entry, prompt, null), submitted = false, sending = false, problem = null, onDismiss = {}, onSend = {}) }
        rule.onNodeWithTag("questions-typed").performTextInput("my answer")
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("questions-typed").assertTextContains("my answer")
    }

    @Test fun oldServerAndBatchServerBothAnswer() {
        val old = BatchCode224Test.Tool().apply { flag = false }
        val neu = BatchCode224Test.Tool("fixture-b").apply { flag = true }
        val rig = AskRig(old, neu)
        try {
            rig.a.ask("Q-1"); rig.b.ask("Q-2"); rig.read()
            val batch = rig.vm.waiting.batch
            batch.choose("list", rig.row("Q-1"), AskPick.YES); rig.idle()
            assertEquals("approved", old.items.getValue("Q-1").getString("status"))
            batch.choose("list", rig.row("Q-2"), AskPick.YES); rig.idle()
            batch.sendMarked("list", rig.vm.waiting.open(), batch.selection(rig.vm.waiting.open())); rig.idle()
            batch.code("123456"); rig.idle()
            assertEquals("approved", neu.items.getValue("Q-2").getString("status"))
        } finally { rig.close() }
    }

    @Test fun oneBadQuestionDoesNotDropTheGoodOnes() {
        val tool = QTool("fixture-a")
        val rig = AskRig(tool)
        try {
            rig.enableQuestions(tool)
            tool.page = tool.list(tool.item(1), """{"id":"QN-00000002","digest":"${"a".repeat(64)}","state":"open","created":2,
                |"expires":200,"pane":"p1","private":false,"questions":[]}""".trimMargin())
            runBlocking { rig.vm.waiting.questionRows.round(rig.vm, tool.server.id, tool.server.label) }
            assertTrue(rig.vm.waiting.questionRows.visible().isNotEmpty())
        } finally { rig.close() }
    }

    @Test fun answeringOnOneServerMovesTheDeckToTheOther() {
        val first = QTool("fixture-a")
        val second = QTool("fixture-b")
        val rig = AskRig(first, second)
        try {
            rig.enableQuestions(first)
            rig.enableQuestions(second)
            first.page = first.list(first.item(1))
            second.page = second.list(second.item(2))
            runBlocking {
                rig.vm.waiting.questionRows.round(rig.vm, first.server.id, first.server.label)
                rig.vm.waiting.questionRows.round(rig.vm, second.server.id, second.server.label)
            }
            val deck = rig.vm.waiting.questionRows
            assertEquals(2, deck.visible().size)
            val shown = deck.shown(deck.visible())!!
            runBlocking { rig.vm.sendQuestionAnswer(shown.serverId, shown.item, listOf(QuestionAnswer(0, "A", null))) }
            assertEquals(1, deck.visible().size)
        } finally { rig.close() }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp")
    fun aLongOptionStaysInsideAtLargeText() {
        val tool = QTool("fixture-a")
        val rig = AskRig(tool)
        try {
            rig.enableQuestions(tool)
            val description = "long ".repeat(40)
            tool.page = tool.list("""{"id":"QN-00000001","digest":"${"a".repeat(64)}","state":"open","created":1,"expires":200,
                |"pane":"p1","private":false,"questions":[{"header":"H","text":"Pick","options":[{"label":"A","description":"$description"},{"label":"B"}],"free_text":false}]}""".trimMargin())
            runBlocking { rig.vm.waiting.questionRows.round(rig.vm, tool.server.id, tool.server.label) }
            rule.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.size(320.dp, 640.dp)) { QuestionDeck(rig.vm) }
                }
            }
            rule.onNodeWithTag("question-field-0").performScrollTo()
            val nodes = rule.onAllNodesWithText("long", substring = true)
            for (i in 0 until nodes.fetchSemanticsNodes().size) {
                val b = nodes[i].getUnclippedBoundsInRoot()
                assertTrue("$b", b.left >= 0.dp && b.right <= 320.dp)
            }
        } finally { rig.close() }
    }
}
