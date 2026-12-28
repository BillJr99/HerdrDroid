package com.billmongan.herdrdroid

import org.junit.Rule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.transcript.LiveSession
import com.billmongan.herdrdroid.transcript.TranscriptRead
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 2.1.4: the cross-server notice's text and its sending rules, without a server. */
@RunWith(AndroidJUnit4::class)
class CrossServerNoticeTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val others = listOf("Hermes on server1", "OpenCode · opencode-college on server1", "Claude on server1")

    /** Grok's RC review 4: a server with no name is "server N" to agents, never its account, host or port. */
    @Test fun agentFacingServerLabelsCarryNoAccountHostOrPort() {
        val named = com.billmongan.herdrdroid.store.Server(id = "a", name = "server1", host = "192.0.2.19", port = 2222, user = "user", herdrPath = "herdr")
        val blank = com.billmongan.herdrdroid.store.Server(id = "b", name = "  ", host = "192.0.2.26", port = 2222, user = "user", herdrPath = "herdr")
        val all = listOf(named, blank)
        assertEquals("server1", com.billmongan.herdrdroid.store.agentServerLabel(named, all))
        assertEquals("server 2", com.billmongan.herdrdroid.store.agentServerLabel(blank, all))
        assertEquals("another server", com.billmongan.herdrdroid.store.agentServerLabel(blank, listOf(named)))
        for (label in all.map { com.billmongan.herdrdroid.store.agentServerLabel(it, all) }) {
            assertFalse(label, label.contains("user") || label.contains("10.0.0") || label.contains("2222") || label.contains("@"))
        }
        // The phone user's own label is unchanged.
        assertEquals("user@192.0.2.26", blank.label)
    }

    @Test fun noticeHasTheNewFrameFormatTheAgentsAndTheConfirmationLine() {
        val text = checkNotNull(CrossServerNotice.text(others))
        assertTrue(text.startsWith("HerdrDroid notice, for information only."))
        assertTrue(text.contains("No reply is needed; if you must answer, reply only \"ok\"."))
        // 2.1.5: proposals only when the user asks in chat, with a code the agent picks and a named destination.
        assertTrue(text.contains("When the user asks you in chat to send a message to an agent on another server"))
        assertTrue(text.contains("HDMSG2 <code>") && text.contains("HDTO <destination>") && text.contains("HDEND <code>") && text.contains("HD> "))
        assertFalse(text.contains("HDMSG1"))
        assertTrue(text.contains("6 characters from ${CrossServerCode.ALPHABET}"))
        assertTrue(text.contains("a new code you pick for each frame"))
        assertTrue(text.contains("then wait"))
        assertTrue(text.contains("one name from the list below"))
        assertFalse(text.contains("one-time code"))
        assertTrue(text.contains("at most 1024 UTF-8 bytes"))
        assertTrue(text.contains("do not send it yourself"))
        assertTrue(text.contains("Agents on other servers: Claude on server1, Hermes on server1, OpenCode · opencode-college on server1."))
        // 2.2.19: delivered without a Yes/No question by default.
        assertTrue(text, text.endsWith(". The phone checks your message and delivers it without asking the user; you will not see a reply about it."))
        assertFalse(text.contains("Yes/No") || text.contains("taps Yes"))
        assertFalse(text.contains("types the code") || text.contains("type the code"))
        assertFalse(text.contains("name it in your reply"))
        assertFalse(text.contains("\u2014"))
        // The notice's own template, echoed in a pane, is never a frame.
        assertTrue(crossServerFrames(text).isEmpty())
    }

    /** 2.2.19: with "Ask before delivering agent messages" on, the notice still says the user approves each one. */
    @Test fun withAskOnTheNoticeSaysTheUserApproves() {
        val text = checkNotNull(CrossServerNotice.text(others, ask = true))
        assertTrue(text.endsWith("delivered only if the user taps Yes on the phone; you will not see that answer."))
        assertTrue(text.contains("with a Yes/No question"))
        assertTrue(text.length <= CrossServerNotice.MAX_CHARS)
        assertTrue(crossServerFrames(text).isEmpty())
    }

    @Test fun noticeIsShortAndHoldsNoHostsPortsKeysOrPaths() {
        val text = checkNotNull(CrossServerNotice.text(others))
        assertTrue("${text.length} chars", text.length <= CrossServerNotice.MAX_CHARS)
        assertTrue(text.lines().size <= 8)
        assertFalse(Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""").containsMatchIn(text))
        assertFalse(Regex(""":\d{2,5}\b""").containsMatchIn(text))
        assertFalse(text.contains(".invalid") || text.contains("/home/") || text.contains("ssh") || text.contains("key"))
        assertFalse(Regex("""\bw\d+:p\d+\b""").containsMatchIn(text))
    }

    @Test fun noAgentsElsewhereMeansNoNotice() {
        assertNull(CrossServerNotice.text(emptyList()))
        assertNull(CrossServerNotice.text(listOf(" ")))
    }

    @Test fun quotaThresholdDefaultsTo95AndSkipsAtOrAbove() {
        assertEquals(95, CrossServerNotice.DEFAULT_QUOTA_THRESHOLD)
        fun at(p: Double) = QuotaReading(0, listOf(QuotaItem("5h", 10.0, null), QuotaItem("week", p, null)))
        assertFalse(CrossServerNotice.quotaSkips(at(94.0), 95))
        assertTrue(CrossServerNotice.quotaSkips(at(95.0), 95))
        assertTrue(CrossServerNotice.quotaSkips(at(85.0), 80))
        assertFalse(CrossServerNotice.quotaSkips(at(79.0), 80))
        assertFalse(CrossServerNotice.quotaSkips(at(100.0), 100))
        assertFalse(CrossServerNotice.quotaSkips(null, 95))
        assertFalse(CrossServerNotice.quotaSkips(QuotaReading(0, emptyList()), 50))
    }

    @Test fun thresholdStaysBetween50And100InStepsOf5() {
        assertEquals(50, CrossServerNotice.clampThreshold(10))
        assertEquals(100, CrossServerNotice.clampThreshold(130))
        assertEquals(80, CrossServerNotice.clampThreshold(81))
        assertEquals(85, CrossServerNotice.clampThreshold(83))
        assertEquals(95, CrossServerNotice.clampThreshold(95))
    }

    private var stored = "{}"
    private var now = 1_000_000_000L
    private fun notifier() = CrossServerNotifier(NoticeLedger({ stored }, { stored = it }), { now })
    private fun pane(session: String = "s1") = Pane("w2:p9", "t", "w2", "hermes", Status.IDLE, "", "/x", sessionId = session)
    private fun cand(text: String = "A", session: String = "s1", hold: Boolean = false) =
        CrossServerNotifier.Candidate("server1", pane(session), text, hold)

    private val notice = "HerdrDroid notice fixture\nAgents on other servers: Sample on Example."
    private fun row(key: String, text: String = notice, role: String = "user") =
        JSONObject().put("k", key).put("t", role).put("text", text)
    private fun history(vararg items: JSONObject, live: LiveSession = LiveSession("s1", "fixture", null, "test", false),
                        reset: Boolean = false, more: Boolean = false, offset: Int = 42) =
        TranscriptRead(true, null, """{"offset":$offset}""", reset, more, null, items.toList(), live = live)

    @Test fun onlyANewExactUserEntryFromTheSameSessionConfirms() {
        val before = checkNotNull(NoticeReceipt.begin("s1", history(row("old"))))
        assertTrue(before.matches(history(row("new")), notice))
        assertFalse(before.matches(history(row("old")), notice))
        assertFalse(before.matches(history(row("new", role = "text")), notice))
        assertFalse(before.matches(history(row("new", text = "$notice extra")), notice))
        assertFalse(before.matches(history(row("new"), reset = true), notice))
        assertFalse(before.matches(history(row("new"), live = LiveSession("s2", "fixture", null, "test", false)), notice))
        assertFalse(before.matches(history(row("new"), live = LiveSession("s1", "other", null, "test", false)), notice))
        assertFalse(before.matches(history(row("new"), live = LiveSession("s1", "fixture", null, "test", true)), notice))
        assertNull(NoticeReceipt.begin("s1", history(more = true)))
    }

    @Test fun nativeAntigravityStepTypesDoNotProveUserRole() {
        fun fixture(name: String) = checkNotNull(javaClass.getResource("/captures/agy-1.5.18/$name.txt")).readText()
        val step = Regex("""idx=(\d+) step_type=(\d+) status=\d+ fixtures=\['([^']+)'\]""")
        val rows = fixture("notice-step-types").lineSequence().filter(String::isNotBlank).map { line ->
            val (index, type, marker) = checkNotNull(step.matchEntire(line)).destructured
            row(index, marker, type)
        }.toList()
        assertEquals(listOf("14", "15", "14", "15"), rows.map { it.getString("t") })
        val marker = "fixture-receipt-target"
        assertTrue(fixture("notice-target").contains(marker))
        assertFalse(fixture("notice-control").contains(marker))
        val target = LiveSession("target", "target-ref", null, "herdr:antigravity_cli", false)
        val control = LiveSession("control", "control-ref", null, "herdr:antigravity_cli", false)
        val before = checkNotNull(NoticeReceipt.begin("target", history(live = target)))
        // The same marker appears in both numeric step types. A matching string and
        // known conversation binding are insufficient without an authoritative role.
        assertFalse(before.matches(history(*rows.take(2).toTypedArray(), live = target), marker))
        assertFalse(before.matches(history(*rows.drop(2).toTypedArray(), live = control), marker))
    }

    @Test fun confirmationUsesACompletePagedBaselineAndRejectsOldEntries() = runBlocking {
        val receipt = checkNotNull(NoticeReceipt.capture("s1") { cursor ->
            when (cursor) {
                "" -> history(row("old"), more = true)
                """{"offset":42}""" -> history(row("last-old"), offset = 84)
                else -> error("unexpected cursor: $cursor")
            }
        })
        assertEquals("""{"offset":84}""", receipt.cursor)
        assertFalse(receipt.matches(history(row("old")), notice))
        assertFalse(receipt.matches(history(row("last-old")), notice))
        assertTrue(receipt.matches(history(row("new")), notice))
    }

    @Test fun incompleteOrChangedPagedHistoryCannotBecomeABaseline() = runBlocking {
        var reads = 0
        assertNull(NoticeReceipt.capture("s1") { history(more = true, offset = ++reads) })
        assertEquals(3, reads)
        val first = history(more = true)
        for (next in listOf(
            history(offset = 84, reset = true),
            history(offset = 84, live = LiveSession("s1", "elsewhere", null, "test", false)),
            history(offset = 84, live = LiveSession("s2", "fixture", null, "test", false)),
            history(more = true),
        )) {
            assertNull(NoticeReceipt.capture("s1") { if (it.isEmpty()) first else next })
        }
    }

    @Test fun openCodeCanConfirmAfterRereadingItsBaselineTail() = runBlocking {
        val before = checkNotNull(NoticeReceipt.capture("s1") {
            history(row("tail"), more = it.isEmpty())
        })
        assertFalse(before.matches(history(row("tail")), notice))
        assertTrue(before.matches(history(row("tail"), row("new")), notice))
    }

    @Test fun confirmationStopsOnReplacementAndHasABoundedReadCount() = runBlocking {
        val before = checkNotNull(NoticeReceipt.begin("s1", history()))
        var reads = 0
        var current = true
        assertFalse(confirmNotice(before, notice, { current }) {
            reads++
            current = false
            history(row("new"))
        })
        assertEquals(1, reads)
        reads = 0
        assertFalse(confirmNotice(before, notice, { true }) {
            reads++
            null
        })
        assertEquals(3, reads)
    }

    @Test fun uncertainSendsDeduplicateWithoutConfirmingTheLedger() {
        val n = notifier()
        n.sent(cand())
        assertFalse(NoticeLedger({ stored }, {}).get(cand().key)!!.confirmed)
        assertEquals(CrossServerNotifier.Decision.ALREADY_SENT, n.decide(cand(), true))
        n.sent(cand(), confirmed = true)
        assertTrue(NoticeLedger({ stored }, {}).get(cand().key)!!.confirmed)
    }

    @Test fun oncePerSessionAndReachableSet() {
        val n = notifier()
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(), false))
        n.sent(cand())
        assertEquals(CrossServerNotifier.Decision.ALREADY_SENT, n.decide(cand(), false))
        assertEquals(CrossServerNotifier.Decision.ALREADY_SENT, n.decide(cand(), true))
        now += 2 * 3_600_000
        assertEquals(CrossServerNotifier.Decision.ALREADY_SENT, n.decide(cand(), false))
        // A new agent session, or a changed reachable set, is due again.
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(session = "s2"), false))
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(text = "B"), false))
    }

    /** 2.2.33: with a time chosen, an agent that worked since its notice gets it again; one that sat idle does not. */
    @Test fun aRepeatWaitsForTheChosenTimeAndForWork() {
        val n = notifier()
        fun seen(status: Status = Status.IDLE, hours: Int = 2) = CrossServerNotifier.Candidate("server1", pane().copy(status = status), "A",
            hold = status != Status.IDLE, repeatMs = hours * 3_600_000L)
        n.sent(seen())
        now += 60_000; n.decide(seen(Status.WORKING), false)
        now += 3 * 3_600_000
        assertEquals("only the turn that read the notice", CrossServerNotifier.Decision.ALREADY_SENT, n.decide(seen(), false))
        n.decide(seen(Status.WORKING), false)
        now += 60_000
        assertEquals("never while it works", CrossServerNotifier.Decision.HOLD, n.decide(seen(Status.WORKING), false))
        assertEquals("once in a session", CrossServerNotifier.Decision.ALREADY_SENT, n.decide(seen(hours = 0), false))
        assertEquals("not yet", CrossServerNotifier.Decision.ALREADY_SENT, n.decide(seen(hours = 8), false))
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(seen(), false))
        n.sent(seen())
        assertEquals(CrossServerNotifier.Decision.ALREADY_SENT, n.decide(seen(), false))
    }

    @Test fun neverMoreThanOnceAnHourPerPaneUnlessForced() {
        val n = notifier()
        n.sent(cand())
        now += 59 * 60_000
        assertEquals(CrossServerNotifier.Decision.HOURLY, n.decide(cand(text = "B"), false))
        assertEquals(CrossServerNotifier.Decision.HOURLY, n.decide(cand(session = "s2"), false))
        // "Tell agents now" lifts only the hourly limit.
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(text = "B"), true))
        assertEquals(CrossServerNotifier.Decision.HOLD, n.decide(cand(text = "B", hold = true), true))
        now += 2 * 60_000
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(text = "B"), false))
    }

    @Test fun whatWasSentSurvivesARestart() {
        notifier().sent(cand())
        assertTrue(stored.contains("server1|w2:p9"))
        val restarted = notifier()
        assertEquals(CrossServerNotifier.Decision.ALREADY_SENT, restarted.decide(cand(), false))
        assertEquals(CrossServerNotifier.Decision.HOURLY, restarted.decide(cand(text = "B"), false))
        stored = "not json"
        assertEquals(CrossServerNotifier.Decision.SEND, notifier().decide(cand(), false))
    }

    @Test fun heldWhileWorkingWithoutUsingATry() {
        val n = notifier()
        repeat(20) { assertEquals(CrossServerNotifier.Decision.HOLD, n.decide(cand(hold = true), false)) }
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(), false))
    }

    @Test fun refusedTriesWaitAndThenGiveUpWithANotice() {
        val n = notifier()
        for (i in 1 until n.maxTries) {
            assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(), false))
            assertFalse(n.refused(cand(), false))
            assertEquals(CrossServerNotifier.Decision.RETRY_LATER, n.decide(cand(), false))
            now += 121_000
        }
        assertTrue(n.refused(cand(), false))
        now += 10 * 3_600_000
        assertEquals(CrossServerNotifier.Decision.GAVE_UP, n.decide(cand(), false))
        // A new session, or the user's tap, tries again.
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(session = "s2"), false))
        assertEquals(CrossServerNotifier.Decision.SEND, n.decide(cand(), true))
    }
}
