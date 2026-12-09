package com.billmongan.herdrdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.17: the board dependency graph on screen, with native graphics so text is really measured. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardGraph2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(id: String, title: String, status: String, owner: String, deps: List<String> = emptyList(), waiting: List<String> = emptyList()) =
        BoardCard(JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
            .put("depends_on", JSONArray(deps)).put("waiting_on", JSONArray(waiting)))

    private val cards = listOf(
        card("hd2217-board-graph", "HerdrDroid 2.2.17: board dependency chart as horizontally scrolling mermaid-style graph", "doing", "claude"),
        card("hd2217-coordinator", "HerdrDroid 2.2.17 coordinator: land every branch, run full suite and publish", "waiting", "claude", deps = listOf("hd2217-board-graph", "hd2217-chat-drafts")),
        card("hd2217-chat-drafts", "Chat draft colour follow-up from the 2.2.16 review", "review", "agy"),
        card("hd2217-publish", "Publish HerdrDroid 2.2.17 signed APK from CI and verify the release assets", "waiting", "claude", deps = listOf("hd2217-coordinator"), waiting = listOf("nightly-ci-green")),
        card("hd2217-x-pull", "X pull of the repo after the 2.2.17 release push", "backlog", "claude", deps = listOf("hd2217-publish")),
        card("hd2217-board-sync", "Board sync: resync when the rev jumps by more than one", "blocked", "claude", waiting = listOf("relay-quota-reset")),
        card("hd2216-done-card", "Board detail dependents and depends-on labels", "done", "pi"),
        card("hd2217-retro", "Retrospective notes for the 2.2.17 cycle", "backlog", "claude", deps = listOf("hd2217-x-pull", "hd2216-done-card")),
    )

    private fun show(opened: MutableList<Pair<String, String>> = mutableListOf()) {
        rule.setContent {
            MaterialTheme {
                BoardGraphCanvas(BoardSource("one", "First"), cards) { s, id -> opened += s to id }
            }
        }
    }

    @Test fun everyBoxShowsItsFullIdAndTitleWithoutOverflowOrEllipsis() {
        show()
        cards.forEach { c ->
            val tag = "board-graph-node-${c.id}"
            rule.onNodeWithTag(tag).performScrollTo()
            val box = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            val texts = mutableListOf<String>()
            fun walk(n: SemanticsNode) {
                n.config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
                n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get ->
                    val results = mutableListOf<TextLayoutResult>()
                    get.invoke(results)
                    results.forEach { r ->
                        assertFalse("${c.id} ellipsis", (0 until r.lineCount).any { r.isLineEllipsized(it) })
                        if (r.layoutInput.text.text == c.id) assertEquals("${c.id} id wraps", 1, r.lineCount)
                        // Robolectric reports didOverflowWidth for text that fits, so compare the drawn line to the node.
                        val drawn = (0 until r.lineCount).maxOf { r.getLineRight(it) - r.getLineLeft(it) }
                        assertTrue("${c.id} draws past its line (${drawn.toInt()} > ${n.size.width})", drawn <= n.size.width + 1f)
                        val b = n.boundsInRoot
                        val edge = box.boundsInRoot
                        assertTrue(
                            "${c.id} text past the box L${b.left.toInt()} R${b.right.toInt()} T${b.top.toInt()} B${b.bottom.toInt()} box L${edge.left.toInt()} R${edge.right.toInt()} T${edge.top.toInt()} B${edge.bottom.toInt()}",
                            b.left >= edge.left - 1f && b.right <= edge.right + 1f && b.top >= edge.top - 1f && b.bottom <= edge.bottom + 1f,
                        )
                    }
                }
                n.children.forEach { walk(it) }
            }
            walk(box)
            assertTrue("${c.id} id not drawn", texts.any { it == c.id })
            val drawnWords = texts.joinToString(" ") { it.trim() }.split(Regex("\\s+")).filter { it.isNotEmpty() }
            var at = 0
            for (word in c.title.split(Regex("\\s+"))) {
                val found = drawnWords.subList(at, drawnWords.size).indexOf(word)
                assertTrue("${c.id} missing \"$word\"", found >= 0)
                at += found + 1
            }
        }
    }

    @Test fun tapOnABoxOpensTheCard() {
        val opened = mutableListOf<Pair<String, String>>()
        show(opened)
        rule.onNodeWithTag("board-graph-node-hd2217-chat-drafts").performScrollTo().performClick()
        assertEquals(listOf("one" to "hd2217-chat-drafts"), opened)
    }

    @Test fun theCanvasScrollsSidewaysAndLaterBoxesAreReachable() {
        show()
        rule.onNodeWithTag("board-graph-canvas").performTouchInput { swipeLeft() }
        rule.onNodeWithTag("board-graph-node-hd2217-retro").performScrollTo().assertIsDisplayed()
    }

    @Test fun phoneCanvasScrollsHorizontally() {
        show()
        val axis = rule.onNodeWithTag("board-graph-canvas").fetchSemanticsNode().config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        assertTrue(axis != null && axis.maxValue.invoke() > 1f)
    }

    @Test @Config(qualifiers = "w2600dp-h700dp") fun wideCanvasShowsTheLastColumn() {
        show()
        rule.onNodeWithTag("board-graph-node-hd2217-retro").assertIsDisplayed()
    }
}
