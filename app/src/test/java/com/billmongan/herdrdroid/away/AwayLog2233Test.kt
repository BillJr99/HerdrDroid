package com.billmongan.herdrdroid.away

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.ui.awayGapLine
import com.billmongan.herdrdroid.ui.awayLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: what two pane lists prove, the order and length of the summary, and its gaps. */
@RunWith(AndroidJUnit4::class)
class AwayLog2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val min = 60_000L
    private fun pane(id: String, status: Status, agent: String? = "claude", terminal: String = "t-$id", tab: String = "") =
        Pane(id, "tab", "w", agent, status, "", "/fixture", tabLabel = tab, terminalId = terminal)

    private fun left(vararg p: Pane) = AwayLog(left = 1_000 * min, servers = mapOf("s" to AwayLog.snapshot("Fixture", p.toList(), 1_000 * min)))
    private fun AwayLog.then(at: Long, vararg p: Pane) = read("s", "Fixture", p.toList(), at * min)
    private fun AwayLog.only() = events.single()

    @Test fun aChangeBetweenTwoCloseListsHasItsTime() {
        val e = left(pane("a", Status.WORKING)).then(1_001, pane("a", Status.DONE)).only()
        assertEquals(AwayKind.FINISHED, e.kind)
        assertEquals(AwayWhen.EXACT, e.on)
        assertEquals(1_001 * min, e.at)
    }

    @Test fun aChangeOverAGapIsOnlyKnownToBeAfterTheLastList() {
        val e = left(pane("a", Status.WORKING)).then(1_050, pane("a", Status.IDLE)).only()
        assertEquals(AwayWhen.AFTER, e.on)
        assertEquals(1_000 * min, e.at)
        assertEquals("Claude finished some time after 1000", awayLine(e, false) { "${it / min}" })
    }

    @Test fun aPauseBetweenTwoTurnsIsNotAFinish() {
        val log = left(pane("a", Status.WORKING)).then(1_001, pane("a", Status.IDLE)).then(1_002, pane("a", Status.WORKING))
        assertTrue(log.events.isEmpty())
    }

    @Test fun aQuestionAnsweredWhileYouWereAwayIsNotOpen() {
        val asked = left(pane("a", Status.WORKING)).then(1_001, pane("a", Status.NEEDS_YOU))
        assertEquals(AwayKind.NEEDS_YOU, asked.only().kind)
        assertEquals(AwayKind.ANSWERED, asked.then(1_002, pane("a", Status.WORKING)).only().kind)
        assertEquals("then it finished", AwayKind.FINISHED,
            asked.then(1_002, pane("a", Status.WORKING)).then(1_003, pane("a", Status.DONE)).only().kind)
    }

    @Test fun aQuestionFromBeforeYouLeftIsStillNamed() {
        val e = left(pane("a", Status.NEEDS_YOU)).then(1_050, pane("a", Status.NEEDS_YOU)).only()
        assertEquals("Claude still needs you", awayLine(e, false) { "" })
    }

    @Test fun anotherAgentWithTheSamePaneIdIsNotComparedWithTheOldOne() {
        assertTrue(left(pane("a", Status.WORKING)).then(1_050, pane("a", Status.IDLE, terminal = "new")).events.isEmpty())
    }

    @Test fun aLaterAgentInThePaneGetsNoneOfTheOldOnesLines() {
        val done = left(pane("a", Status.WORKING)).then(1_001, pane("a", Status.DONE))
        assertEquals("t-a|claude", done.only().who)
        val next = done.then(1_002, pane("a", Status.NEEDS_YOU, agent = "pi", terminal = "new"))
        assertEquals(listOf(AwayKind.FINISHED to true, AwayKind.NEEDS_YOU to false), next.events.map { it.kind to it.closed })
        val asked = left(pane("a", Status.WORKING)).then(1_001, pane("a", Status.NEEDS_YOU))
        assertTrue("its question went with it", asked.then(1_002, pane("a", Status.IDLE, terminal = "new")).events.isEmpty())
    }

    /** The card stays up while panes come and go. */
    @Test fun aLineIsCheckedAgainstThePaneAsItIsNow() {
        val card = AwaySummary(1, 2, listOf(event(AwayKind.NEEDS_YOU, "s", "a").copy(who = "t-a|claude"), event(AwayKind.FINISHED, "s", "b").copy(who = "t-b|claude")), emptyList())
        assertEquals(card, card.against { pane(it.paneId, Status.NEEDS_YOU) })
        assertEquals("not read yet", card, card.against { null })
        val later = card.against { pane(it.paneId, Status.NEEDS_YOU, terminal = "new") }
        assertEquals(listOf(AwayKind.FINISHED to true), later.events.map { it.kind to it.closed })
    }

    @Test fun aFailedMessageAndAFinishAreTwoLines() {
        val failed = event(AwayKind.SEND_FAILED, "s", "a").copy(who = "t-a|claude")
        val log = left(pane("a", Status.WORKING)).add(failed).then(1_001, pane("a", Status.DONE))
        assertEquals(listOf(AwayKind.SEND_FAILED, AwayKind.FINISHED), log.events.map { it.kind })
        assertEquals("a pause takes back only the finish", listOf(AwayKind.SEND_FAILED), log.then(1_002, pane("a", Status.WORKING)).events.map { it.kind })
    }

    @Test fun anAgentsOwnWordsAreNotWrittenDown() {
        val e = event(AwayKind.FAILED, "s", "a").copy(text = "private words", who = "t-a|claude")
        val log = left(pane("a", Status.WORKING)).add(e)
        val card = AwaySummary(1, 2, listOf(e), emptyList())
        for (saved in listOf(log.save(), card.save())) assertTrue(saved, "private words" !in saved)
        assertEquals(e.copy(text = ""), AwayLog.read(log.save()).only())
        assertEquals(e.copy(text = ""), checkNotNull(readAwaySummary(card.save())).events.single())
    }

    @Test fun shellsAndProbesAreLeftOut() {
        val log = left(pane("a", Status.WORKING, agent = null), pane("b", Status.WORKING, tab = "probe-x"))
        assertTrue(log.then(1_001, pane("a", Status.DONE, agent = null), pane("b", Status.NEEDS_YOU, tab = "probe-x")).events.isEmpty())
    }

    @Test fun aClosedPaneKeepsItsFinishButNotItsQuestion() {
        val log = left(pane("a", Status.WORKING), pane("b", Status.WORKING))
            .then(1_001, pane("a", Status.DONE), pane("b", Status.NEEDS_YOU)).then(1_002)
        assertTrue(log.only().closed)
        assertEquals(AwayKind.FINISHED, log.only().kind)
    }

    private fun event(kind: AwayKind, server: String, pane: String, at: Long = 0) =
        AwayEvent(kind, server, "Server $server", pane, "claude", at, AwayWhen.EXACT)

    @Test fun whatNeedsYouComesFirstAndTheCardHasAtMostEightLines() {
        val finished = (1..9).map { event(AwayKind.FINISHED, "s", "f$it", it.toLong()) }
        val log = AwayLog(1, 2, mapOf("gone" to AwayServer("Gone", 5, emptyMap())),
            finished + event(AwayKind.FAILED, "t", "x") + event(AwayKind.NEEDS_YOU, "t", "n"))
        val whole = checkNotNull(log.summary(emptySet()))
        assertEquals(listOf(AwayKind.NEEDS_YOU, AwayKind.FAILED), whole.events.take(2).map { it.kind })
        assertEquals("then the newest", "f9", whole.events[2].paneId)
        assertEquals(8, whole.short().size)
        assertTrue("the ones cut are finishes", whole.short().map { it.paneId }.containsAll(listOf("x", "n")))
        assertEquals(11, whole.all().size)
        assertEquals("a line is left for the gap", 7, checkNotNull(log.summary(setOf("gone"))).short().size)
    }

    @Test fun eachServersLinesStandTogether() {
        val s = AwaySummary(1, 2, listOf(event(AwayKind.NEEDS_YOU, "s", "a"), event(AwayKind.NEEDS_YOU, "t", "b"), event(AwayKind.FINISHED, "s", "c")), emptyList())
        assertEquals(listOf("s", "s", "t"), s.short().map { it.serverId })
        assertTrue(awayLine(s.short()[0], true) { "9:40" }.startsWith("Server s: claude needs you since 9:40"))
    }

    @Test fun aServerThatCouldNotBeReadIsNamedWithTheTimeOfItsLastList() {
        val log = left(pane("a", Status.WORKING)).copy(back = 1_050 * min)
        val s = checkNotNull(log.summary(setOf("s")))
        assertTrue(s.events.isEmpty())
        assertEquals("Since 1000, one server could not be read: Fixture", awayGapLine(s.gaps) { "${it / min}" })
        assertEquals("Since 1, 2 servers could not be read: A, B",
            awayGapLine(listOf(AwayGap("a", "A", 1), AwayGap("b", "B", 2))) { "$it" })
        assertNull("nothing happened, so no card", log.summary(emptySet()))
    }

    @Test fun bothSurviveBeingSavedAndDamageIsNothing() {
        val log = left(pane("a", Status.WORKING), pane("b", Status.IDLE)).then(1_050, pane("a", Status.DONE), pane("b", Status.IDLE))
        assertEquals(log, AwayLog.read(log.save()))
        val s = checkNotNull(log.copy(back = 5).summary(setOf("s")))
        assertEquals(s, readAwaySummary(s.save()))
        assertEquals(AwayLog(), AwayLog.read("{"))
        assertNull(readAwaySummary(""))
    }

    @Test fun theLogsTimeIsMovedToThePhonesClock() {
        fun read(items: String) = Transcript.parseRead("""{"ok":true,"now":5000,"items":[$items]}""")
        assertEquals("the computer is 1 s behind", 5_500L, Away.endOf(read("""{"k":"1","t":"text","text":"x","ts":4500}"""), 6_000))
        assertNull("your own message is not a finish", Away.endOf(read("""{"k":"1","t":"user","text":"x","ts":4500}"""), 6_000))
        assertNull(Away.endOf(read("""{"k":"1","t":"text","text":"x"}"""), 6_000))
        assertNull(Away.endOf(read(""), 6_000))
    }
}
