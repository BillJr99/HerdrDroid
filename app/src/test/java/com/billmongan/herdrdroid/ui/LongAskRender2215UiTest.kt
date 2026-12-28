package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.LoggedAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionCaptures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (the user: "That last question didn't render in chat view"): the two long Claude questions from that night
 * ("Hermes 47": about 900 characters with "(! bash ...)", and "Pre-auth": "!" and long option descriptions), captured
 * live at the pane's own size and at phone sizes, drawn by the chat's card on a phone-sized screen. Every word of the
 * question as Claude's log recorded it, to its last sentence, and every option's label and description must be drawn,
 * and the card must stay answerable (its options are buttons, not a read-only review).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w392dp-h760dp")
class LongAskRender2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun alnum(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun texts(n: SemanticsNode, out: MutableList<String>) {
        n.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        n.children.forEach { texts(it, out) }
    }

    @Test fun bothLongQuestionsDrawWholeAndAnswerable() {
        val caps = runBlocking {
            QuestionCaptures.all().filter { it.id.startsWith("captures/hd2215-long/claude/") }
                .map { Triple(it.id, QuestionCaptures.card(it), LoggedAsk.parse(it.ask)) }
        }
        assertEquals("captures", 9, caps.size)
        var shown by mutableStateOf<Prompt?>(null)
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shown?.let {
                    PromptQuestion(it, agent = "Claude", screen = null)
                    PromptCard(p = it, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, onShowTerminal = {})
                }
            }
        }
        val problems = mutableListOf<String>()
        for ((id, card, ask) in caps) {
            if (card == null || ask == null) { problems += "$id: card=${card != null} log=${ask != null}"; continue }
            if (card.terminalReview || card.choices.size < 3) problems += "$id: not answerable (review=${card.terminalReview}, ${card.choices.size} options)"
            rule.runOnIdle { shown = card }
            rule.waitForIdle()
            val all = mutableListOf<String>()
            texts(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), all)
            val drawn = alnum(all.joinToString(" "))
            val q = ask.questions.single()
            if (alnum(q.question) !in drawn) problems += "$id: question not drawn whole (ends \"${q.question.takeLast(40)}\")"
            q.labels.forEachIndexed { i, l ->
                if (alnum(l) !in drawn) problems += "$id: option \"$l\" not drawn"
                q.descriptions.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { d ->
                    if (alnum(d) !in drawn) problems += "$id: description of \"$l\" not drawn whole"
                }
            }
        }
        if (problems.isNotEmpty()) fail(problems.joinToString("\n"))
        assertTrue(true)
    }
}
