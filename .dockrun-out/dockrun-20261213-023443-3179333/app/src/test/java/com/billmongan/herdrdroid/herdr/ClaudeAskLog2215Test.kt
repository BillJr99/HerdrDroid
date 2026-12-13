package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

/**
 * 2.2.15: a tall Claude question (Claude Code 2.1.336, 44x21, "↑ 22 more lines", no history above the screen)
 * completed from the AskUserQuestion call in Claude's log, and every way the log must be refused.
 */
class ClaudeAskLog2215Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val screen by lazy { res("/captures/hd2215-tall/claude/long4-44x21.visible.ansi") }
    private val askJson by lazy { res("/asklog/tall-long4.json") }
    private val ask by lazy { checkNotNull(LoggedAsk.parse(askJson)) }

    private fun complete(a: LoggedAsk?, history: String? = screen) = runBlocking {
        completeTallDialogStyled(screen, blocked = true, version = null, ask = a) { history }
    }

    private fun mutate(edit: (JSONObject) -> Unit): LoggedAsk = JSONObject(askJson).also(edit).toString().let { checkNotNull(LoggedAsk.parse(it)) }

    @Test fun theLogCompletesTheQuestionWithEveryOptionAndTheLiveFocus() {
        assertTrue(detectPrompt(sanitizeStyledLivePaneText(screen), true, "claude")!!.topOffScreen)
        val rebuilt = assertNotNullAnd(complete(ask))
        assertTrue(isVerifiedTallAsk(rebuilt.plain))
        val card = detectPrompt(rebuilt.styled ?: rebuilt.plain, true, "claude")!!
        assertFalse(card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
        assertEquals(ask.questions[0].question.replace(Regex("\\s+"), " "), card.question.replace(Regex("\\s+"), " "))
        assertEquals(ask.questions[0].labels, card.choices.take(4).map { it.label })
        // The keys still come from the live rows: option 1 is the focused row on screen.
        assertEquals("1", card.selected)
    }

    @Test fun noLogNoCompletion() = assertNull(complete(null))

    @Test fun aFailedHistoryReadIsNeverReplacedByTheLog() = assertNull(complete(ask, history = null))

    /**
     * This screen shows no row of the question (its top row continues option 1's description), so the shown text the
     * log must match is the options' own: a different description of option 1 is refused. (A different question
     * text is refused where the screen shows the question's tail: [aDifferentQuestionTailIsRefused].)
     */
    @Test fun aDifferentShownDescriptionIsRefused() =
        assertNull(complete(mutate { it.getJSONArray("questions").getJSONObject(0).getJSONArray("options").getJSONObject(0)
            .put("description", "Fast; the volume can grow past 40 GB, so it needs watching every day.") }))

    @Test fun aDifferentQuestionTailIsRefused() {
        val shown = res("/captures/hd2215-tall/claude/long4-50x24-initial.visible.ansi")
        assertNotNull(claudeAskLogHistory(shown, ask))
        assertNull(claudeAskLogHistory(shown, mutate { it.getJSONArray("questions").getJSONObject(0).put("question", "Which one should the nightly job use? Not this one.") }))
    }

    @Test fun aDifferentOptionLabelIsRefused() =
        assertNull(complete(mutate { it.getJSONArray("questions").getJSONObject(0).getJSONArray("options").getJSONObject(1).put("label", "Rebuild weekly") }))

    @Test fun aDifferentOptionCountIsRefused() =
        assertNull(complete(mutate { it.getJSONArray("questions").getJSONObject(0).getJSONArray("options").remove(3) }))

    @Test fun twoLoggedQuestionsThatBothFitAreRefused() {
        val twice = mutate { o ->
            val qs = o.getJSONArray("questions")
            qs.put(JSONObject(qs.getJSONObject(0).toString()).put("header", "Again"))
        }
        assertNull(claudeAskLogHistory(screen, twice))
    }

    @Test fun aScreenWithoutAnAskIsRefused() =
        assertNull(claudeAskLogHistory(res("/captures/hd2215-tall/claude/multi3-submit.visible.ansi"), ask))

    @Test fun theReadOnlyLogCardNeedsTheScreenToMatch() {
        assertNotNull(claudeAskLogReview(screen, ask))
        assertNull(claudeAskLogReview(screen, mutate {
            val q = it.getJSONArray("questions").getJSONObject(0)
            q.put("question", "Something else entirely?")
            q.getJSONArray("options").getJSONObject(0).put("label", "Other")
            q.getJSONArray("options").getJSONObject(1).put("label", "Labels")
            q.getJSONArray("options").getJSONObject(2).put("label", "Here")
            q.getJSONArray("options").getJSONObject(3).put("label", "Now")
        }))
        val review = claudeAskLogReview(screen, ask)!!
        assertTrue(review.terminalReview)
        assertTrue(review.choices.isEmpty())
    }

    @Test fun mergedHistoryKeepsTheStyledScreenAndAddsOnlyThePlainRowsAbove() {
        val styled = res("/captures/hd2215-tall/claude/long4-50x24-initial.recent.ansi")
        val plain = res("/captures/hd2215-tall/claude/long4-50x24-initial.recent.txt")
        val merged = mergeHistoryReads(styled, plain)
        assertTrue(merged.lines().size > styled.lines().size)
        assertTrue(merged.endsWith(styled.trimEnd('\n', '\r', ' ').lines().last()))
        // A plain read that does not end with the styled one is not merged.
        assertEquals(styled, mergeHistoryReads(styled, plain + "\nanother row"))
    }

    private fun <T> assertNotNullAnd(v: T?): T { assertNotNull(v); return v!! }
}
