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
    )

    private class Port(var text: String?) : DraftStash.Port {
        val keys = mutableListOf<String>()
        val typed = mutableListOf<String>()
        var saved: String? = null
        override suspend fun keys(keys: List<String>): Boolean { this.keys += keys; text = ""; return true }
        override suspend fun type(text: String): Boolean { typed += text; this.text = text; return true }
        override suspend fun text(): String? = text
        override suspend fun pause(ms: Long) {}
        override fun save(text: String): String? { saved = text; return "stash-key" }
    }

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/fixtures/hd2220-muse-paste-label/$name")).readText()

    @Test fun everyAgentsLabelIsALabelAndOrdinaryTextIsNot() {
        for ((name, label) in labels) {
            assertTrue("$name label only", isPasteLabelOnly(label))
            assertTrue("$name label inside text", hasPasteLabel("please read $label first"))
            assertFalse("$name mixed text is not label only", isPasteLabelOnly("please read $label first"))
        }
        assertTrue(isPasteLabelOnly("[Pasted text #1 +3 lines] [Pasted text #2 +4 lines]"))
        for (plain in listOf("alpha beta gamma", "[todo] fix", "Pasted Content 12 chars", "[Pasted")) {
            assertFalse(plain, hasPasteLabel(plain))
            assertFalse(plain, isPasteLabelOnly(plain))
        }
    }

    @Test fun aLabelDraftIsNeverSavedClearedOrTypedBack() = runBlocking {
        for ((name, label) in labels) {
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
}
