package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.1: "Done when" criteria, the message to the checking agent, and what its answer is taken to say. */
class Challenge231Test {
    private val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", terminalId = "t1", scrollOffset = 0)
    private val three = listOf("Tests pass", "The README says how", "No new files").map { Criterion(it, 100) }
    private fun verdicts(reply: String) = Challenges.read("abc", three, "CHECK abc\n$reply")?.map { it.verdict }

    @Test fun criteriaAreReadFromTheMessage() {
        assertEquals(listOf("Tests pass", "No new files"), DoneWhenText.of("Fix it\n\nDone when:\n1. Tests pass\n- No new files\n\nThanks"))
        assertEquals(listOf("tests pass"), DoneWhenText.of("Fix it\ndone when: tests pass"))
        assertEquals(emptyList<String>(), DoneWhenText.of("Tell me when it is done. We are done when: no"))
        assertEquals(emptyList<String>(), DoneWhenText.of("Done when:\n\nnothing"))
    }

    @Test fun writingThemChangesOnlyTheirPart() {
        val once = DoneWhenText.put("Fix it", listOf("A", " ", "B"))
        assertEquals("Fix it\n\nDone when:\n1. A\n2. B", once)
        assertEquals("Fix it\n\nDone when:\n1. C", DoneWhenText.put(once, listOf("C")))
        assertEquals("Fix it", DoneWhenText.put(once, emptyList()))
        assertEquals("Fix it", DoneWhenText.put("Fix it", emptyList()))
        assertEquals("Done when:\n1. A", DoneWhenText.put("", listOf("A")))
    }

    @Test fun whatChangesLaterIsMarkedAndWhatWasSentStays() {
        val sent = DoneWhen.sent("Fix it\n\nDone when:\n1. A\n2. B", pane, 100, during = false)!!
        assertEquals("Fix it", sent.about)
        val later = sent.edited(listOf("A", "B, really"), 200)
        assertEquals(listOf(Criterion("A", 100), Criterion("B", 100, gone = 200), Criterion("B, really", 200, late = true)), later.criteria)
        assertEquals(listOf("A", "B, really"), later.live.map { it.text })
        // Taken out again: the time it was first taken out stays, and a late one that was never used just goes.
        assertEquals(listOf(Criterion("A", 100), Criterion("B", 100, gone = 200)), later.edited(listOf("A"), 300).criteria)
        assertEquals(later.criteria, later.edited(listOf("A", "B, really"), 300).criteria)
        assertTrue(DoneWhen.late(listOf("X"), pane, 5).criteria.single().late)
        assertNull(DoneWhen.sent("Fix it", pane, 1, during = false))
    }

    @Test fun theyBelongToTheAgentAndSessionTheyWentTo() {
        val d = DoneWhen.sent("Done when: A", pane, 1, during = false)!!
        assertTrue(d.isFor(pane))
        assertFalse(d.isFor(pane.copy(agent = "codex")))
        assertFalse(d.isFor(pane.copy(terminalId = "t2")))
    }

    @Test fun theBookKeepsTheLastOnesAndSurvivesARestart() {
        val saved = HashMap<String, String?>()
        val book = DoneWhenBook(saved::get) { k, v -> saved[k] = v }
        val all = (1L..12L).map { DoneWhen.sent("Do $it\nDone when: A", pane, it, during = it == 12L)!! }
        all.forEach { book.put("s|p1", it) }
        val asked = all.last().edited(listOf("B"), 50).copy(challenge = Challenge("abc", "p2", "codex", "Codex", null, 60, three, "CHECK abc"))
        book.put("s|p1", asked)
        val again = DoneWhenBook(saved::get) { _, _ -> }
        assertEquals(all.takeLast(10).dropLast(1) + asked, again.of("s|p1"))
        assertEquals(emptyList<DoneWhen>(), DoneWhenBook({ "broken" }) { _, _ -> }.of("s|p1"))
    }

    @Test fun theMessageHoldsEverythingTheCheckerNeeds() {
        val key = "sk-" + "a1B2".repeat(10)
        val text = Challenges.message("abc", listOf(Criterion("Tests pass with $key", 1), Criterion("Late one", 2, late = true)),
            WorkFacts("/work", listOf("abc123"), false, listOf("a.kt", "b.kt"), true))
        for (part in listOf("Folder: /work\n", ": abc123\n", "a.kt, b.kt and more", "1. Tests pass with ", "2. Late one (written after the work began)",
            "Change nothing", "run the tests", "is not evidence", "\nCHECK abc\n1. <met, not met or can't tell>: <evidence>\n2. <met")) assertTrue("$part in $text", part in text)
        assertFalse(text, key in text)
        val none = Challenges.message("abc", three, WorkFacts("/work", null, false, null, false))
        assertTrue(none, ": not known\nFiles changed and not committed: not known\n" in none)
        // Its own copy of the form is not an answer, and its criteria are not new ones.
        assertNull(Challenges.read("abc", three, none))
        assertEquals(emptyList<String>(), DoneWhenText.of(none))
    }

    @Test fun anAnswerInTheFormIsReadForEachPoint() {
        val said = Challenges.read("abc", three, "Here it is.\n\n**CHECK abc**\n1. **Met**: ran pytest\n   5 passed\n2. **not met:** README has no such part\n3. Can’t tell: no Git")!!
        assertEquals(listOf(ChallengeVerdict.MET, ChallengeVerdict.NOT_MET, ChallengeVerdict.CANT_TELL), said.map { it.verdict })
        assertEquals("ran pytest\n   5 passed", said[0].evidence)
        assertEquals("1 met, 1 not met, 1 can't tell", Challenges.counts(said))
    }

    @Test fun whatIsUnclearIsNeverMet() {
        val rest = "\n2. met: x\n3. met: x"
        for (first in listOf("1. Met, except the last test: x", "1. metal: x", "1. mostly met: x", "1. met:", "1. met", "1. met: <evidence>", "1. met: -", "1. met: a\n1. not met: b", "1. yes: x"))
            assertEquals(first, listOf(ChallengeVerdict.UNCLEAR, ChallengeVerdict.MET, ChallengeVerdict.MET), verdicts(first + rest))
        assertEquals(listOf(ChallengeVerdict.MET, ChallengeVerdict.NONE, ChallengeVerdict.NONE), verdicts("1. met: x"))
        assertNull(verdicts("All three are met."))
        assertNull(verdicts(""))
        assertNull("another check's answer", Challenges.read("other", three, "CHECK abc\n1. met: x"))
    }

    @Test fun theReplyIsTheOneToThisCheck() {
        val c = Challenge("abc", "p2", "codex", "Codex", null, 1, three)
        val ask = UserItem("u", "Please check\nCHECK abc")
        val answer = TextItem("b", "CHECK abc\n1. not met: x")
        assertNull(Challenges.reply(c, listOf(TextItem("o", "old")), over = true))
        assertNull(Challenges.reply(c, listOf(TextItem("o", "old"), ask), over = true))
        assertNull("it is still at it", Challenges.reply(c, listOf(ask, TextItem("a", "Looking")), over = false))
        assertEquals("Looks fine", Challenges.reply(c, listOf(ask, TextItem("a", "Looks fine")), over = true))
        assertEquals(answer.text, Challenges.reply(c, listOf(ask, TextItem("a", "Looking"), answer, UserItem("v", "Next"), TextItem("d", "Sure")), over = true))
        assertEquals("sent as a file", answer.text, Challenges.reply(c, listOf(UserItem("u", "Read the file"), answer), over = true))
    }

    @Test fun onlyWhatIsNotMetGoesBack() {
        val said = Challenges.read("abc", three.dropLast(1) + Criterion("Late", 9, late = true), "CHECK abc\n1. met: x\n2. not met: line 3\nof README\n3. not met: y")!!
        assertEquals("Another agent (Codex) checked your work and says that these points are not met. It can be wrong, so look at each one yourself before you change anything." +
            "\n\n1. The README says how\n> line 3\n> of README\n\n2. Late (new: you were not given this one before)\n> y", Challenges.back("Codex", said))
        assertNull(Challenges.back("Codex", said.take(1)))
    }
}
