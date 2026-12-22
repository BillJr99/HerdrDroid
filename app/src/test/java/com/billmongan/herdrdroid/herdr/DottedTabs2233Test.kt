package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33 (reported on 2.2.31: "a question card not render and fall back to terminal mode"): Claude Code 2.1.354's menu
 * with a full stop in two tab titles. The row shapes and styles are those of the reported screen; every word is invented.
 */
class DottedTabs2233Test {
    private val drawn = checkNotNull(javaClass.getResource("/captures/hd2233-ask/dotted-tabs-94.ansi")).readText()

    private fun state(raw: String): Pair<Prompt?, QuestionState> {
        val text = sanitizeStyledLivePaneText(raw)
        val card = detectPrompt(text, true, "claude", "2.1.354")
        val read = card?.let { questionRead(text, it, "claude", "2.1.354", true) }
        val confirm = QuestionConfirm()
        val reads = QuestionReads()
        var state = QuestionState.READING
        var n = 0
        while (state == QuestionState.READING && n++ < 48)
            state = reads.onRead("m", text, "claude", card, confirm.decide("m", read).shows == CardShows.CARD, waits = true)
        return card to state
    }

    @Test fun theReportedMenuIsACard() {
        val (card, state) = state(drawn)
        println("DOTTED titles with a full stop: ${card?.choices?.map { it.label }} review=${card?.terminalReview} unread=${card?.unreadQuestion} $state bar=${plainAskBar(stripAnsi(drawn).lines().first { "✔" in it })}")
        val (other, otherState) = state(drawn.replace("1.4 sound", "One sound").replace("1.5 path", "Two path"))
        println("DOTTED titles without one: ${other?.choices?.map { it.label }} review=${other?.terminalReview} $otherState")
        assertEquals(QuestionState.READ, state)
        assertTrue(ChatFallback.confident(card))
        assertEquals(listOf("Page on can trip sheet (Recommended)", "Table wide it collection", "Keep test each", "Type something else"), card!!.choices.map { it.label })
        assertEquals(listOf("1.4 sound", "1.5 path", "Plan keep", "Map small", "Submit"), card.parts!!.tabs.map { it.title })
        assertEquals("Map small", card.parts!!.tabs.single { it.current }.title)
        assertTrue(card.question, card.question.replace(Regex("\\s+"), " ").let { it.startsWith("Test each green one") && it.endsWith("harbor 9.9 weather?") })
    }

    /** A slow link brings the menu in parts, each for many reads. The keys may come up meanwhile; the card still follows. */
    @Test fun aMenuThatArrivesLateStillBecomesACard() {
        val rows = drawn.trimEnd('\n').lines()
        val confirm = QuestionConfirm()
        val reads = QuestionReads()
        fun read(raw: String): QuestionState {
            val text = sanitizeStyledLivePaneText(raw)
            val card = detectPrompt(text, true, "claude", "2.1.354")
            val shows = confirm.decide("m", card?.let { questionRead(text, it, "claude", "2.1.354", true) }).shows
            return reads.onRead("m", text, "claude", card, shows == CardShows.CARD, waits = true)
        }
        for (part in listOf(rows.size / 3, rows.size / 2, rows.size - 2)) repeat(20) {
            val state = read(rows.take(part).joinToString("\n"))
            assertTrue("$part rows: $state", state != QuestionState.NONE)
        }
        val whole = (1..3).map { read(drawn) }
        assertEquals("$whole", QuestionState.READ, whole.last())
    }

    /** The same menu in a narrower pane, in a shorter one and with rows under it: its card when all of it shows, else the keys. */
    @Test fun atOtherSizesItIsACardOrTheKeys() {
        val raw = drawn.trimEnd('\n')
        val menu = raw.lines().let { rows -> rows.drop(rows.indexOfLast { "Ask  1.4" in stripAnsi(it) } - 1) }.joinToString("\n")
        val bad = mutableListOf<String>()
        // The redraw splits a title at 40 columns, which Claude does not, so only its options are checked there.
        fun see(name: String, screen: String, whole: Boolean) {
            val (card, state) = state(screen)
            println("DOTTED $name: $state ${card?.choices?.size} options, tabs ${card?.shownParts()?.tabs?.map { it.title }}")
            val ok = if (whole) state == QuestionState.READ && card?.choices?.size == 4 && ("width 40" in name || card.shownParts().tabs.size == 5)
                else state == QuestionState.READ || state == QuestionState.FAILED
            if (!ok) bad += "$name $state"
        }
        for (w in listOf(40, 60, 80, 94)) {
            val s = ScreenVariants.atWidth(menu, w)
            see("width $w", s, whole = true)
            see("width $w with a notice", s + "\n" + "  ✔ Update installed · restart to apply".take(w), whole = true)
            see("width $w with agents", s + "\n  ● main\n  ◯ general-purpose  Checking    2m 4s", whole = true)
            val rows = s.lines()
            for (cut in listOf(1, 2, 3, 5, 8)) see("width $w top $cut off",
                (rows.drop(cut).dropLast(2) + " ↑ $cut more line${if (cut > 1) "s" else ""}" + rows.takeLast(1)).joinToString("\n"), whole = false)
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
}
