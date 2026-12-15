package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.2.17 approvals inbox: order, recommended pick, allow/deny and risk. */
class ApprovalsInbox2217Test {
    private var now = 1_000_000L
    private val agg = QuestionsAggregator { now }

    private fun pane(id: String, agent: String = "claude") =
        Pane(id, "tab-$id", "w1", agent, Status.NEEDS_YOU, "", "/work")

    private fun source(serverId: String, label: String, current: Boolean = serverId == "open", id: String = "p-$serverId") =
        QuestionSource(serverId, label, current, pane(id), candidate = false, connection = Any())

    private fun prompt(question: String, vararg labels: String, selected: String? = null) =
        Prompt(question, labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false) }, selected = selected, appOwned = true)

    @Test fun inboxEntriesOldestFirstAcrossServers() {
        val late = source("open", "Open", current = true, id = "b")
        val early = source("zeta", "Zeta", current = false, id = "a")
        val mid = source("alpha", "Alpha", current = false, id = "c")
        now = 1_000L
        agg.update(listOf(late))
        agg.applyRead(late, QuestionRead(prompt("Q?", "Yes"), Any()))
        now = 2_000L
        agg.update(listOf(late, early))
        agg.applyRead(early, QuestionRead(prompt("Q?", "Yes"), Any()))
        now = 3_000L
        agg.update(listOf(late, early, mid))
        agg.applyRead(mid, QuestionRead(prompt("Q?", "Yes"), Any()))
        val inbox = agg.inboxEntries()
        assertEquals(listOf("open|b", "zeta|a", "alpha|c"), inbox.map { it.key })
        assertEquals(listOf(1_000L, 2_000L, 3_000L), inbox.map { it.since })
    }

    @Test fun inboxOrderPlacesOlderRemoteBeforeNewerCurrentAndPreservesStatusRows() {
        val remoteOld = source("zeta", "Zeta", current = false, id = "old")
        val localNew = source("open", "Open", current = true, id = "new")
        val remoteReading = source("alpha", "Alpha", current = false, id = "reading")
        now = 1_000L
        agg.update(listOf(remoteOld))
        agg.applyRead(remoteOld, QuestionRead(prompt("Q?", "Yes"), Any()))
        now = 2_000L
        agg.update(listOf(remoteOld, localNew))
        agg.applyRead(localNew, QuestionRead(prompt("Q?", "Yes"), Any()))
        now = 3_000L
        agg.update(listOf(remoteOld, localNew, remoteReading))
        val ordered = inboxOrdered(agg.entries())
        assertEquals(listOf("zeta|old", "open|new", "alpha|reading"), ordered.map { it.key })
        assertEquals(listOf(EntryState.READY, EntryState.READY, EntryState.READING), ordered.map { it.state })
    }

    @Test fun recommendedChoicePicksTheSingleRecommendedRow() {
        val p = prompt("Continue?", "Yes, proceed (Recommended)", "No, cancel", selected = "1")
        assertEquals("Yes, proceed (Recommended)", recommendedChoice(p)?.label)
        assertEquals("Yes, proceed (recommended)", recommendedChoice(prompt("Go?", "Yes, proceed (recommended)", selected = "1"))?.label)
    }

    @Test fun recommendedChoiceNullWhenNoneOrTwo() {
        assertNull(recommendedChoice(prompt("Go?", "Yes", "No")))
        assertNull(recommendedChoice(prompt("Go?", "Yes (Recommended)", "No (Recommended)")))
    }

    @Test fun approvalChoicesMapsAllowAndDeny() {
        val c = approvalChoices(prompt("Run it?", "Yes, proceed", "No"))
        assertEquals("Yes, proceed", c.allow?.label)
        assertEquals("No", c.deny?.label)
        assertNull(approvalChoices(prompt("Run it?", "Maybe", "Later")).allow)
    }

    /** H2/L3: a Normal option like "No, cancel" is not a deny; only an exact row or an esc row is. */
    @Test fun approvalChoicesOnlyExactDenyRow() {
        assertNull(approvalChoices(prompt("Run it?", "No, cancel", "No, thanks")).deny)
        assertEquals("Deny", approvalChoices(prompt("Run it?", "Yes", "Deny")).deny?.label)
    }

    /** High: the Codex deny row names its esc in the label, so it is a deny row. */
    @Test fun approvalChoicesAcceptsAnEscLabeledDenyRow() {
        val c = approvalChoices(prompt("Run it?", "Yes, proceed (y)", "No, and tell Codex what to do differently (esc)"))
        assertEquals("Yes, proceed (y)", c.allow?.label)
        assertEquals("No, and tell Codex what to do differently (esc)", c.deny?.label)
    }

    /** M1: risk also reads the laid-out command block, not only the question words. */
    @Test fun riskOfFlagsACommandInTheLaidOutBlock() {
        val labelled = Prompt("Run it?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "git push origin main"))))
        assertEquals(Risk.HIGH, riskOf(labelled))
        val plain = Prompt("Run it?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "ls -la"))))
        assertEquals(Risk.LOW, riskOf(plain))
    }

    @Test fun riskOfFlagsRemovePushAndPlainLs() {
        assertEquals(Risk.HIGH, riskOf(prompt("Run?", "Delete the tree", "Cancel")))
        assertEquals(Risk.HIGH, riskOf(prompt("Run?", "git push origin main", "Cancel")))
        assertEquals(Risk.LOW, riskOf(prompt("Run?", "ls -la", "Cancel")))
        assertEquals(Risk.LOW, riskOf(prompt("Run?", "Show me the files", "Cancel")))
    }
}
