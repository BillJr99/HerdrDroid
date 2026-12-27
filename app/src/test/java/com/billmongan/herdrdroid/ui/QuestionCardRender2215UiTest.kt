package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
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
 * 2.2.15 (the user: "automate rendering"): every question capture's card, as the app builds it
 * ([QuestionCaptures.pipelineCard]), drawn by the chat's own [PromptCard] on a phone-sized screen. The question's
 * start and every option must be composed and reachable by scrolling, and no card may be the cut-off card when
 * the capture's history or Claude's log holds the question (that is checked on the model by QuestionInventory2215Test;
 * here the drawn title is checked).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w392dp-h760dp")
class QuestionCardRender2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val OWN_ROWS = setOf("Type something.", "Chat about this", "Other", "Type your answer…", "Type your own answer")

    /**
     * A short piece of [text] as the card draws it: its first row, up to a run of spaces (where a description
     * starts), without markdown marks, a leading "N. " or leading marks, at most 20 characters.
     */
    private fun probe(text: String): String {
        val first = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            .split(Regex("""\s{2,}""")).first().split(" - ").first()
            .replace(Regex("""^(\[[ xX✓✔]]\s*)"""), "").replace(Regex("""^\d{1,2}\.\s+"""), "")
            .replace("`", "").replace("*", "").replace(Regex("""^[^\p{L}\p{N}]+"""), "")
        return first.take(20).trim()
    }

    private var shownNow: Prompt? = null
    private val stuck = mutableListOf<String>()

    /** A card measures itself first and then shows or drops its line: a frame later than the first idle moment. */
    private fun settle() {
        repeat(2) { rule.waitForIdle(); rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
    }

    /**
     * Opens every body that its box cuts, with one tap each. The boxes tell which are cut: the words on the line can
     * be read late here, and a second tap would shut the body again.
     */
    private fun openCutBodies() {
        for ((tag, more) in listOf("card-body" to "card-body-more", "card-code-cut" to "card-code-more")) {
            fun nodes(t: String) = rule.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes()
            fun cut(): SemanticsNode? {
                val whole = nodes("$tag-content")
                return nodes(tag).zip(whole).firstOrNull { (box, all) -> box.size.height < all.size.height }?.first
            }
            if (nodes(more).isEmpty()) continue
            assertEquals(nodes(tag).size, nodes("$tag-content").size)
            // Opening one body can bring another line into the card, so look again until none is cut.
            for (round in 1..8) {
                settle()
                val box = cut() ?: break
                val under = box.positionInRoot.y + box.size.height
                val line = nodes(more).filter { it.positionInRoot.y >= under - 1 }.minByOrNull { it.positionInRoot.y }
                assertTrue("$tag has no line to open it on ${shownNow?.question?.take(80)}", line != null)
                val before = nodes(tag).count()
                val cutBefore = nodes(tag).zip(nodes("$tag-content")).count { (b, all) -> b.size.height < all.size.height }
                rule.runOnIdle { line!!.config[SemanticsActions.OnClick].action!!() }
                fun cutNow() = nodes(tag).zip(nodes("$tag-content")).count { (b, all) -> b.size.height < all.size.height }
                val opened = runCatching {
                    rule.waitUntil(5_000) { Snapshot.sendApplyNotifications(); rule.waitForIdle(); cutNow() < cutBefore }
                }.isSuccess
                if (!opened) {
                    fun sizes() = nodes(tag).zip(nodes("$tag-content")).joinToString { (b, all) -> "${b.size.height}/${all.size.height}" }
                    fun says() = nodes(more).joinToString { n -> (n.config.getOrNull(SemanticsProperties.Text) ?: n.children.mapNotNull { it.config.getOrNull(SemanticsProperties.Text) }).toString() }
                    val now = "${sizes()} ${says()}"
                    rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle()
                    val later = "${sizes()} ${says()}"
                    rule.runOnUiThread { rule.activity.window.decorView.requestLayout() }; rule.waitForIdle()
                    val laidOut = "${sizes()} ${says()}"
                    val again = nodes(more).first()
                    rule.runOnIdle { again.config[SemanticsActions.OnClick].action!!() }
                    settle()
                    stuck += "$tag round $round clock ${rule.mainClock.currentTime} on ${shownNow?.question?.take(50)?.replace('\n', ' ')}: $before boxes; after the tap $now; a second later $later; laid out again $laidOut; second tap ${sizes()} ${says()}"
                    return
                }
            }
            if (cut() != null) stuck += "$tag stays cut on ${shownNow?.question?.take(80)}"
        }
    }

    @Test fun everyCaptureCardDrawsItsQuestionAndEveryOption() {
        val cards = runBlocking {
            QuestionCaptures.all().mapNotNull { c -> QuestionCaptures.card(c)?.let { c.id to it } }
        }
        assertTrue("cards: ${cards.size}", cards.size >= 150)
        var shown by mutableStateOf<Prompt?>(null)
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shown?.let {
                    PromptQuestion(it, agent = "Agent", screen = null)
                    PromptCard(p = it, agent = "Agent", onChoice = {}, onKey = {}, onTypeAnswer = {}, onShowTerminal = {})
                }
            }
        }
        val problems = mutableListOf<String>()
        var drawn = 0
        for ((id, card) in cards) {
            // Approvals draw their own button set; this test is about questions.
            if (card.choices.any { it.label.startsWith("Yes, proceed") } ||
                card.question.contains("Dangerous Command")) continue
            rule.runOnIdle { shown = card }
            rule.waitForIdle()
            val needles = buildList {
                card.shownParts().blocks.firstOrNull { it.text.isNotBlank() }?.let { add("question" to probe(it.text)) }
                // The agents' own typed-answer rows are drawn as the card's answer field, not as an option button.
                card.choices.filterNot { isTypedAnswerChoice(it.label) || it.label.trim() in OWN_ROWS }.forEach { add("option" to probe(it.label)) }
            }
            // A cut question or command hides rows in its box. One tap must open it, as a reader does.
            shownNow = card
            openCutBodies()
            for ((what, needle) in needles) {
                if (needle.isEmpty()) continue
                val nodes = rule.onAllNodesWithText(needle, substring = true, useUnmergedTree = true)
                if (nodes.fetchSemanticsNodes().isEmpty()) {
                    if (problems.isEmpty()) System.err.println("UITREE $id\n" + rule.onRoot(useUnmergedTree = true).printToString(maxDepth = 60))
                    problems += "$id: $what \"$needle\" not drawn"; continue
                }
            }
            drawn++
        }
        assertTrue("${stuck.size} stuck of $drawn:\n" + stuck.joinToString("\n"), stuck.isEmpty())
        if (problems.isNotEmpty()) fail(problems.size.toString() + " problem(s) in $drawn cards:\n" + problems.joinToString("\n"))
    }

    @Test fun tallClaudeQuestionsFromTheLogDrawWholeWithoutTheCutOffCard() {
        val tall = runBlocking {
            QuestionCaptures.all().filter { it.id.startsWith("captures/hd2215-tall/claude/long4") }.map { it.id to QuestionCaptures.card(it)!! }
        }
        assertTrue(tall.size >= 5)
        var shown by mutableStateOf<Prompt?>(null)
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shown?.let {
                    PromptQuestion(it, agent = "Claude", screen = null)
                    PromptCard(p = it, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, onShowTerminal = {}, onRefreshQuestion = {})
                }
            }
        }
        for ((id, card) in tall) {
            rule.runOnIdle { shown = card }
            rule.waitForIdle()
            for (needle in listOf("Before I change the release pipeline", "nightly job use?", "Named volume", "Rebuild nightly",
                    "Remote cache", "Volume, wiped Sundays")) {
                val nodes = rule.onAllNodesWithText(needle, substring = true, useUnmergedTree = true)
                assertTrue("$id: \"$needle\" not drawn", nodes.fetchSemanticsNodes().isNotEmpty())
                nodes[0].performScrollTo()
            }
            assertTrue("$id: cut-off card drawn", rule.onAllNodesWithText("is above the screen and not in the pane", substring = true)
                .fetchSemanticsNodes().isEmpty())
            assertTrue("$id: top-off review drawn", rule.onAllNodesWithText("top off screen", substring = true)
                .fetchSemanticsNodes().isEmpty())
            // 2.2.15 (the user: "No need to prompt me to see the entire question or to refresh a question"): no review
            // note, no Refresh question and no Reading state on a question the history or the log holds.
            assertTrue("$id: review note drawn", rule.onAllNodesWithTag("card-review-note").fetchSemanticsNodes().isEmpty())
            assertTrue("$id: Refresh question drawn", rule.onAllNodesWithTag("card-refresh-question").fetchSemanticsNodes().isEmpty())
            assertTrue("$id: Reading drawn", rule.onAllNodesWithText("Reading", substring = true).fetchSemanticsNodes().isEmpty())
        }
    }
}
