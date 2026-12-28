package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (card hd2220-muse-phantom-draft). An agent that folds a paste draws only a label ("[Pasted Content 1341
 * chars]"). The label is not the text: the app must never save, clear, retype or show it as if it were the message.
 * The Muse captures are from a throwaway Muse Code 1.5.0 tab: a real bracketed paste (bold, grey 138,144,152) and the
 * same words typed as text (ordinary 204,211,219, no bold).
 */
class PasteLabelDraft2220Test {
    /** Each agent's own label, as its box draws it. */
    private val labels = mapOf(
        "muse" to "[Pasted Content 1341 chars]",
        "codex" to "[Pasted Content 2210 chars]",
        "claude" to "[Pasted text #1 +12 lines]",
        "claude-short" to "[Pasted text #2]",
        "claude-image" to "[Image #1]",
        "agy" to "[Pasted text #3 900 chars]",
        "pi" to "[paste #1 +4 lines]",
        "pi-chars" to "[paste #1 1341 chars]",
        "pi-short" to "[paste #2]",
        "omp" to "[Pasted text #1 +4 lines]",
        "opencode" to "[Pasted ~12 lines]",
        "opencode-image" to "[Image 1]",
        "vibe" to "[Pasted 1341 characters]",
        "freehand" to "[Pasted text #1 +60 lines]",
        "grok" to "[Image #1]",
        "claude-truncated" to "[...Truncated text #1 +40 lines...]",
        "claude-one-line" to "[Pasted text #1 +1 line]",
        "claude-team" to "[✦ Team setup guide #2]",
        "claude-team-lines" to "[✦ Team setup guide #2 +3 lines]",
        "grok-path" to "[Image #1: shots/a.png]",
    )
    /** Stand-ins nobody listed: they hold a message (the safe default) but the card does not call them a label the agent drew. */
    private val unknown = mapOf("agy-unknown" to "[Screenshot #3]", "muse-unknown" to "[Voice note 2048 bytes]")
    private val allLabels = labels + unknown

    private class Port(var text: String?) : DraftStash.Port {
        val keys = mutableListOf<String>()
        val typed = mutableListOf<String>()
        var saved: String? = null
        override suspend fun keys(keys: List<String>): Boolean { this.keys += keys; text = ""; return true }
        override suspend fun type(text: String): Boolean { typed += text; this.text = text; return true }
        override suspend fun text(): String? = text
        override suspend fun pause(ms: Long) {}
        override suspend fun save(text: String): String? { saved = text; return "stash-key" }
    }

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/fixtures/hd2220-muse-paste-label/$name")).readText()

    @Test fun everyAgentsLabelIsALabelAndOrdinaryTextIsNot() {
        for ((name, label) in labels) {
            assertTrue("$name label only", isPasteLabelOnly(label))
            assertTrue("$name label inside text", hasPasteLabel("please read $label first"))
            assertFalse("$name mixed text is not label only", isPasteLabelOnly("please read $label first"))
        }
        assertTrue(isPasteLabelOnly("[Pasted text #1 +3 lines] [Pasted text #2 +4 lines]"))
        for (plain in listOf("alpha beta gamma", "[todo] fix", "Pasted Content 12 chars", "[Pasted", "[Image]", "[Pasted]", "[paste]",
            "[paste bin]", "[Pasted notes] here", "see [1] and [2]", "[Image attached]", "[v2]", "[a1]", "[see 3]", "[PR #12]",
            "[todo] fix 3 lines", "[x] done")) {
            assertFalse(plain, hasPasteLabel(plain))
            assertFalse(plain, isPasteLabelOnly(plain))
        }
    }

    @Test fun aLabelDraftIsNeverSavedClearedOrTypedBack() = runBlocking {
        for ((name, label) in allLabels) {
            val agent = name.substringBefore('-')
            val port = Port(label)
            var sent = 0
            val outcome = DraftStash.stashAround(agent, ComposerDraft(label, bounded = true), DraftStash.STABLE_MS, port) { sent++ }
            assertEquals("$name outcome", DraftStash.Outcome.Failed(null), outcome)
            assertEquals("$name nothing saved", null, port.saved)
            assertTrue("$name no key pressed", port.keys.isEmpty())
            assertTrue("$name nothing typed", port.typed.isEmpty())
            assertEquals("$name not sent", 0, sent)
        }
    }

    @Test fun aLabelBesideTypedWordsIsNeverStashedEither() = runBlocking {
        val text = "see this [Pasted Content 900 chars] please"
        val port = Port(text)
        val outcome = DraftStash.stashAround("muse", ComposerDraft(text, bounded = true), DraftStash.STABLE_MS, port) { }
        assertEquals(DraftStash.Outcome.Failed(null), outcome)
        assertEquals(null, port.saved)
        assertTrue(port.keys.isEmpty() && port.typed.isEmpty())
    }

    @Test fun anOrdinaryDraftStillStashesAroundTheSend() = runBlocking {
        val port = Port("alpha beta gamma")
        val outcome = DraftStash.stashAround("muse", ComposerDraft("alpha beta gamma", bounded = true), DraftStash.STABLE_MS, port) { }
        assertTrue(outcome.toString(), outcome is DraftStash.Outcome.Sent)
    }

    @Test fun aRealMusePasteIsNotCalledLiteralAndATypedLabelIs() {
        val real = paneDraftOf(capture("real-paste.ansi"), "muse")
        assertEquals("[Pasted Content 1400 chars]", real?.text)
        assertFalse("real fold is not a literal label", real!!.literalLabel)
        val typed = paneDraftOf(capture("typed-label.ansi"), "muse")
        assertEquals("[Pasted Content 1400 chars]", typed?.text)
        assertTrue("typed words are named as typed", typed!!.literalLabel)
    }

    @Test fun otherAgentsAreNeverCalledLiteralAndAPlainScreenIsNotGuessed() {
        val typed = capture("typed-label.ansi")
        assertFalse(museLiteralLabel(typed, "claude", ComposerDraft("[Pasted Content 1400 chars]", true)))
        assertFalse(museLiteralLabel(typed.replace(Regex("\u001B\\[[0-9;]*m"), ""), "muse", ComposerDraft("[Pasted Content 1400 chars]", true)))
        assertFalse(museLiteralLabel(typed, "muse", ComposerDraft("hello", true)))
    }

    // ---- Literal or real: only the composer's own rows, only the known plain style (coordinator review, 2026-12-18) ----

    private val e = "\u001B"
    private val rule = "─".repeat(40)
    private val lead = "$e[0m$e[38;2;90;160;255m❯ $e[0m"
    private fun label(sgr: String, n: Int = 1400) = "$e[0m$e[${sgr}m[Pasted Content $n chars]$e[0m"
    private val real = label("1m$e[38;2;138;144;152")
    private val plain = label("38;2;204;211;219")

    /** A Muse screen: [above] is a transcript row, [box] the composer row's text after its prompt glyph. */
    private fun museScreen(above: String, box: String) =
        listOf("● quoted: $above", "", rule, lead + box, rule, "  muse-spark-1.3 · medium").joinToString("\n")

    private fun literal(screen: String) = paneDraftOf(screen, "muse")?.literalLabel

    @Test fun onlyTheComposerRowsDecideNotTheSameLabelInTheTranscript() {
        assertEquals("typed label above a real paste in the box", false, literal(museScreen(plain, real)))
        assertEquals("real label above a typed label in the box", true, literal(museScreen(real, plain)))
    }

    @Test fun anyStyleOtherThanTheKnownPlainOneIsUnknownNotLiteral() {
        assertEquals("another color", false, literal(museScreen("x", label("38;2;10;20;30"))))
        assertEquals("a paste with combined codes", false, literal(museScreen("x", label("1;38;2;138;144;152"))))
        assertEquals("plain color but bold", false, literal(museScreen("x", label("1;38;2;204;211;219"))))
        assertEquals("plain color but faint", false, literal(museScreen("x", label("2;38;2;204;211;219"))))
        assertEquals("no color at all", false, literal(museScreen("x", "[Pasted Content 1400 chars]")))
        assertEquals("the known plain style in combined codes", true, literal(museScreen("x", label("0;38;2;204;211;219"))))
    }

    @Test fun withTwoLabelsOneRealTheDraftIsNotLiteral() {
        assertEquals(false, literal(museScreen("x", plain + " " + real)))
        assertEquals(false, literal(museScreen("x", real + " " + plain)))
        assertEquals(true, literal(museScreen("x", plain + " " + label("38;2;204;211;219", 20))))
    }

    // ---- Review of d32809ed4 (2026-12-18) -------------------------------------------------------

    /** Every way an agent can break a row inside [label]: at each space (the space ends the row or starts the next) and inside words. */
    private fun wraps(label: String): List<String> = (1 until label.length).filter { label[it - 1] != ' ' }.flatMap { cut ->
        val head = label.substring(0, cut).trimEnd()
        val tail = label.substring(cut).trimStart()
        listOf("$head\n$tail", "$head\n  $tail")
    }

    @Test fun aLabelWrappedOverTwoRowsIsStillALabelAndIsNeverStashed() = runBlocking {
        for ((name, label) in allLabels) for (wrapped in wraps(label)) {
            val text = "compare this with $wrapped"
            assertTrue("$name: $text", hasPasteLabel(text))
            val port = Port(text)
            val outcome = DraftStash.stashAround(name.substringBefore('-'), ComposerDraft(text, bounded = true), DraftStash.STABLE_MS, port) { }
            assertEquals("$name: $text", DraftStash.Outcome.Failed(null), outcome)
            assertEquals("$name: nothing saved", null, port.saved)
            assertTrue("$name: no key, nothing typed", port.keys.isEmpty() && port.typed.isEmpty())
        }
    }

    @Test fun aWrappedLabelAloneIsLabelOnly() {
        for ((name, label) in labels) for (wrapped in wraps(label)) assertTrue("$name: $wrapped", isPasteLabelOnly(wrapped))
    }

    @Test fun aWrappedLabelIsNeverCalledLiteral() {
        val a = "$e[0m$e[38;2;204;211;219m[Pasted Content$e[0m"
        val b = "$e[0m$e[38;2;204;211;219m1341 chars]$e[0m"
        val screen = listOf("x", "", rule, lead + a, "  " + b, rule, "  muse-spark-1.3 · medium").joinToString("\n")
        assertEquals("[Pasted Content\n1341 chars]", paneDraftOf(screen, "muse")?.text)
        assertEquals(false, literal(screen))
    }

    @Test fun theLiteralVerdictNeedsTheBoxsOwnPromptRow() {
        val plainLabel = "$e[0m$e[38;2;204;211;219m[Pasted Content 1400 chars]$e[0m"
        val noPrompt = listOf("x", "", rule, "  $plainLabel", rule, "  footer").joinToString("\n")
        assertFalse(museLiteralLabel(noPrompt, "muse", ComposerDraft("[Pasted Content 1400 chars]", true)))
        assertTrue(museLiteralLabel(museScreen("x", plain), "muse", ComposerDraft("[Pasted Content 1400 chars]", true)))
    }

    @Test fun punctuationBeforeTheCountCommasAndThreeLetterWordsAreLabelsToo() {
        for (label in listOf("[Pasted: 12 lines]", "[Pasted Text: 5 lines]", "[Pasted +12 lines]", "[Pasted Content 1,341 chars]", "[PDF #1]")) {
            assertTrue(label, hasPasteLabel("see $label"))
            assertTrue(label, hasPasteLabel(label))
        }
    }

    @Test fun anUnlistedStandInHoldsAMessageButIsNotCalledALabelTheAgentDrew() {
        for ((name, label) in unknown) {
            assertTrue(name, hasPasteLabel(label))
            assertFalse(name, isPasteLabelOnly(label))
        }
    }

    @Test fun wordsTheUserTypedAreNeverCalledALabelTheAgentDrew() {
        // The safe default holds the message, but the card must not say "the agent shows only a label" about typed words.
        for (typed in listOf("[Issue #12]", "[card #4]", "[the first 20 lines]")) {
            assertTrue(typed, hasPasteLabel(typed))
            assertFalse(typed, isPasteLabelOnly(typed))
        }
    }
}
