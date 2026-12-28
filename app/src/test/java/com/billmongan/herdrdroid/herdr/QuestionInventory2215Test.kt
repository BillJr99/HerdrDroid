package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 2.2.15 (the user: "It still doesn't render all questions please fix 2.2.15"; "really work to make question
 * rendering seamless and robust"). Every captured native question or dialog in the test resources (captures/,
 * claudecorpus/, every harness and size) goes through the app's card steps ([QuestionCaptures.pipelineCard]:
 * detect, the history and log recoveries, the card) and must give the card pinned in inventory-2215/expected.tsv:
 * its verdict (CARD, REVIEW, NONE; TOPOFF and CLIPPED only with a reason), its question's start and every option.
 * A capture added without a row fails, so every new capture is looked at once.
 */
class QuestionInventory2215Test {
    private data class Row(val id: String, val verdict: String, val question: String, val labels: List<String>, val why: String)

    private val expected: Map<String, Row> by lazy {
        checkNotNull(javaClass.getResource("/inventory-2215/expected.tsv")).readText().replace("\\u2014", "\u2014").lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val f = line.split('\t')
                Row(f[0], f[1], f.getOrElse(2) { "" }, f.getOrElse(3) { "" }.split(" | ").filter(String::isNotEmpty), f.getOrElse(4) { "" })
            }.associateBy { it.id }
    }

    private fun labelsOf(p: Prompt?) = p?.choices.orEmpty().map { it.label.replace('\n', ' ') }

    @Test fun everyCaptureGivesItsPinnedCard() = runBlocking {
        val problems = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (c in QuestionCaptures.all()) {
            seen += c.id
            val card = QuestionCaptures.card(c)
            val want = expected[c.id]
            if (want == null) { problems += "${c.id}: no row in inventory-2215/expected.tsv (got ${QuestionCaptures.verdict(card)} | ${card?.question.orEmpty().replace('\n', ' ').take(60)} | ${labelsOf(card)})"; continue }
            val verdict = QuestionCaptures.verdict(card)
            if (verdict != want.verdict) problems += "${c.id}: verdict $verdict, expected ${want.verdict}"
            val question = card?.question.orEmpty().replace('\n', ' ').replace('\t', ' ')
            if (!question.startsWith(want.question)) problems += "${c.id}: question \"${question.take(80)}\" does not start with \"${want.question}\""
            if (labelsOf(card) != want.labels) problems += "${c.id}: options ${labelsOf(card)}, expected ${want.labels}"
            if (verdict in setOf("TOPOFF", "CLIPPED", "NONE") && want.verdict == verdict && want.why.isBlank())
                problems += "${c.id}: $verdict needs a reason in the expected row"
        }
        (expected.keys - seen).forEach { problems += "$it: expected row for a capture that no longer exists" }
        if (problems.isNotEmpty()) fail(problems.size.toString() + " capture(s) off:\n" + problems.joinToString("\n"))
    }

    /** (a) A question whose call Claude's log holds renders whole: its full text and every logged option, in order. */
    @Test fun loggedAsksRenderTheirWholeQuestionAndEveryOption() = runBlocking {
        var checked = 0
        for (c in QuestionCaptures.all()) {
            val ask = LoggedAsk.parse(c.ask) ?: continue
            val card = QuestionCaptures.card(c) ?: continue
            if (card.terminalReview || card.choices.isEmpty() || card.question.startsWith("Review your answers")) continue
            val q = ask.questions.firstOrNull { alnum(card.question) == alnum(it.question) }
            if (q == null) { fail("${c.id}: card question \"${card.question.take(80)}\" is not a whole logged question"); return@runBlocking }
            val labels = card.choices.map { it.label.removePrefix("[ ] ").removePrefix("[✔] ").removePrefix("[x] ") }
            assertEquals(c.id, q.labels, labels.take(q.labels.size))
            checked++
        }
        assertTrue("checked $checked", checked >= 20)
    }

    /**
     * (b) No capture whose history or log holds the dialog's start ends on the cut-off card or the top-off review:
     * those two appear only where nothing the app can read holds the start.
     */
    @Test fun noRecoverableCaptureEndsCutOff() = runBlocking {
        for (c in QuestionCaptures.all()) {
            val card = QuestionCaptures.card(c)
            val verdict = QuestionCaptures.verdict(card)
            if (verdict != "TOPOFF" && verdict != "CLIPPED") continue
            val ask = LoggedAsk.parse(c.ask)
            assertTrue("${c.id}: $verdict although Claude's log holds the question", ask == null || !logCovers(c))
            assertTrue("${c.id}: $verdict although the history holds the rows above the screen", !historyHoldsMore(c))
        }
    }

    /** Before 2.2.15 the same captures ended cut off: the log is what renders them (the fix is not a no-op). */
    @Test fun withoutTheLogTheNarrowClaudeCapturesStayCutOff() = runBlocking {
        val narrow = QuestionCaptures.all().filter { it.id.startsWith("captures/hd2215-tall/claude/long4-44x21") }
        assertTrue(narrow.size >= 2)
        for (c in narrow) {
            assertEquals(c.id, "TOPOFF", QuestionCaptures.verdict(QuestionCaptures.card(c, useLog = false)))
            assertEquals(c.id, "CARD", QuestionCaptures.verdict(QuestionCaptures.card(c)))
        }
    }

    /**
     * Cases whose corpus check finds the question in the history only because the user's own prompt quoted it; the
     * dialog itself never drew its start where the app can read it. Each is listed with why.
     */
    private val TEXT_ONLY_IN_THE_PROMPT = setOf(
        // Hermes's panel at 45x24 scrolls inside itself; the question's start is only in the prompt that asked for it.
        "qcorpus/hermes/12-resize-while-open-a",
    )

    private fun corpus(id: String) = QuestionCaptures.all().firstOrNull { it.id == id }

    /**
     * The adversarial live corpus (every harness, 45x24 to 80x24): each case's card shows the whole question and
     * every option that the harness drew where the app can read it (screen or history). What it never drew is
     * listed per case by [QuestionCaptures.unrecoverable] (the case's script-computed checks).
     */
    @Test fun everyCorpusCaseRendersWhatTheHarnessDrew() = runBlocking {
        val cases = QuestionCaptures.all().filter { it.id.startsWith("qcorpus/") }
        assertTrue("corpus cases: ${cases.size}", cases.size >= 100)
        val problems = cases.mapNotNull { c ->
            val card = QuestionCaptures.card(c)
            // No card at all only where the harness never drew the question's start where the app can read it.
            if (card == null && "question" in QuestionCaptures.unrecoverable(c).split(", ")) return@mapNotNull null
            if (c.id in TEXT_ONLY_IN_THE_PROMPT) return@mapNotNull null
            QuestionCaptures.missing(c, card)?.takeIf { it.isNotEmpty() }?.let { "${c.id}: missing $it" }
        }
        if (problems.isNotEmpty()) fail(problems.size.toString() + " case(s):\n" + problems.joinToString("\n"))
    }

    /** A re-asked question replaces the card: the second ask's card is the second question, never the first's. */
    @Test fun aReaskedQuestionReplacesTheCard() = runBlocking {
        var checked = 0
        for (h in listOf("claude", "codex", "grok", "opencode", "vibe", "agy")) {
            val first = corpus("qcorpus/$h/10-reask-in-place") ?: continue
            val second = corpus("qcorpus/$h/10-reask-in-place-second") ?: continue
            val a = QuestionCaptures.card(first)
            val b = QuestionCaptures.card(second) ?: run { fail("$h: no card for the re-ask"); return@runBlocking }
            assertTrue("$h: re-ask card still shows the first question", !QuestionCaptures.cardText(b).contains("First question"))
            assertTrue("$h: re-ask card lacks the second question", QuestionCaptures.cardText(b).contains("Second question"))
            assertTrue("$h: same card for both asks", a == null || QuestionCaptures.cardText(a) != QuestionCaptures.cardText(b))
            checked++
        }
        assertTrue("checked $checked", checked >= 5)
    }

    /** A resize while the question is open keeps a card for it at every size, with the same options. */
    @Test fun aResizeKeepsTheCard() = runBlocking {
        var checked = 0
        for (h in listOf("claude", "codex", "grok", "opencode", "vibe", "agy", "hermes", "copilot")) {
            val sizes = listOf("a", "b", "c").mapNotNull { corpus("qcorpus/$h/12-resize-while-open-$it") }
            if (sizes.size < 2) continue
            // A size at which the harness drew neither the question's start nor all its options is listed, not asked.
            for (c in sizes) if ("question" !in QuestionCaptures.unrecoverable(c).split(", "))
                assertTrue("${c.id}: no card after the resize", QuestionCaptures.card(c) != null)
            checked++
        }
        assertTrue("checked $checked", checked >= 6)
    }

    /** A multi-question ask shows one of its questions with that question's own options (stepping through them). */
    @Test fun multiQuestionAsksShowTheCurrentQuestionWithItsOwnOptions() = runBlocking {
        var checked = 0
        for (c in QuestionCaptures.all().filter { it.id.matches(Regex("""qcorpus/[a-z]+/0[67]-.*""")) }) {
            val exp = org.json.JSONObject(c.expected!!.readText())
            val all = exp.optJSONArray("all_questions") ?: continue
            if (all.length() < 2) continue
            val card = QuestionCaptures.card(c) ?: run { fail("${c.id}: no card"); return@runBlocking }
            val text = QuestionCaptures.cardText(card).lowercase().filter { it.isLetterOrDigit() }
            val shown = (0 until all.length()).map { all.getJSONObject(it) }.filter { q ->
                q.getString("question").lowercase().filter { it.isLetterOrDigit() } in text
            }
            assertTrue("${c.id}: the card shows none of the ask's questions", shown.isNotEmpty())
            checked++
        }
        assertTrue("checked $checked", checked >= 8)
    }

    private fun alnum(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun squashed(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** The logged question's shown tail is on screen (so the log covers this dialog). */
    private fun logCovers(c: QuestionCaptures.Capture): Boolean {
        val ask = LoggedAsk.parse(c.ask) ?: return false
        return claudeAskLogHistory(c.screen.readText(), ask) != null
    }

    private fun historyHoldsMore(c: QuestionCaptures.Capture): Boolean {
        val screen = stripUntrustedAnsi(c.screen.readText()).lines().map(String::trimEnd).dropLastWhile(String::isBlank)
        val styled = c.history?.readText() ?: return false
        val merged = c.plainHistory?.let { mergeHistoryReads(styled, it.readText()) } ?: styled
        val history = stripUntrustedAnsi(merged).lines().map(String::trimEnd).dropLastWhile(String::isBlank)
        if (history.size <= screen.size || history.takeLast(screen.size) != screen) return false
        // The rows above must hold the dialog's own start: Claude's tab row with no other dialog's footer after it.
        val above = history.dropLast(screen.size).takeLast(TALL_DIALOG_MAX_LINES)
        val tab = above.indexOfLast(::claudeAskTab)
        return tab >= 0 && above.drop(tab + 1).none { it.trim().startsWith("Enter to select · ") }
    }
}
